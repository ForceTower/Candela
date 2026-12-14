package dev.forcetower.candela.player

import android.app.PictureInPictureParams
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import dev.forcetower.candela.appContainer
import dev.forcetower.candela.ui.theme.CandelaTheme

class PlayerActivity : ComponentActivity() {
    private val viewModel: PlayerViewModel by viewModels {
        object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                PlayerViewModel(appContainer, sourceFrom(intent) ?: PlaybackSource.Plex("", 0, 0)) as T
        }
    }

    private var inPictureInPicture by mutableStateOf(false)
    private var videoAspect: Rational? = null
    private var videoBounds: Rect? = null
    private val supportsPictureInPicture by lazy { packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE) }

    private val pictureInPictureUpdater = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) = updatePictureInPictureParams()

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            if (videoSize.width > 0 && videoSize.height > 0) {
                val ratio = videoSize.width * videoSize.pixelWidthHeightRatio / videoSize.height
                // The system only takes 1:2.39 .. 2.39:1.
                videoAspect = Rational((ratio.coerceIn(MIN_ASPECT, MAX_ASPECT) * 1000).toInt(), 1000)
                updatePictureInPictureParams()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applyDebugExtras(intent)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        viewModel.player.exoPlayer.addListener(pictureInPictureUpdater)
        addOnPictureInPictureModeChangedListener { info ->
            inPictureInPicture = info.isInPictureInPictureMode
            // Closing the picture-in-picture window stops the activity first: playback is over.
            if (!info.isInPictureInPictureMode && lifecycle.currentState == Lifecycle.State.CREATED) finish()
        }
        setContent {
            CandelaTheme {
                PlayerScreen(
                    vm = viewModel,
                    inPictureInPicture = inPictureInPicture,
                    onVideoBounds = { bounds ->
                        if (!inPictureInPicture && bounds != videoBounds) {
                            videoBounds = bounds
                            updatePictureInPictureParams()
                        }
                    },
                    onBack = ::finish,
                )
            }
        }
        updatePictureInPictureParams()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // singleTask: a new item replaces the current one. The media session's intent (no item)
        // only brings the player back.
        applyDebugExtras(intent)
        val source = sourceFrom(intent) ?: return
        setIntent(intent)
        viewModel.open(source)
    }

    /**
     * Debug builds: `--ez debugReportPlayback false` keeps automated test runs out of the
     * server's watch history. Read on every launch: a singleTask player always gets its intent,
     * unlike `am start` of an already running MainActivity (extras don't count in intent
     * equality, so the existing task is just brought to the front).
     */
    private fun applyDebugExtras(intent: Intent) {
        if (dev.forcetower.candela.BuildConfig.DEBUG && intent.hasExtra("debugReportPlayback")) {
            appContainer.reportPlayback = intent.getBooleanExtra("debugReportPlayback", true)
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // Android 12+ enters picture-in-picture by itself (auto-enter); older versions are asked here.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S && supportsPictureInPicture && viewModel.player.exoPlayer.isPlaying) {
            runCatching { enterPictureInPictureMode(pictureInPictureParams()) }
        }
    }

    override fun onStop() {
        super.onStop()
        viewModel.player.exoPlayer.pause()
    }

    override fun onDestroy() {
        viewModel.player.exoPlayer.removeListener(pictureInPictureUpdater)
        super.onDestroy()
    }

    private fun pictureInPictureParams(): PictureInPictureParams = PictureInPictureParams.Builder().apply {
        videoAspect?.let(::setAspectRatio)
        videoBounds?.let(::setSourceRectHint)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            setAutoEnterEnabled(viewModel.player.exoPlayer.isPlaying)
            // Video: let the system scale the last frame instead of cross-fading while resizing.
            setSeamlessResizeEnabled(false)
        }
    }.build()

    private fun updatePictureInPictureParams() {
        if (!supportsPictureInPicture) return
        runCatching { setPictureInPictureParams(pictureInPictureParams()) }
    }

    companion object {
        private const val EXTRA_RATING_KEY = "rating_key"
        private const val EXTRA_MEDIA_INDEX = "media_index"
        private const val EXTRA_START_MS = "start_ms"
        private const val MIN_ASPECT = 1f / 2.39f
        private const val MAX_ASPECT = 2.39f

        fun start(context: Context, ratingKey: String, mediaIndex: Int, startMs: Long) {
            context.startActivity(
                Intent(context, PlayerActivity::class.java)
                    .putExtra(EXTRA_RATING_KEY, ratingKey)
                    .putExtra(EXTRA_MEDIA_INDEX, mediaIndex)
                    .putExtra(EXTRA_START_MS, startMs),
            )
        }

        private fun sourceFrom(intent: Intent): PlaybackSource? {
            val data = intent.data
            if (intent.action == Intent.ACTION_VIEW && data != null) return PlaybackSource.Local(data)
            val ratingKey = intent.getStringExtra(EXTRA_RATING_KEY) ?: return null
            return PlaybackSource.Plex(
                ratingKey = ratingKey,
                mediaIndex = intent.getIntExtra(EXTRA_MEDIA_INDEX, 0),
                startMs = intent.getLongExtra(EXTRA_START_MS, 0L),
            )
        }
    }
}
