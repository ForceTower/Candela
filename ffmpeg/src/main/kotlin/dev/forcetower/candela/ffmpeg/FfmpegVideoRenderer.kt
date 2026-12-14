package dev.forcetower.candela.ffmpeg

import android.os.Handler
import android.view.Surface
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.decoder.CryptoConfig
import androidx.media3.decoder.VideoDecoderOutputBuffer
import androidx.media3.decoder.ffmpeg.FfmpegDecoderException
import androidx.media3.decoder.ffmpeg.FfmpegLibrary
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.video.DecoderVideoRenderer
import androidx.media3.exoplayer.video.VideoRendererEventListener

/**
 * Software video renderer for formats phones rarely decode in hardware. It is placed after the
 * MediaCodec renderer, so it only wins when MediaCodec can't play a track (no decoder, or a
 * profile like H.264 High 10 the hardware rejects).
 */
class FfmpegVideoRenderer(
    allowedJoiningTimeMs: Long,
    eventHandler: Handler?,
    eventListener: VideoRendererEventListener?,
    maxDroppedFramesToNotify: Int,
    private val threads: Int = defaultThreads(),
) : DecoderVideoRenderer(allowedJoiningTimeMs, eventHandler, eventListener, maxDroppedFramesToNotify) {
    private var decoder: FfmpegVideoDecoder? = null

    override fun getName(): String = "FfmpegVideoRenderer"

    override fun supportsFormat(format: Format): Int {
        val mimeType = format.sampleMimeType
        if (mimeType == null || mimeType !in SUPPORTED_MIME_TYPES || !FfmpegLibrary.supportsFormat(mimeType)) {
            return RendererCapabilities.create(C.FORMAT_UNSUPPORTED_TYPE)
        }
        if (format.cryptoType != C.CRYPTO_TYPE_NONE) return RendererCapabilities.create(C.FORMAT_UNSUPPORTED_DRM)
        return RendererCapabilities.create(
            C.FORMAT_HANDLED,
            RendererCapabilities.ADAPTIVE_SEAMLESS,
            RendererCapabilities.TUNNELING_NOT_SUPPORTED,
        )
    }

    override fun createDecoder(format: Format, cryptoConfig: CryptoConfig?): FfmpegVideoDecoder {
        val inputSize = if (format.maxInputSize != Format.NO_VALUE) format.maxInputSize else DEFAULT_INPUT_BUFFER_SIZE
        return FfmpegVideoDecoder(NUM_INPUT_BUFFERS, NUM_OUTPUT_BUFFERS, inputSize, threads, format).also { decoder = it }
    }

    override fun renderOutputBufferToSurface(outputBuffer: VideoDecoderOutputBuffer, surface: Surface) {
        val current = decoder ?: throw FfmpegDecoderException("Render before the decoder was created")
        try {
            current.renderToSurface(outputBuffer, surface)
        } finally {
            outputBuffer.release()
        }
    }

    override fun setDecoderOutputMode(outputMode: Int) {
        decoder?.outputMode = outputMode
    }

    override fun canReuseDecoder(decoderName: String, oldFormat: Format, newFormat: Format): DecoderReuseEvaluation {
        val same = oldFormat.sampleMimeType == newFormat.sampleMimeType &&
            oldFormat.initializationData.size == newFormat.initializationData.size &&
            oldFormat.initializationData.zip(newFormat.initializationData).all { (a, b) -> a.contentEquals(b) }
        return DecoderReuseEvaluation(
            decoderName,
            oldFormat,
            newFormat,
            if (same) DecoderReuseEvaluation.REUSE_RESULT_YES_WITHOUT_RECONFIGURATION else DecoderReuseEvaluation.REUSE_RESULT_NO,
            if (same) 0 else DecoderReuseEvaluation.DISCARD_REASON_INITIALIZATION_DATA_CHANGED,
        )
    }

    private companion object {
        const val NUM_INPUT_BUFFERS = 4
        const val NUM_OUTPUT_BUFFERS = 8
        const val DEFAULT_INPUT_BUFFER_SIZE = 1920 * 1080 * 3 / 2

        val SUPPORTED_MIME_TYPES = setOf(
            MimeTypes.VIDEO_H264,
            MimeTypes.VIDEO_MPEG,
            MimeTypes.VIDEO_MPEG2,
            MimeTypes.VIDEO_VC1,
            MimeTypes.VIDEO_MP4V,
        )

        fun defaultThreads(): Int = Runtime.getRuntime().availableProcessors().coerceIn(2, 8)
    }
}
