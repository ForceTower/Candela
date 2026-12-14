package dev.forcetower.candela.player

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import dev.forcetower.candela.appContainer
import dev.forcetower.candela.ui.theme.CandelaTheme

class PlayerActivity : ComponentActivity() {
    private val viewModel: PlayerViewModel by viewModels {
        object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                PlayerViewModel(appContainer, sourceFrom(intent)) as T
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        setContent {
            CandelaTheme { PlayerScreen(viewModel, onBack = ::finish) }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // singleTask: a new item replaces the current one.
        setIntent(intent)
        viewModel.open(sourceFrom(intent))
    }

    override fun onStop() {
        super.onStop()
        viewModel.player.exoPlayer.pause()
    }

    companion object {
        private const val EXTRA_RATING_KEY = "rating_key"
        private const val EXTRA_MEDIA_INDEX = "media_index"
        private const val EXTRA_START_MS = "start_ms"

        fun start(context: Context, ratingKey: String, mediaIndex: Int, startMs: Long) {
            context.startActivity(
                Intent(context, PlayerActivity::class.java)
                    .putExtra(EXTRA_RATING_KEY, ratingKey)
                    .putExtra(EXTRA_MEDIA_INDEX, mediaIndex)
                    .putExtra(EXTRA_START_MS, startMs),
            )
        }

        private fun sourceFrom(intent: Intent): PlaybackSource {
            val data = intent.data
            return if (intent.action == Intent.ACTION_VIEW && data != null) {
                PlaybackSource.Local(data)
            } else {
                PlaybackSource.Plex(
                    ratingKey = intent.getStringExtra(EXTRA_RATING_KEY).orEmpty(),
                    mediaIndex = intent.getIntExtra(EXTRA_MEDIA_INDEX, 0),
                    startMs = intent.getLongExtra(EXTRA_START_MS, 0L),
                )
            }
        }
    }
}
