package dev.forcetower.candela.player

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import dev.forcetower.candela.AppContainer
import dev.forcetower.candela.plex.PlexMetadata
import dev.forcetower.candela.plex.PlexPart
import dev.forcetower.candela.plex.PlexServerClient
import dev.forcetower.candela.plex.PlexStream
import dev.forcetower.candela.ui.MediaInfo
import dev.forcetower.candela.ui.userMessage
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import dev.forcetower.candela.data.SessionState
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale

sealed interface PlaybackSource {
    data class Plex(val ratingKey: String, val mediaIndex: Int, val startMs: Long) : PlaybackSource

    data class Local(val uri: Uri) : PlaybackSource
}

data class PlayerUi(
    val title: String = "",
    val subtitle: String? = null,
    val loading: Boolean = true,
    val error: String? = null,
)

/** One selectable audio or subtitle track. */
data class TrackOption(
    val group: Tracks.Group?,
    val trackIndex: Int,
    val label: String,
    val detail: String?,
    val selected: Boolean,
)

data class TrackMenu(val audio: List<TrackOption> = emptyList(), val subtitles: List<TrackOption> = emptyList())

class PlayerViewModel(private val container: AppContainer, initialSource: PlaybackSource) : ViewModel() {
    // Resolved in loadPlex: the session may still be restoring when the player is the first
    // screen (process recreation, deep links).
    @Volatile private var server: PlexServerClient? = container.session.currentServer

    /** Adds the Plex headers of whichever server is active to every media request. */
    private val mediaHttp = container.http.newBuilder().addInterceptor { chain ->
        val request = chain.request().newBuilder().apply {
            server?.requestHeaders?.forEach { (name, value) -> header(name, value) }
        }.build()
        chain.proceed(request)
    }.build()

    val player: CandelaPlayer = CandelaPlayer.create(
        context = container.context,
        capabilities = container.capabilities,
        httpClient = mediaHttp,
        requestHeaders = emptyMap(),
    ) { container.playbackSettings.value }

    private val mutableUi = MutableStateFlow(PlayerUi())
    val ui = mutableUi.asStateFlow()
    private val mutableTracks = MutableStateFlow(TrackMenu())
    val tracks = mutableTracks.asStateFlow()

    private var item: PlexMetadata? = null
    private var part: PlexPart? = null
    private var appliedPlexSelection = false
    private var reporterJob: Job? = null
    private var scrobbled = false

    private val listener = object : Player.Listener {
        override fun onTracksChanged(tracks: Tracks) {
            applyPlexSelectionOnce(tracks)
            mutableTracks.value = buildMenu(tracks)
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_READY) mutableUi.value = mutableUi.value.copy(loading = false)
            if (playbackState == Player.STATE_ENDED) markWatched()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            report(if (isPlaying) PlexServerClient.PlaybackState.PLAYING else PlexServerClient.PlaybackState.PAUSED)
        }

        override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
            mutableUi.value = mutableUi.value.copy(loading = false, error = describeError(error))
        }
    }

    private var source: PlaybackSource = initialSource
    private var loadJob: Job? = null

    init {
        player.exoPlayer.addListener(listener)
        open(initialSource)
    }

    /** Starts playing [newSource], replacing whatever is playing (e.g. a new intent). */
    fun open(newSource: PlaybackSource) {
        if (item != null) report(PlexServerClient.PlaybackState.STOPPED)
        reporterJob?.cancel()
        loadJob?.cancel()
        source = newSource
        item = null
        part = null
        appliedPlexSelection = false
        scrobbled = false
        mutableTracks.value = TrackMenu()
        player.exoPlayer.trackSelectionParameters = player.exoPlayer.trackSelectionParameters.buildUpon()
            .clearOverrides()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            .build()
        when (newSource) {
            is PlaybackSource.Local -> {
                mutableUi.value = PlayerUi(title = newSource.uri.lastPathSegment ?: "Video")
                player.play(MediaRequest(uri = newSource.uri.toString()))
            }
            is PlaybackSource.Plex -> loadJob = loadPlex(newSource)
        }
    }

    private fun loadPlex(source: PlaybackSource.Plex) = viewModelScope.launch {
        val server = server ?: withTimeoutOrNull(15_000) {
            container.session.state.first { it !is SessionState.Loading } as? SessionState.Ready
        }?.server?.also { server = it } ?: run {
            mutableUi.value = PlayerUi(loading = false, error = "Not connected to a Plex server")
            return@launch
        }
        runCatching { server.metadata(source.ratingKey) ?: error("Item not found") }
            .onSuccess { meta ->
                val media = meta.media.getOrNull(source.mediaIndex) ?: meta.media.firstOrNull()
                val selectedPart = media?.parts?.firstOrNull()
                if (selectedPart == null) {
                    mutableUi.value = PlayerUi(loading = false, error = "No playable file")
                    return@onSuccess
                }
                item = meta
                part = selectedPart
                val isEpisode = meta.type == "episode"
                mutableUi.value = PlayerUi(
                    title = if (isEpisode) meta.grandparentTitle ?: meta.title else meta.title,
                    subtitle = if (isEpisode) listOfNotNull(meta.subtitle, meta.title).joinToString(" · ") else meta.year?.toString(),
                )
                player.play(
                    MediaRequest(
                        uri = server.partUrl(selectedPart),
                        title = meta.title,
                        startPositionMs = source.startMs,
                        externalSubtitles = selectedPart.streams.filter { it.isSubtitle && it.isExternal }.mapNotNull { stream ->
                            ExternalSubtitle(
                                id = sidecarId(stream),
                                uri = server.streamUrl(stream) ?: return@mapNotNull null,
                                codec = stream.codec ?: stream.format ?: return@mapNotNull null,
                                language = stream.languageCode,
                                label = stream.displayTitle,
                                forced = stream.forced,
                            )
                        },
                    ),
                )
                startReporter()
            }
            .onFailure { mutableUi.value = PlayerUi(loading = false, error = it.userMessage()) }
    }

    fun select(option: TrackOption, type: Int) {
        val exo = player.exoPlayer
        exo.trackSelectionParameters = if (option.group == null) {
            exo.trackSelectionParameters.buildUpon().setTrackTypeDisabled(type, true).build()
        } else {
            exo.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(type, false)
                .setOverrideForType(TrackSelectionOverride(option.group.mediaTrackGroup, option.trackIndex))
                .build()
        }
    }

    /** Applies the audio / subtitle selection saved on the Plex server for this item. */
    private fun applyPlexSelectionOnce(tracks: Tracks) {
        if (appliedPlexSelection || tracks.groups.isEmpty()) return
        val streams = part?.streams ?: return
        appliedPlexSelection = true
        val params = player.exoPlayer.trackSelectionParameters.buildUpon()
        val audioGroups = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
        val audioStreams = streams.filter { it.isAudio }.sortedBy { it.index ?: Int.MAX_VALUE }
        val selectedAudio = audioStreams.indexOfFirst { it.selected }
        if (selectedAudio >= 0 && audioGroups.size == audioStreams.size) {
            params.setOverrideForType(TrackSelectionOverride(audioGroups[selectedAudio].mediaTrackGroup, 0))
        }
        val selectedSubtitle = streams.firstOrNull { it.isSubtitle && it.selected }
        if (selectedSubtitle != null) {
            textGroupFor(tracks, selectedSubtitle)?.let {
                params.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                params.setOverrideForType(TrackSelectionOverride(it.mediaTrackGroup, 0))
            }
        }
        player.exoPlayer.trackSelectionParameters = params.build()
    }

    private fun textGroupFor(tracks: Tracks, stream: PlexStream): Tracks.Group? {
        val textGroups = tracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }
        if (stream.isExternal) return textGroups.firstOrNull { it.getTrackFormat(0).id?.contains(sidecarId(stream)) == true }
        val embedded = textGroups.filterNot { g -> g.getTrackFormat(0).id?.contains(SIDECAR_PREFIX) == true }
        val embeddedStreams = part?.streams.orEmpty().filter { it.isSubtitle && !it.isExternal }.sortedBy { it.index ?: Int.MAX_VALUE }
        val position = embeddedStreams.indexOfFirst { it.id == stream.id }
        return if (position >= 0 && embedded.size == embeddedStreams.size) embedded[position] else null
    }

    private fun buildMenu(tracks: Tracks): TrackMenu {
        val streams = part?.streams.orEmpty()
        val audioStreams = streams.filter { it.isAudio }.sortedBy { it.index ?: Int.MAX_VALUE }
        val audioGroups = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
        val audio = audioGroups.mapIndexed { i, group ->
            val plex = audioStreams.getOrNull(i).takeIf { audioGroups.size == audioStreams.size }
            val format = group.getTrackFormat(0)
            TrackOption(
                group = group,
                trackIndex = 0,
                label = plex?.let { listOfNotNull(it.language, it.title).joinToString(" · ").ifEmpty { null } } ?: languageLabel(format),
                detail = plex?.let { MediaInfo.audioLabel(it) } ?: formatAudioDetail(format),
                selected = group.isSelected,
            )
        }
        val textGroups = tracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }
        val anySubtitleSelected = textGroups.any { it.isSelected }
        val subtitles = listOf(TrackOption(null, 0, "Off", null, !anySubtitleSelected)) + textGroups.map { group ->
            val format = group.getTrackFormat(0)
            val plex = streams.firstOrNull { it.isSubtitle && textGroupFor(tracks, it) == group }
            TrackOption(
                group = group,
                trackIndex = 0,
                label = plex?.displayTitle ?: languageLabel(format),
                detail = listOfNotNull(
                    plex?.codec?.uppercase() ?: format.sampleMimeType?.substringAfter('/')?.uppercase(),
                    if ((format.selectionFlags and C.SELECTION_FLAG_FORCED) != 0 || plex?.forced == true) "Forced" else null,
                ).joinToString(" · "),
                selected = group.isSelected,
            )
        }
        return TrackMenu(audio, subtitles)
    }

    private fun startReporter() {
        reporterJob?.cancel()
        reporterJob = viewModelScope.launch {
            while (isActive) {
                delay(10_000)
                if (player.exoPlayer.isPlaying) report(PlexServerClient.PlaybackState.PLAYING)
                val duration = player.exoPlayer.duration
                if (duration > 0 && player.exoPlayer.currentPosition >= duration * 0.9) markWatched()
            }
        }
    }

    private fun report(state: PlexServerClient.PlaybackState) {
        val server = server ?: return
        val item = item ?: return
        val exo = player.exoPlayer
        val position = exo.currentPosition
        val duration = exo.duration.takeIf { it > 0 } ?: item.duration ?: return
        container.appScope.launch { runCatching { server.reportTimeline(item, state, position, duration) } }
    }

    private fun markWatched() {
        if (scrobbled) return
        val server = server ?: return
        val item = item ?: return
        scrobbled = true
        container.appScope.launch { runCatching { server.markWatched(item.ratingKey) } }
    }

    private fun describeError(error: androidx.media3.common.PlaybackException): String {
        val dv = player.diagnostics.snapshot.value.dolbyVision
        if (dv.state == dev.forcetower.candela.player.dovi.DolbyVisionSession.State.UNSUPPORTED) {
            return "Dolby Vision profile ${dv.profile} needs a Dolby Vision decoder, which this device doesn't have."
        }
        return error.cause?.message?.let { "${error.errorCodeName}: $it" } ?: error.errorCodeName
    }

    override fun onCleared() {
        report(PlexServerClient.PlaybackState.STOPPED)
        reporterJob?.cancel()
        player.exoPlayer.removeListener(listener)
        player.release()
    }

    companion object {
        private const val SIDECAR_PREFIX = "plex-sidecar-"

        fun sidecarId(stream: PlexStream) = "$SIDECAR_PREFIX${stream.id}"

        fun languageLabel(format: Format): String {
            format.label?.let { return it }
            val language = format.language ?: return "Unknown"
            return Locale.forLanguageTag(language).displayLanguage.replaceFirstChar { it.titlecase() }.ifEmpty { language }
        }

        fun formatAudioDetail(format: Format): String {
            val codec = when (format.sampleMimeType) {
                MimeTypes.AUDIO_TRUEHD -> "TrueHD"
                MimeTypes.AUDIO_E_AC3, MimeTypes.AUDIO_E_AC3_JOC -> "Dolby Digital+"
                MimeTypes.AUDIO_AC3 -> "Dolby Digital"
                MimeTypes.AUDIO_DTS -> "DTS"
                MimeTypes.AUDIO_DTS_HD -> "DTS-HD"
                MimeTypes.AUDIO_AAC -> "AAC"
                MimeTypes.AUDIO_FLAC -> "FLAC"
                MimeTypes.AUDIO_OPUS -> "Opus"
                else -> format.sampleMimeType?.substringAfter('/')?.uppercase()
            }
            return listOfNotNull(codec, MediaInfo.channelLayout(format.channelCount.takeIf { it > 0 }).ifEmpty { null }).joinToString(" ")
        }
    }
}
