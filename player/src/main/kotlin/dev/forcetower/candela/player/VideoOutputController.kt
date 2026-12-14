package dev.forcetower.candela.player

import android.os.Build
import android.os.Handler
import android.util.Log
import android.view.Surface
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.exoplayer.ExoPlayer
import dev.forcetower.candela.player.dovi.DolbyVisionSession
import dev.forcetower.candela.player.dovi.gl.DoviGlRenderer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Routes decoded video to the screen. Normally the decoder renders straight into the display
 * surface (keeping HDR10 / HDR10+ metadata on the hardware path); for Dolby Vision profile 5
 * the decoder renders into [DoviGlRenderer], which reconstructs each frame on the GPU and draws
 * it into the display surface.
 *
 * A surface the decoder has rendered into stays connected to it (the decoder keeps it even after
 * switching outputs), so the GPU path never draws into one: when routing changes, the UI creates
 * a fresh surface ([reshapingState]) and the renderer waits for it.
 *
 * All methods must be called on the player's application thread.
 */
class VideoOutputController(private val player: ExoPlayer, private val dolbyVision: DolbyVisionSession) {
    private val handler = Handler(player.applicationLooper)
    private var displaySurface: Surface? = null
    private var width = 0
    private var height = 0
    private var reshaper: DoviGlRenderer? = null

    /** True while profile 5 frames go through the GPU reconstruction. */
    var reshaping = false
        private set

    private val mutableReshaping = MutableStateFlow(false)

    /** Changes when the route changes; the video view uses a new surface for each value. */
    val reshapingState: StateFlow<Boolean> = mutableReshaping.asStateFlow()

    /** Surfaces the decoder has been connected to (unusable for EGL). */
    private val decoderSurfaces = java.util.Collections.newSetFromMap(java.util.WeakHashMap<Surface, Boolean>())

    /** The GPU renderer while reshaping (for diagnostics). */
    val renderer: DoviGlRenderer? get() = reshaper

    /** Which reshaping parameters reached which frames (for diagnostics). */
    val timeline get() = dolbyVision.timeline

    /** Surface the GPU path currently draws into (it carries the content frame rate vote). */
    private var gpuOutput: Surface? = null

    private val frameRateListener = object : Player.Listener {
        override fun onTracksChanged(tracks: Tracks) = voteFrameRate()
    }

    init {
        dolbyVision.onReshapeRequired = { handler.post { enableReshaping() } }
        dolbyVision.timeline.onFrameRateChanged = { handler.post { voteFrameRate() } }
        player.addListener(frameRateListener)
    }

    fun setDisplaySurface(surface: Surface?, width: Int, height: Int) {
        if (surface != null && surface === displaySurface) {
            // The same view resized (zoom modes): only the GPU path's viewport changes.
            onDisplaySizeChanged(width, height)
            return
        }
        displaySurface = surface
        this.width = width
        this.height = height
        route()
    }

    /** Clears [surface] if it is the current display surface (an old view going away). */
    fun clearDisplaySurface(surface: Surface) {
        if (displaySurface === surface) setDisplaySurface(null, 0, 0)
    }

    fun onDisplaySizeChanged(width: Int, height: Int) {
        this.width = width
        this.height = height
        reshaper?.setOutputSize(width, height)
    }

    /** Back to the direct path (a new item starts). */
    fun reset() {
        reshaping = false
        mutableReshaping.value = false
        reshaper?.let {
            player.clearVideoFrameMetadataListener(dolbyVision.timeline)
            it.release()
        }
        reshaper = null
        route()
    }

    fun release() {
        dolbyVision.onReshapeRequired = null
        dolbyVision.timeline.onFrameRateChanged = null
        player.removeListener(frameRateListener)
        reshaper?.release()
        reshaper = null
    }

    private fun enableReshaping() {
        if (reshaping) return
        reshaping = true
        mutableReshaping.value = true
        route()
    }

    private fun route() {
        val surface = displaySurface
        if (!reshaping) {
            if (surface == null) {
                player.clearVideoSurface()
            } else {
                decoderSurfaces += surface
                player.setVideoSurface(surface)
            }
            return
        }
        val renderer = reshaper ?: try {
            DoviGlRenderer(dolbyVision.timeline).also {
                reshaper = it
                player.setVideoFrameMetadataListener(dolbyVision.timeline)
            }
        } catch (e: IllegalStateException) {
            Log.e(TAG, "Dolby Vision GPU path unavailable", e)
            reshaping = false
            mutableReshaping.value = false
            route()
            return
        }
        // Only draw into a surface the decoder never held; otherwise wait for the new view's.
        val usable = surface?.takeIf { it !in decoderSurfaces }
        renderer.setOutputSurface(usable, width, height)
        player.setVideoSurface(renderer.inputSurface)
        gpuOutput = usable
        voteFrameRate()
    }

    /**
     * On the direct path Media3 tells the display the content frame rate through the decoder's
     * surface. The GPU path draws into the display surface itself, so it votes there: 24 fps
     * video then gets a refresh rate it divides evenly (24 / 48 / 120 Hz) instead of 3:2 judder.
     */
    private fun voteFrameRate() {
        val surface = gpuOutput?.takeIf { reshaping && it.isValid } ?: return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val rate = player.videoFormat?.frameRate?.takeIf { it > 0f }
            ?: dolbyVision.timeline.frameRate.takeIf { it > 0f }
            ?: return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                surface.setFrameRate(rate, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE, Surface.CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS)
            } else {
                surface.setFrameRate(rate, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE)
            }
        }.onFailure { Log.w(TAG, "Couldn't set the frame rate", it) }
    }

    private companion object {
        const val TAG = "VideoOutputController"
    }
}
