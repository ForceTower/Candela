package dev.forcetower.candela.player.dovi.gl

import android.media.MediaFormat
import androidx.media3.common.Format
import androidx.media3.exoplayer.video.VideoFrameMetadataListener
import dev.forcetower.candela.dovi.DoviReshapeParams
import java.util.concurrent.ConcurrentSkipListMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

/**
 * Connects Dolby Vision reshaping parameters to the frames the GL renderer receives.
 *
 * - The extractor stores each sample's parameters by presentation time (loading thread). It runs
 *   up to the player's whole buffer (minutes) ahead of what is on screen.
 * - Media3 reports, just before releasing a frame to the decoder's surface, its presentation
 *   time and the release time it will carry as the buffer timestamp (playback thread). Entries
 *   well behind that frame are dropped there.
 * - The GL renderer reads the SurfaceTexture timestamp and looks the parameters up (GL thread).
 *
 * Frames of one shot usually carry the same reshaping, so equal parameters share one object and
 * a long buffer costs little more than the map entries.
 */
class DoviFrameTimeline : VideoFrameMetadataListener {
    private val paramsByTimeUs = ConcurrentSkipListMap<Long, DoviReshapeParams>()
    private val timeUsByReleaseNs = ConcurrentSkipListMap<Long, Long>()

    @Volatile private var lastPut: DoviReshapeParams? = null
    @Volatile private var lastRendered: DoviReshapeParams? = null

    /** Lookups that found the frame's own parameters. */
    val exactFrames = AtomicLong()

    /** Lookups that used the closest earlier frame's parameters (same shot, normally). */
    val nearestFrames = AtomicLong()

    /** Lookups with no parameters for the frame: the previous frame's were reused (or none). */
    val unmatchedFrames = AtomicLong()

    // Frame rate from the presentation times of rendered frames (the format often has none).
    private val frameDeltas = LongArray(RATE_WINDOW)
    private var deltaCount = 0
    private var deltaIndex = 0
    private var lastPresentationUs = Long.MIN_VALUE

    /** Estimated content frame rate (0 until known). */
    @Volatile var frameRate = 0f
        private set

    /** Called (on the playback thread) when [frameRate] changes. */
    @Volatile var onFrameRateChanged: ((Float) -> Unit)? = null

    fun put(timeUs: Long, params: DoviReshapeParams) {
        val previous = lastPut
        val shared = if (previous != null && previous.sameReshaping(params)) previous else params
        paramsByTimeUs[timeUs] = shared
        lastPut = shared
        // Safety net only: entries are normally dropped as playback passes them.
        while (paramsByTimeUs.size > MAX_ENTRIES) paramsByTimeUs.pollFirstEntry()
    }

    override fun onVideoFrameAboutToBeRendered(
        presentationTimeUs: Long,
        releaseTimeNs: Long,
        format: Format,
        mediaFormat: MediaFormat?,
    ) {
        timeUsByReleaseNs[releaseTimeNs] = presentationTimeUs
        estimateFrameRate(presentationTimeUs)
        // Keep a little history for frames the GL thread hasn't picked up yet.
        paramsByTimeUs.headMap(presentationTimeUs - KEEP_BEHIND_US).clear()
    }

    /** Parameters for the frame carrying [bufferTimestampNs]. */
    fun paramsForBuffer(bufferTimestampNs: Long): DoviReshapeParams? {
        val timeUs = timeUsByReleaseNs.remove(bufferTimestampNs)
        // Frames the SurfaceTexture skipped never get looked up.
        timeUsByReleaseNs.headMap(bufferTimestampNs).clear()
        val params = timeUs?.let { t ->
            paramsByTimeUs[t]?.also { exactFrames.incrementAndGet() }
                ?: paramsByTimeUs.floorEntry(t)?.value?.also { nearestFrames.incrementAndGet() }
        }
        if (params == null) {
            unmatchedFrames.incrementAndGet()
            return lastRendered
        }
        lastRendered = params
        return params
    }

    private fun estimateFrameRate(presentationTimeUs: Long) {
        val last = lastPresentationUs
        lastPresentationUs = presentationTimeUs
        if (last == Long.MIN_VALUE) return
        val delta = presentationTimeUs - last
        if (delta !in 1..MAX_FRAME_DELTA_US) {
            deltaCount = 0 // A seek or a discontinuity.
            return
        }
        frameDeltas[deltaIndex] = delta
        deltaIndex = (deltaIndex + 1) % RATE_WINDOW
        if (deltaCount < RATE_WINDOW) deltaCount++
        if (deltaCount < RATE_WINDOW) return
        // Mean of the frame intervals (container timestamps are often rounded to 1 ms), leaving out
        // gaps from dropped frames.
        val median = frameDeltas.sorted()[RATE_WINDOW / 2]
        val steady = frameDeltas.filter { abs(it - median) <= median / 4 }
        val measured = 1_000_000f * steady.size / steady.sum()
        val rate = STANDARD_RATES.minBy { abs(it - measured) }.takeIf { abs(it - measured) < 0.05f } ?: measured
        if (abs(rate - frameRate) > 0.01f) {
            frameRate = rate
            onFrameRateChanged?.invoke(rate)
        }
    }

    fun clear() {
        deltaCount = 0
        deltaIndex = 0
        lastPresentationUs = Long.MIN_VALUE
        frameRate = 0f
        paramsByTimeUs.clear()
        timeUsByReleaseNs.clear()
        lastPut = null
        lastRendered = null
        exactFrames.set(0)
        nearestFrames.set(0)
        unmatchedFrames.set(0)
    }

    private companion object {
        /** A two-minute buffer of 60 fps video, with room to spare. */
        const val MAX_ENTRIES = 20_000
        const val KEEP_BEHIND_US = 2_000_000L
        const val RATE_WINDOW = 96
        const val MAX_FRAME_DELTA_US = 200_000L
        val STANDARD_RATES = floatArrayOf(23.976f, 24f, 25f, 29.97f, 30f, 47.952f, 48f, 50f, 59.94f, 60f)
    }
}
