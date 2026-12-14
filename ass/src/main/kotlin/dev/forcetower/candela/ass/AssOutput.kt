package dev.forcetower.candela.ass

import android.graphics.Bitmap
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** One rendered subtitle frame: [bitmap]'s top-left [width] x [height] goes at ([left], [top]) of the overlay. */
class AssFrame(val bitmap: Bitmap, val left: Int, val top: Int, val width: Int, val height: Int)

/** A font attached to the media file. */
class AssFont(val name: String, val data: ByteArray)

/**
 * What the ASS renderer (playback thread) and the overlay view (UI thread) share: the overlay's
 * size and line position, the video's size, the file's fonts, and the latest rendered frame.
 */
class AssOutput {
    @Volatile var frameWidth = 0
        private set

    @Volatile var frameHeight = 0
        private set

    @Volatile var videoWidth = 0
        private set

    @Volatile var videoHeight = 0
        private set

    /** How far plain bottom subtitles are lifted (0..100, see libass's line position). */
    @Volatile var linePosition = 0.0
        private set

    private val layout = AtomicInteger()

    /** Changes whenever the layout does, so the renderer knows to reconfigure. */
    val layoutVersion: Int get() = layout.get()

    /** Fonts attached to the current file (filled in while it plays). */
    val fonts = CopyOnWriteArrayList<AssFont>()

    /** Asked for when an ASS track starts rendering: loads the current file's fonts, once. */
    @Volatile var onFontsNeeded: (() -> Unit)? = null

    private val frame = AtomicReference<AssFrame?>(null)

    /** Notified (from any thread) when there's a new frame to draw. */
    @Volatile var onFrame: (() -> Unit)? = null

    /** A font file that covers Latin and CJK, used when a style's font isn't attached. */
    val defaultFont: String? by lazy { DEFAULT_FONTS.firstOrNull { File(it).canRead() } }

    val currentFrame: AssFrame? get() = frame.get()

    fun setFrameSize(width: Int, height: Int) {
        if (width == frameWidth && height == frameHeight) return
        frameWidth = width
        frameHeight = height
        layout.incrementAndGet()
    }

    fun setVideoSize(width: Int, height: Int) {
        if (width == videoWidth && height == videoHeight) return
        videoWidth = width
        videoHeight = height
        layout.incrementAndGet()
    }

    fun setLinePosition(position: Double) {
        if (position == linePosition) return
        linePosition = position
        layout.incrementAndGet()
    }

    fun publish(newFrame: AssFrame?) {
        frame.set(newFrame)
        onFrame?.invoke()
    }

    /** A new file: drop the previous one's fonts and picture. */
    fun reset() {
        fonts.clear()
        publish(null)
    }

    private companion object {
        val DEFAULT_FONTS = listOf(
            "/system/fonts/NotoSansCJK-Regular.ttc",
            "/system/fonts/Roboto-Regular.ttf",
            "/system/fonts/DroidSans.ttf",
        )
    }
}
