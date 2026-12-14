package dev.forcetower.candela.player.dovi.gl

import android.media.MediaFormat
import androidx.media3.common.Format
import androidx.media3.exoplayer.video.VideoFrameMetadataListener
import dev.forcetower.candela.dovi.DoviReshapeParams
import java.util.concurrent.ConcurrentSkipListMap
import java.util.concurrent.atomic.AtomicLong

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

    fun clear() {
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
    }
}
