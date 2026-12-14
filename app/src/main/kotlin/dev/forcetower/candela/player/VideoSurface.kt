package dev.forcetower.candela.player

import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.text.CueGroup
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.SubtitleView
import dev.forcetower.candela.data.PlayerPreferences
import dev.forcetower.candela.data.SubtitleEdge

/**
 * The video picture and its subtitles. The SurfaceView's surface is handed to the player's
 * [VideoOutputController], which either lets the decoder render into it directly or routes
 * frames through the Dolby Vision profile 5 GPU path. Subtitles are drawn by Media3's
 * SubtitleView over the picture (at SDR brightness, even over HDR video), in the style from
 * settings; ASS keeps its own styles and PGS / VobSub are pictures.
 */
@Composable
fun VideoSurface(
    player: CandelaPlayer,
    controlsVisible: Boolean,
    style: PlayerPreferences,
    modifier: Modifier = Modifier,
    onVideoBounds: (android.graphics.Rect) -> Unit = {},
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

    Box(modifier, contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .aspectRatio(aspect)
                .onGloballyPositioned { coordinates ->
                    // Where the picture is, for the picture-in-picture animation.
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
                },
                onRelease = { subtitleView = null },
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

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
