package dev.forcetower.candela.ass

import android.graphics.Bitmap
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.exoplayer.BaseRenderer
import androidx.media3.exoplayer.FormatHolder
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.source.MediaSource
import kotlin.math.abs

/**
 * Renders ASS / SSA subtitles with libass: positioning, karaoke, transforms, fades and the file's
 * own fonts, which Media3's built-in parser reduces to plain text. Takes raw `text/x-ssa` samples
 * (see [AssSubtitleParserFactory]) and draws into [output], shown by [AssSubtitleView].
 *
 * Embedded tracks arrive as Matroska events (header in the format's initialization data); a
 * sidecar file arrives as one sample holding the whole script.
 */
class AssSubtitleRenderer(private val output: AssOutput) : BaseRenderer(C.TRACK_TYPE_TEXT) {
    private val formatHolder = FormatHolder()
    private val buffer = DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL)
    private val rect = IntArray(4)
    private val bitmaps = arrayOfNulls<Bitmap>(3)
    private var nextBitmap = 0

    private var handle = 0L
    private var hasScript = false
    private var fontsAdded = 0
    private var layoutVersion = -1
    private var lastRenderMs = Long.MIN_VALUE
    private var forceRender = true
    private var inputEnded = false

    override fun getName() = "AssSubtitleRenderer"

    override fun supportsFormat(format: Format): Int =
        if (format.sampleMimeType == MimeTypes.TEXT_SSA && LibAss.isAvailable) {
            RendererCapabilities.create(C.FORMAT_HANDLED)
        } else {
            RendererCapabilities.create(C.FORMAT_UNSUPPORTED_TYPE)
        }

    override fun onStreamChanged(formats: Array<out Format>, startPositionUs: Long, offsetUs: Long, mediaPeriodId: MediaSource.MediaPeriodId) {
        setUp(formats.first())
    }

    private fun setUp(format: Format) {
        releaseNative()
        handle = LibAss.nativeCreate(output.defaultFont)
        if (handle == 0L) return
        // Matroska: [format line, CodecPrivate]. A sidecar script brings its header in its sample.
        val header = format.initializationData.getOrNull(1)
        hasScript = header != null
        if (header != null) LibAss.nativeSetHeader(handle, header)
        fontsAdded = 0
        layoutVersion = -1
        forceRender = true
        inputEnded = false
        output.onFontsNeeded?.invoke()
    }

    override fun onPositionReset(positionUs: Long, joining: Boolean, sampleStreamIsResetToKeyFrame: Boolean) {
        // libass keeps the events it has seen (re-reads are ignored by ReadOrder); just redraw.
        inputEnded = false
        forceRender = true
        lastRenderMs = Long.MIN_VALUE
    }

    override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
        if (handle == 0L) return
        val fonts = output.fonts
        while (fontsAdded < fonts.size) {
            val font = fonts[fontsAdded++]
            LibAss.nativeAddFont(handle, font.name, font.data)
            forceRender = true
        }
        readSamples()
        if (output.layoutVersion != layoutVersion) {
            layoutVersion = output.layoutVersion
            LibAss.nativeSetFrameSize(handle, output.frameWidth, output.frameHeight, output.videoWidth, output.videoHeight)
            LibAss.nativeSetLinePosition(handle, output.linePosition)
            forceRender = true
        }
        if (output.frameWidth <= 0 || output.frameHeight <= 0) return
        val nowMs = (positionUs - streamOffsetUs) / 1000
        if (!forceRender && abs(nowMs - lastRenderMs) < MIN_FRAME_INTERVAL_MS) return
        lastRenderMs = nowMs
        val change = LibAss.nativeRender(handle, nowMs, rect)
        if (change < 0 || (change == 0 && !forceRender)) return
        forceRender = false
        val width = rect[2]
        val height = rect[3]
        if (width <= 0 || height <= 0) {
            output.publish(null)
            return
        }
        val bitmap = obtainBitmap(width, height)
        if (LibAss.nativeBlend(handle, bitmap)) output.publish(AssFrame(bitmap, rect[0], rect[1], width, height))
    }

    private fun readSamples() {
        while (!inputEnded) {
            buffer.clear()
            when (readSource(formatHolder, buffer, 0)) {
                C.RESULT_BUFFER_READ -> {
                    if (buffer.isEndOfStream) {
                        inputEnded = true
                    } else {
                        buffer.flip()
                        feed(buffer)
                    }
                }
                C.RESULT_FORMAT_READ -> formatHolder.format?.let(::setUp)
                else -> return
            }
        }
    }

    private fun feed(sample: DecoderInputBuffer) {
        val data = sample.data ?: return
        val bytes = ByteArray(data.remaining())
        data.get(bytes)
        if (!hasScript) {
            // A sidecar .ass / .ssa: the whole file.
            LibAss.nativeLoadScript(handle, bytes)
            hasScript = true
            forceRender = true
            return
        }
        // Media3's Matroska sample: "Dialogue: 0:00:00:00,<duration>," + the block's event line.
        if (!startsWith(bytes, DIALOGUE)) return
        val firstComma = bytes.indexOf(','.code.toByte(), DIALOGUE.size)
        val secondComma = if (firstComma < 0) -1 else bytes.indexOf(','.code.toByte(), firstComma + 1)
        if (secondComma < 0) return
        val durationMs = parseTimecodeMs(String(bytes, firstComma + 1, secondComma - firstComma - 1, Charsets.US_ASCII))
        val startMs = (sample.timeUs - streamOffsetUs) / 1000
        LibAss.nativeAddEvent(handle, bytes, secondComma + 1, bytes.size - secondComma - 1, startMs, durationMs)
        forceRender = true
    }

    /** Three bitmaps in turn, so the one the overlay is drawing isn't the one being written. */
    private fun obtainBitmap(width: Int, height: Int): Bitmap {
        val index = nextBitmap
        nextBitmap = (nextBitmap + 1) % bitmaps.size
        val current = bitmaps[index]
        if (current != null && current.width >= width && current.height >= height) return current
        val bitmap = Bitmap.createBitmap(roundUp(maxOf(width, current?.width ?: 0)), roundUp(maxOf(height, current?.height ?: 0)), Bitmap.Config.ARGB_8888)
        bitmaps[index] = bitmap
        return bitmap
    }

    override fun isReady() = true

    override fun isEnded() = inputEnded

    override fun onDisabled() {
        releaseNative()
        output.publish(null)
    }

    override fun onReset() {
        bitmaps.fill(null)
    }

    private fun releaseNative() {
        if (handle != 0L) LibAss.nativeRelease(handle)
        handle = 0L
    }

    private companion object {
        /** Karaoke and moving signs at up to ~60 fps; static lines only redraw when they change. */
        const val MIN_FRAME_INTERVAL_MS = 15L
        val DIALOGUE = "Dialogue: ".toByteArray()

        fun roundUp(value: Int) = (value + 63) / 64 * 64

        fun startsWith(bytes: ByteArray, prefix: ByteArray) =
            bytes.size >= prefix.size && prefix.indices.all { bytes[it] == prefix[it] }

        fun ByteArray.indexOf(byte: Byte, from: Int): Int {
            for (i in from until size) if (this[i] == byte) return i
            return -1
        }

        /** "H:MM:SS:CC" (centiseconds) to milliseconds. */
        fun parseTimecodeMs(timecode: String): Long {
            val parts = timecode.trim().split(':', '.')
            if (parts.size != 4) return 0
            val (h, m, s, cs) = parts.map { it.toLongOrNull() ?: 0L }
            return ((h * 60 + m) * 60 + s) * 1000 + cs * 10
        }
    }
}
