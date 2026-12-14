package dev.forcetower.candela.player

import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.key
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.text.CueGroup
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.SubtitleView
import dev.forcetower.candela.ass.AssSubtitleView
import dev.forcetower.candela.data.PlayerPreferences
import dev.forcetower.candela.data.SubtitleEdge
import dev.forcetower.candela.data.VideoZoom
import kotlin.math.roundToInt

/**
 * The video picture and its subtitles. The SurfaceView's surface is handed to the player's
 * [VideoOutputController], which either lets the decoder render into it directly or routes
 * frames through the Dolby Vision profile 5 GPU path. Subtitles are drawn by Media3's
 * SubtitleView over the picture (at SDR brightness, even over HDR video), in the style from
 * settings; ASS keeps its own styles and PGS / VobSub are pictures.
 *
 * [zoom] sizes the picture: the SurfaceView may be laid out larger than the screen (centred) and
 * the window crops it, like ExoPlayer's AspectRatioFrameLayout zoom mode.
 */
@Composable
fun VideoSurface(
    player: CandelaPlayer,
    controlsVisible: Boolean,
    style: PlayerPreferences,
    zoom: VideoZoom,
    modifier: Modifier = Modifier,
    onVideoBounds: (android.graphics.Rect) -> Unit = {},
    showSubtitles: Boolean = true,
) {
    val exo = player.exoPlayer
    var aspect by remember { mutableFloatStateOf(16f / 9f) }
    var subtitleView by remember { mutableStateOf<SubtitleView?>(null) }

    DisposableEffect(exo) {
        val listener = object : Player.Listener {
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    aspect = videoSize.width * videoSize.pixelWidthHeightRatio / videoSize.height
                }
            }

            override fun onCues(cueGroup: CueGroup) {
                subtitleView?.setCues(cueGroup.cues)
            }
        }
        exo.addListener(listener)
        onDispose { exo.removeListener(listener) }
    }

    BoxWithConstraints(modifier.clipToBounds(), contentAlignment = Alignment.Center) {
        val screenWidth = constraints.maxWidth.toFloat()
        val screenHeight = constraints.maxHeight.toFloat()
        val (pictureWidth, pictureHeight) = pictureSize(zoom, aspect, screenWidth, screenHeight)
        // Subtitles don't zoom: they're laid out over the picture as "fit" shows it, so their size
        // and position are the same in every mode (and bitmap subtitles keep their shape).
        val (subtitleWidth, subtitleHeight) = pictureSize(VideoZoom.FIT, aspect, screenWidth, screenHeight)
        val density = LocalDensity.current
        // Overflowing the screen (fill / fit width / fit height) is centred and cropped by the window.
        Box(
            Modifier
                .requiredSize(with(density) { pictureWidth.toDp() }, with(density) { pictureHeight.toDp() })
                .onGloballyPositioned { coordinates ->
                    // The visible part of the picture, for the picture-in-picture animation.
                    val b = coordinates.boundsInWindow()
                    onVideoBounds(android.graphics.Rect(b.left.toInt(), b.top.toInt(), b.right.toInt(), b.bottom.toInt()))
                },
        ) {
            // A new SurfaceView per route: a surface the decoder rendered into can't be reused
            // by the Dolby Vision GPU path.
            val reshaping by player.videoOutput.reshapingState.collectAsState()
            key(reshaping) {
                AndroidView(
                    factory = { context ->
                        SurfaceView(context).apply {
                            keepScreenOn = true
                            holder.addCallback(object : SurfaceHolder.Callback {
                                override fun surfaceCreated(holder: SurfaceHolder) = Unit

                                override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                                    player.videoOutput.setDisplaySurface(holder.surface, width, height)
                                }

                                override fun surfaceDestroyed(holder: SurfaceHolder) {
                                    player.videoOutput.clearDisplaySurface(holder.surface)
                                }
                            })
                        }
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        AndroidView(
            factory = { context ->
                SubtitleView(context).apply {
                    subtitleView = this
                    setCues(exo.currentCues.cues)
                }
            },
            update = { view ->
                view.setStyle(captionStyle(style))
                view.setFractionalTextSize(SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * style.subtitleSize.scale)
                view.setBottomPaddingFraction(if (controlsVisible) 0.16f else SubtitleView.DEFAULT_BOTTOM_PADDING_FRACTION)
                view.visibility = if (showSubtitles) android.view.View.VISIBLE else android.view.View.INVISIBLE
            },
            onRelease = { subtitleView = null },
            modifier = Modifier.size(with(density) { subtitleWidth.toDp() }, with(density) { subtitleHeight.toDp() }),
        )
        // ASS / SSA (libass): same frame as the other subtitles; plain bottom lines rise above the controls.
        AndroidView(
            factory = { context -> AssSubtitleView(context).apply { attach(player.assSubtitles) } },
            update = { view ->
                player.assSubtitles.setLinePosition(if (controlsVisible) ASS_LIFT_WITH_CONTROLS else 0.0)
                view.visibility = if (showSubtitles) android.view.View.VISIBLE else android.view.View.INVISIBLE
            },
            onRelease = { it.attach(null) },
            modifier = Modifier.size(with(density) { subtitleWidth.toDp() }, with(density) { subtitleHeight.toDp() }),
        )
    }
}

/**
 * The zoom a tap on the zoom button moves to: the next mode that looks different for this video
 * on this screen (for 16:9 on a phone, fill is fit width and fit height is fit, so the cycle is
 * fit → fit width → stretch).
 */
internal fun nextZoom(current: VideoZoom, aspect: Float, screenWidth: Float, screenHeight: Float): VideoZoom {
    val modes = VideoZoom.entries
    if (aspect <= 0f || screenWidth <= 0f || screenHeight <= 0f) return modes[(current.ordinal + 1) % modes.size]
    fun looks(zoom: VideoZoom) = pictureSize(zoom, aspect, screenWidth, screenHeight).let { (w, h) -> w.roundToInt() to h.roundToInt() }
    val distinct = modes.distinctBy(::looks)
    val index = distinct.indexOfFirst { looks(it) == looks(current) }
    return distinct[(index + 1) % distinct.size]
}

/** The picture's size in pixels for [zoom], given its aspect ratio and the screen. */
internal fun pictureSize(zoom: VideoZoom, aspect: Float, screenWidth: Float, screenHeight: Float): Pair<Float, Float> {
    val widthLimited = screenWidth to screenWidth / aspect
    val heightLimited = screenHeight * aspect to screenHeight
    val screenIsWider = screenWidth / screenHeight > aspect
    return when (zoom) {
        VideoZoom.FIT -> if (screenIsWider) heightLimited else widthLimited
        VideoZoom.FILL -> if (screenIsWider) widthLimited else heightLimited
        VideoZoom.FIT_WIDTH -> widthLimited
        VideoZoom.FIT_HEIGHT -> heightLimited
        VideoZoom.STRETCH -> screenWidth to screenHeight
    }
}

/** libass line position (percent of the frame) that clears the player's seek bar. */
private const val ASS_LIFT_WITH_CONTROLS = 12.0

private fun captionStyle(style: PlayerPreferences) = CaptionStyleCompat(
    style.subtitleColor.argb,
    if (style.subtitleEdge == SubtitleEdge.BOX) 0xB3000000.toInt() else android.graphics.Color.TRANSPARENT,
    android.graphics.Color.TRANSPARENT,
    when (style.subtitleEdge) {
        SubtitleEdge.OUTLINE -> CaptionStyleCompat.EDGE_TYPE_OUTLINE
        SubtitleEdge.SHADOW -> CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW
        SubtitleEdge.BOX -> CaptionStyleCompat.EDGE_TYPE_NONE
    },
    android.graphics.Color.BLACK,
    null,
)
