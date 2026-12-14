package dev.forcetower.candela.player

import androidx.media3.exoplayer.source.MediaSource
import java.util.concurrent.Executors
import androidx.media3.common.VideoSize
import androidx.media3.common.Player
import dev.forcetower.candela.ass.MatroskaFonts
import dev.forcetower.candela.ass.LibAss
import dev.forcetower.candela.ass.AssSubtitleParserFactory
import dev.forcetower.candela.ass.AssOutput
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
    private val dolbyVision: DolbyVisionSession,
    /** ASS / SSA subtitles rendered by libass; the UI shows them with an AssSubtitleView. */
    val assSubtitles: AssOutput,
    private val httpClient: OkHttpClient,
    private val requestHeaders: Map<String, String>,
    private val context: Context,
    /** Media sources for the seek preview's frame extraction (Dolby Vision read as its HDR10 base). */
    private val thumbnailSourceFactory: MediaSource.Factory,
) {
    private var thumbnails: SeekThumbnails? = null

    /** Where decoded video goes (direct, or through the Dolby Vision profile 5 GPU path). */
    val videoOutput = VideoOutputController(exoPlayer, dolbyVision)

    private val fontLoader = Executors.newSingleThreadExecutor { Thread(it, "ass-fonts") }
    @Volatile private var fontGeneration = 0

    init {
        exoPlayer.addListener(object : Player.Listener {
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                assSubtitles.setVideoSize(videoSize.width, videoSize.height)
            }
        })
    }

    fun play(request: MediaRequest) {
        diagnostics.reset()
        videoOutput.reset()
        thumbnails?.close()
        thumbnails = null
        prepareAssFonts(request.uri)
        exoPlayer.setMediaItem(request.toMediaItem(), request.startPositionMs)
        exoPlayer.prepare()
        exoPlayer.playWhenReady = true
    }

    /**
     * ASS styles name fonts attached to the file: read them (range requests, only when an ASS
     * track is actually rendered) and hand them to the renderer.
     */
    private fun prepareAssFonts(uri: String) {
        val generation = ++fontGeneration
        assSubtitles.reset()
        var requested = false
        assSubtitles.onFontsNeeded = {
            if (!requested && (uri.startsWith("http://") || uri.startsWith("https://"))) {
                requested = true
                fontLoader.execute {
                    val fonts = MatroskaFonts(httpClient, uri, requestHeaders).load()
                    if (generation == fontGeneration) assSubtitles.fonts.addAll(fonts)
                }
            }
        }
    }

    /**
     * Frames for the seek preview of the current item, or null when there's none to make (no
     * item, or Dolby Vision profile 5, whose colours only the playback GPU path reconstructs).
     * Main thread only.
     */
    fun seekThumbnails(): SeekThumbnails? {
        if (dolbyVision.status.state == DolbyVisionSession.State.RESHAPED) return null
        thumbnails?.let { return it }
        val item = exoPlayer.currentMediaItem ?: return null
        return SeekThumbnails(context, item.buildUpon().setSubtitleConfigurations(emptyList()).build(), thumbnailSourceFactory)
            .also { thumbnails = it }
    }

    fun release() {
        thumbnails?.close()
        thumbnails = null
        fontLoader.shutdownNow()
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
            // ASS / SSA stay raw for libass (when it's available) instead of Media3's plain-text parse.
            if (LibAss.isAvailable) mediaSourceFactory.setSubtitleParserFactory(AssSubtitleParserFactory())
            val assOutput = AssOutput()

            val initial = settings()
            val trackSelector = DefaultTrackSelector(context).apply {
                parameters = buildUponParameters()
                    .setPreferredAudioLanguage(initial.preferredAudioLanguage)
                    .setPreferredTextLanguage(initial.preferredSubtitleLanguage)
                    // Prefer the richest audio track; the device downmixes or spatializes it.
                    .setConstrainAudioChannelCountToDeviceCapabilities(false)
                    .build()
            }

            val player = ExoPlayer.Builder(context, CandelaRenderersFactory(context, capabilities, settings, assOutput))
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
            val thumbnailSources = DefaultMediaSourceFactory(
                dataSourceFactory,
                DolbyVisionExtractorsFactory(
                    DefaultExtractorsFactory(),
                    DolbyVisionPolicy(capabilities) { DolbyVisionMode.HDR10 },
                    DolbyVisionSession(),
                ),
            )
            return CandelaPlayer(
                player, diagnostics, capabilities, dolbyVision, assOutput, httpClient, requestHeaders,
                context, thumbnailSources,
            )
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
