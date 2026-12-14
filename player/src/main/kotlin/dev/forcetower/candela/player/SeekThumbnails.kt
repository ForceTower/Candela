package dev.forcetower.candela.player

import android.content.Context
import android.graphics.Bitmap
import android.util.LruCache
import androidx.media3.common.MediaItem
import androidx.media3.effect.Presentation
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.inspector.frame.FrameExtractor
import com.google.common.util.concurrent.FutureCallback
import com.google.common.util.concurrent.Futures
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Frames for the seek preview, decoded apart from playback by Media3's FrameExtractor: the
 * keyframe nearest the position, scaled to [HEIGHT] px and tone-mapped to SDR. One extraction runs
 * at a time and always goes to the latest position asked for, so a fast swipe doesn't queue up
 * work; recent frames are cached. Must be used from the main thread.
 */
class SeekThumbnails(context: Context, mediaItem: MediaItem, mediaSourceFactory: MediaSource.Factory) : AutoCloseable {
    private val executor = context.mainExecutor
    private val extractor = FrameExtractor.Builder(context, mediaItem)
        .setSeekParameters(SeekParameters.CLOSEST_SYNC)
        .setEffects(listOf(Presentation.createForHeight(HEIGHT)))
        .setMediaSourceFactory(mediaSourceFactory)
        .build()
    private val cache = LruCache<Long, Bitmap>(CACHE_FRAMES)
    private val mutableThumbnail = MutableStateFlow<Bitmap?>(null)
    private var inFlight = false
    private var wanted: Long? = null
    private var closed = false

    /** The frame for the last requested position (or the nearest one extracted so far). */
    val thumbnail: StateFlow<Bitmap?> = mutableThumbnail.asStateFlow()

    fun request(positionMs: Long) {
        cache[bucket(positionMs)]?.let {
            mutableThumbnail.value = it
            wanted = null
            return
        }
        wanted = positionMs
        if (!inFlight) extractNext()
    }

    /** Forget the shown frame (a new preview starts empty instead of showing an old position). */
    fun clear() {
        wanted = null
        mutableThumbnail.value = null
    }

    private fun extractNext() {
        val target = wanted ?: return
        if (closed) return
        wanted = null
        inFlight = true
        Futures.addCallback(
            extractor.getFrame(target),
            object : FutureCallback<FrameExtractor.Frame> {
                override fun onSuccess(frame: FrameExtractor.Frame) {
                    inFlight = false
                    cache.put(bucket(target), frame.bitmap)
                    mutableThumbnail.value = frame.bitmap
                    extractNext()
                }

                override fun onFailure(t: Throwable) {
                    inFlight = false
                    extractNext()
                }
            },
            executor,
        )
    }

    override fun close() {
        closed = true
        extractor.close()
    }

    private companion object {
        const val HEIGHT = 270
        const val CACHE_FRAMES = 60
        const val BUCKET_MS = 2_000L

        fun bucket(positionMs: Long) = positionMs / BUCKET_MS
    }
}
