package dev.forcetower.candela.ffmpeg

import android.view.Surface
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.decoder.SimpleDecoder
import androidx.media3.decoder.VideoDecoderOutputBuffer
import androidx.media3.decoder.ffmpeg.FfmpegDecoderException
import androidx.media3.decoder.ffmpeg.FfmpegLibrary

/**
 * Software video decoder backed by libavcodec. Frames are kept natively (one slot per output
 * buffer) and copied into the output [Surface] when rendered.
 *
 * Decoding is one packet in, at most one frame out: while libavcodec fills its reordering /
 * frame-threading delay, outputs are marked skipped, and frames then trail their packets.
 */
class FfmpegVideoDecoder(
    numInputBuffers: Int,
    numOutputBuffers: Int,
    initialInputBufferSize: Int,
    threads: Int,
    format: Format,
) : SimpleDecoder<DecoderInputBuffer, VideoDecoderOutputBuffer, FfmpegDecoderException>(
    // SimpleDecoder fills both arrays itself (createInputBuffer / createOutputBuffer).
    @Suppress("UNCHECKED_CAST") (arrayOfNulls<DecoderInputBuffer>(numInputBuffers) as Array<DecoderInputBuffer>),
    @Suppress("UNCHECKED_CAST") (arrayOfNulls<VideoDecoderOutputBuffer>(numOutputBuffers) as Array<VideoDecoderOutputBuffer>),
) {
    private val codecName: String = format.sampleMimeType?.let(FfmpegLibrary::getCodecName)
        ?: throw FfmpegDecoderException("Unsupported format ${format.sampleMimeType}")
    private val nativeContext: Long
    private val frameInfo = LongArray(3)

    @Volatile private var released = false

    @Volatile var outputMode: Int = C.VIDEO_OUTPUT_MODE_NONE

    init {
        if (!FfmpegLibrary.isAvailable()) throw FfmpegDecoderException("Failed to load FFmpeg")
        nativeContext = ffmpegVideoInit(codecName, extraData(format), threads)
        if (nativeContext == 0L) throw FfmpegDecoderException("Failed to initialize $codecName decoder")
        setInitialInputBufferSize(initialInputBufferSize)
    }

    override fun getName(): String = "ffmpeg-$codecName"

    override fun createInputBuffer() = DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_DIRECT)

    override fun createOutputBuffer() =
        VideoDecoderOutputBuffer { releaseOutputBuffer(it) }.apply { decoderPrivate = NO_SLOT }

    override fun createUnexpectedDecodeException(error: Throwable) =
        FfmpegDecoderException("Unexpected decode error", error)

    override fun decode(
        inputBuffer: DecoderInputBuffer,
        outputBuffer: VideoDecoderOutputBuffer,
        reset: Boolean,
    ): FfmpegDecoderException? {
        if (reset) ffmpegVideoFlush(nativeContext)
        val data = inputBuffer.data ?: return null
        val slot = ffmpegVideoDecode(nativeContext, data, data.limit(), inputBuffer.timeUs, frameInfo)
        when {
            slot == ERROR -> return FfmpegDecoderException("$codecName decoding failed")
            slot < 0 -> {
                outputBuffer.init(inputBuffer.timeUs, outputMode, null)
                outputBuffer.decoderPrivate = NO_SLOT
                outputBuffer.shouldBeSkipped = true
            }
            else -> {
                val timeUs = frameInfo[0]
                outputBuffer.init(timeUs, outputMode, null)
                outputBuffer.initForPrivateFrame(frameInfo[1].toInt(), frameInfo[2].toInt())
                outputBuffer.decoderPrivate = slot.toLong()
                // Reordering: decide on the frame's own time, not the packet's.
                outputBuffer.shouldBeSkipped = !isAtLeastOutputStartTimeUs(timeUs)
            }
        }
        return null
    }

    override fun releaseOutputBuffer(outputBuffer: VideoDecoderOutputBuffer) {
        val slot = outputBuffer.decoderPrivate
        if (slot >= 0 && !released) ffmpegVideoReleaseFrame(nativeContext, slot.toInt())
        outputBuffer.decoderPrivate = NO_SLOT
        super.releaseOutputBuffer(outputBuffer)
    }

    /** Copies the buffer's frame into [surface]. */
    fun renderToSurface(outputBuffer: VideoDecoderOutputBuffer, surface: Surface) {
        if (outputBuffer.mode != C.VIDEO_OUTPUT_MODE_SURFACE_YUV) throw FfmpegDecoderException("Invalid output mode")
        val slot = outputBuffer.decoderPrivate
        if (slot < 0 || ffmpegVideoRender(nativeContext, surface, slot.toInt()) != 0) {
            throw FfmpegDecoderException("Failed to render $codecName frame")
        }
    }

    override fun release() {
        super.release()
        released = true
        ffmpegVideoRelease(nativeContext)
    }

    private external fun ffmpegVideoInit(codecName: String, extraData: ByteArray?, threads: Int): Long

    private external fun ffmpegVideoDecode(context: Long, data: java.nio.ByteBuffer, size: Int, timeUs: Long, info: LongArray): Int

    private external fun ffmpegVideoFlush(context: Long)

    private external fun ffmpegVideoReleaseFrame(context: Long, slot: Int)

    private external fun ffmpegVideoRender(context: Long, surface: Surface, slot: Int): Int

    private external fun ffmpegVideoRelease(context: Long)

    private companion object {
        const val ERROR = -2
        const val NO_SLOT = -1L

        /** Codec configuration (SPS/PPS, VC-1 sequence header, ...) concatenated as extradata. */
        fun extraData(format: Format): ByteArray? {
            if (format.initializationData.isEmpty()) return null
            val out = java.io.ByteArrayOutputStream()
            format.initializationData.forEach(out::write)
            return out.toByteArray()
        }
    }
}
