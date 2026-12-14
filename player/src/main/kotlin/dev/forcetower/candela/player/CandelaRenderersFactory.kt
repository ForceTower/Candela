package dev.forcetower.candela.player

import android.os.Looper
import androidx.media3.exoplayer.text.TextOutput
import dev.forcetower.candela.ass.LibAss
import dev.forcetower.candela.ass.AssSubtitleRenderer
import dev.forcetower.candela.ass.AssOutput
import android.content.Context
import android.os.Handler
import androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.video.VideoRendererEventListener
import dev.forcetower.candela.ffmpeg.FfmpegVideoRenderer
import dev.forcetower.candela.player.audio.AudioCodecSelector

/**
 * Renderer setup:
 * - Video: device MediaCodec decoders first, then FFmpeg software decoding as a fallback for
 *   streams the hardware rejects (MPEG-2, VC-1, 10-bit H.264).
 * - Audio: device MediaCodec decoders filtered by [AudioCodecSelector], then FFmpeg (TrueHD,
 *   DTS / DTS-HD MA, AC-3 / E-AC-3, ...), bundled in the app so no codec pack is ever needed.
 */
class CandelaRenderersFactory(
    context: Context,
    private val capabilities: DeviceCapabilities,
    private val settings: () -> PlaybackSettings,
    private val assOutput: AssOutput,
) : DefaultRenderersFactory(context) {
    /** ASS / SSA through libass first (typesetting, karaoke, the file's fonts); other text formats as usual. */
    override fun buildTextRenderers(
        context: Context,
        output: TextOutput,
        outputLooper: Looper,
        extensionRendererMode: Int,
        out: ArrayList<Renderer>,
    ) {
        if (LibAss.isAvailable) out.add(AssSubtitleRenderer(assOutput))
        super.buildTextRenderers(context, output, outputLooper, extensionRendererMode, out)
    }

    init {
        setEnableDecoderFallback(true)
        setExtensionRendererMode(EXTENSION_RENDERER_MODE_OFF)
        setEnableAudioFloatOutput(true)
    }

    override fun buildVideoRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        eventHandler: Handler,
        eventListener: VideoRendererEventListener,
        allowedVideoJoiningTimeMs: Long,
        out: ArrayList<Renderer>,
    ) {
        super.buildVideoRenderers(
            context,
            EXTENSION_RENDERER_MODE_OFF,
            mediaCodecSelector,
            enableDecoderFallback,
            eventHandler,
            eventListener,
            allowedVideoJoiningTimeMs,
            out,
        )
        if (settings().softwareVideoFallback) {
            out += FfmpegVideoRenderer(
                allowedVideoJoiningTimeMs,
                eventHandler,
                eventListener,
                MAX_DROPPED_VIDEO_FRAME_COUNT_TO_NOTIFY,
            )
        }
    }

    override fun buildAudioRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        audioSink: AudioSink,
        eventHandler: Handler,
        eventListener: AudioRendererEventListener,
        out: ArrayList<Renderer>,
    ) {
        out += MediaCodecAudioRenderer(
            context,
            codecAdapterFactory,
            AudioCodecSelector(capabilities) { settings().dolbyAudioDecoder },
            enableDecoderFallback,
            eventHandler,
            eventListener,
            audioSink,
        )
        out += FfmpegAudioRenderer(eventHandler, eventListener, audioSink)
    }
}
