package dev.forcetower.candela.player

import android.content.Context
import android.net.Uri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.extractor.DefaultExtractorsFactory
import dev.forcetower.candela.player.dovi.DolbyVisionExtractorsFactory
import dev.forcetower.candela.player.dovi.DolbyVisionPolicy
import dev.forcetower.candela.player.dovi.DolbyVisionSession
import okhttp3.OkHttpClient

/** Something to play: a URL (or file/content URI) plus optional sidecar subtitles. */
data class MediaRequest(
    val uri: String,
    val title: String? = null,
    val subtitle: String? = null,
    val startPositionMs: Long = 0,
    val externalSubtitles: List<ExternalSubtitle> = emptyList(),
)

data class ExternalSubtitle(
    val id: String,
    val uri: String,
    val codec: String,
    val language: String?,
    val label: String?,
    val forced: Boolean = false,
) {
    val mimeType: String?
        get() = when (codec.lowercase()) {
            "srt", "subrip" -> MimeTypes.APPLICATION_SUBRIP
            "ass", "ssa" -> MimeTypes.TEXT_SSA
            "vtt", "webvtt" -> MimeTypes.TEXT_VTT
            "ttml" -> MimeTypes.APPLICATION_TTML
            else -> null
        }
}

/** An [ExoPlayer] configured for Candela, with its diagnostics. */
class CandelaPlayer private constructor(
    val exoPlayer: ExoPlayer,
    val diagnostics: PlaybackDiagnostics,
    val capabilities: DeviceCapabilities,
    dolbyVision: DolbyVisionSession,
) {
    /** Where decoded video goes (direct, or through the Dolby Vision profile 5 GPU path). */
    val videoOutput = VideoOutputController(exoPlayer, dolbyVision)

    fun play(request: MediaRequest) {
        diagnostics.reset()
        videoOutput.reset()
        exoPlayer.setMediaItem(request.toMediaItem(), request.startPositionMs)
        exoPlayer.prepare()
        exoPlayer.playWhenReady = true
    }

    fun release() {
        videoOutput.release()
        exoPlayer.release()
    }

    companion object {
        /**
         * @param requestHeaders headers sent with every media request (Plex authentication).
         */
        fun create(
            context: Context,
            capabilities: DeviceCapabilities,
            httpClient: OkHttpClient,
            requestHeaders: Map<String, String>,
            looper: android.os.Looper? = null,
            settings: () -> PlaybackSettings,
        ): CandelaPlayer {
            val dolbyVision = DolbyVisionSession()
            val diagnostics = PlaybackDiagnostics(dolbyVision)

            val httpFactory = OkHttpDataSource.Factory(httpClient).setDefaultRequestProperties(requestHeaders)
            val dataSourceFactory = DefaultDataSource.Factory(context, httpFactory)
            val extractors = DolbyVisionExtractorsFactory(
                DefaultExtractorsFactory().setConstantBitrateSeekingEnabled(true),
                DolbyVisionPolicy(capabilities) { settings().dolbyVisionMode },
                dolbyVision,
            )
            val mediaSourceFactory = DefaultMediaSourceFactory(dataSourceFactory, extractors)

            val initial = settings()
            val trackSelector = DefaultTrackSelector(context).apply {
                parameters = buildUponParameters()
                    .setPreferredAudioLanguage(initial.preferredAudioLanguage)
                    .setPreferredTextLanguage(initial.preferredSubtitleLanguage)
                    // Prefer the richest audio track; the device downmixes or spatializes it.
                    .setConstrainAudioChannelCountToDeviceCapabilities(false)
                    .build()
            }

            val player = ExoPlayer.Builder(context, CandelaRenderersFactory(context, capabilities, settings))
                .setMediaSourceFactory(mediaSourceFactory)
                .setTrackSelector(trackSelector)
                .setLoadControl(loadControl())
                .setAudioAttributes(
                    AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
                    true,
                )
                .setHandleAudioBecomingNoisy(true)
                .setWakeMode(C.WAKE_MODE_NETWORK)
                .setSeekBackIncrementMs(10_000)
                .setSeekForwardIncrementMs(10_000)
                .apply { if (looper != null) setLooper(looper) }
                .build()
            player.addAnalyticsListener(diagnostics)
            return CandelaPlayer(player, diagnostics, capabilities, dolbyVision)
        }

        /**
         * Large buffers for high bitrate remuxes (UHD Blu-ray peaks above 100 Mbit/s). Media3
         * buffers in the Java heap, so the byte target is bounded by the (large) heap size.
         */
        private fun loadControl(): DefaultLoadControl {
            val maxHeap = Runtime.getRuntime().maxMemory()
            val targetBytes = (maxHeap / 3).coerceIn(64L * 1024 * 1024, 384L * 1024 * 1024).toInt()
            return DefaultLoadControl.Builder()
                .setBufferDurationsMs(30_000, 120_000, 2_000, 4_000)
                .setTargetBufferBytes(targetBytes)
                .setPrioritizeTimeOverSizeThresholds(false)
                .build()
        }
    }
}

fun MediaRequest.toMediaItem(): MediaItem {
    val subtitles = externalSubtitles.mapNotNull { sub ->
        val mime = sub.mimeType ?: return@mapNotNull null
        MediaItem.SubtitleConfiguration.Builder(Uri.parse(sub.uri))
            .setId(sub.id)
            .setMimeType(mime)
            .setLanguage(sub.language)
            .setLabel(sub.label)
            .setSelectionFlags(if (sub.forced) C.SELECTION_FLAG_FORCED else 0)
            .build()
    }
    return MediaItem.Builder()
        .setUri(uri)
        .setMediaMetadata(MediaMetadata.Builder().setTitle(title).setSubtitle(subtitle).setArtist(subtitle).build())
        .setSubtitleConfigurations(subtitles)
        .build()
}
