package dev.forcetower.candela.player.dovi.gl

import android.media.MediaFormat
import androidx.media3.common.Format
import androidx.media3.exoplayer.video.VideoFrameMetadataListener
import dev.forcetower.candela.dovi.DoviReshapeParams
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentSkipListMap

/**
 * Connects Dolby Vision reshaping parameters to the frames the GL renderer receives.
 *
 * - The extractor stores each sample's parameters by presentation time (loading thread).
 * - Media3 reports, just before releasing a frame to the decoder's surface, its presentation
 *   time and the release time it will carry as the buffer timestamp (playback thread).
 * - The GL renderer reads the SurfaceTexture timestamp and looks the parameters up (GL thread).
 */
class DoviFrameTimeline : VideoFrameMetadataListener {
    private val paramsByTimeUs = ConcurrentSkipListMap<Long, DoviReshapeParams>()
    private val timeUsByReleaseNs = ConcurrentHashMap<Long, Long>()

    @Volatile var lastParams: DoviReshapeParams? = null
        private set

    fun put(timeUs: Long, params: DoviReshapeParams) {
        paramsByTimeUs[timeUs] = params
        lastParams = params
        // Keep a bounded window (a few seconds of video ahead of playback).
        while (paramsByTimeUs.size > MAX_ENTRIES) paramsByTimeUs.pollFirstEntry()
    }

    override fun onVideoFrameAboutToBeRendered(
        presentationTimeUs: Long,
        releaseTimeNs: Long,
        format: Format,
        mediaFormat: MediaFormat?,
    ) {
        timeUsByReleaseNs[releaseTimeNs] = presentationTimeUs
        if (timeUsByReleaseNs.size > MAX_ENTRIES) timeUsByReleaseNs.clear()
    }

    /** Parameters for the frame carrying [bufferTimestampNs], or the most recent ones. */
    fun paramsForBuffer(bufferTimestampNs: Long): DoviReshapeParams? {
        val timeUs = timeUsByReleaseNs.remove(bufferTimestampNs) ?: return lastParams
        // Exact sample first; otherwise the closest earlier one (the shot's metadata).
        return paramsByTimeUs[timeUs] ?: paramsByTimeUs.floorEntry(timeUs)?.value ?: lastParams
    }

    fun clear() {
        paramsByTimeUs.clear()
        timeUsByReleaseNs.clear()
    }

    private companion object {
        const val MAX_ENTRIES = 600
    }
}
