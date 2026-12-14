package dev.forcetower.candela.player

import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.session.MediaSession
import dev.forcetower.candela.AppContainer
import dev.forcetower.candela.PendingOpen
import dev.forcetower.candela.data.EpisodeEndAction
import dev.forcetower.candela.data.PlayerPreferences
import dev.forcetower.candela.data.SessionState
import dev.forcetower.candela.data.VideoZoom
import dev.forcetower.candela.player.dovi.DolbyVisionSession
import dev.forcetower.candela.plex.PlexMarker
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
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import kotlin.math.abs
import kotlin.math.min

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
    /** The Plex stream behind the track, when it could be matched. */
    val stream: PlexStream? = null,
)

data class TrackMenu(val audio: List<TrackOption> = emptyList(), val subtitles: List<TrackOption> = emptyList())

data class SkipPrompt(val label: String)

data class UpNextPrompt(val title: String, val detail: String?, val imageUrl: String?, val secondsLeft: Int)

/** Skip and up next buttons, and short notices ("Skipped the intro"). */
data class PlayerPrompts(val skip: SkipPrompt? = null, val upNext: UpNextPrompt? = null, val message: String? = null)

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

    /**
     * Lets the system see and control playback: picture-in-picture shows its play / pause
     * buttons from it, and headset / Bluetooth buttons reach the player.
     */
    private val sessionPlayer = SessionPlayer(player.exoPlayer).apply { onNext = { playNext() } }

    private val mediaSession = MediaSession.Builder(container.context, sessionPlayer)
        .setId("candela-player")
        .setSessionActivity(
            PendingIntent.getActivity(
                container.context,
                0,
                Intent(container.context, PlayerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            ),
        )
        .build()

    val preferences = container.playerPreferences

    /** How the server is reached (info overlay): over the internet, a high-bitrate file can outrun the connection. */
    val connectionLabel: String?
        get() = server?.connection?.let {
            when {
                it.isRelay -> "Plex relay (limited speed)"
                it.isLocal -> "Local network"
                else -> "Internet (remote access)"
            }
        }

    private val mutableUi = MutableStateFlow(PlayerUi())
    val ui = mutableUi.asStateFlow()
    private val mutableTracks = MutableStateFlow(TrackMenu())
    val tracks = mutableTracks.asStateFlow()
    private val mutablePrompts = MutableStateFlow(PlayerPrompts())
    val prompts = mutablePrompts.asStateFlow()
    private val mutableCloseRequested = MutableStateFlow(false)

    /** Set when playback is over and the player should close. */
    val closeRequested = mutableCloseRequested.asStateFlow()

    private val mutableZoom = MutableStateFlow(preferences.value.defaultZoom)

    /** How the picture is sized: the show's / movie's pick, else the default from settings. */
    val zoom = mutableZoom.asStateFlow()
    private var messageJob: Job? = null

    private var source: PlaybackSource = initialSource
    private var loadJob: Job? = null
    private var tickerJob: Job? = null
    private var nextJob: Job? = null

    private var item: PlexMetadata? = null
    private var part: PlexPart? = null
    private var scrobbled = false

    // Track selection: what the item starts with, and what was picked for the show / movie before.
    private var plan: Pair<PlexStream?, PlexStream?>? = null
    private var appliedPlan = false
    private var memoryKey: String? = null
    private var memory: TrackMemory? = null

    // Markers and up next (after Marquee's player).
    private var markers: List<PlexMarker> = emptyList()
    private var next: PlexMetadata? = null
    private var startPositionMs: Long? = null
    private var previousMs: Long? = null
    private var lastSeekAt = 0L
    private var lastTickAt = 0L
    private var currentMarker: PlexMarker? = null
    private var upNextCancelled = false
    private var upNextShown = false
    private var upNextPlayedMs = 0L
    private var startingNext = false

    private val listener = object : Player.Listener {
        override fun onTracksChanged(tracks: Tracks) {
            applyPlanOnce(tracks)
            mutableTracks.value = buildMenu(tracks)
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_READY) mutableUi.update { it.copy(loading = false) }
            if (playbackState == Player.STATE_ENDED) onEnded()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            report(if (isPlaying) PlexServerClient.PlaybackState.PLAYING else PlexServerClient.PlaybackState.PAUSED)
        }

        override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
            if (reason == Player.DISCONTINUITY_REASON_SEEK) {
                // Seeking into a marker never skips it automatically.
                lastSeekAt = SystemClock.elapsedRealtime()
                previousMs = null
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            mutableUi.update { it.copy(loading = false, error = describeError(error)) }
        }
    }

    init {
        player.exoPlayer.addListener(listener)
        open(initialSource)
    }

    /** Starts playing [newSource], replacing whatever is playing (a new intent, the next episode). */
    fun open(newSource: PlaybackSource) {
        if (item != null) report(PlexServerClient.PlaybackState.STOPPED)
        tickerJob?.cancel()
        loadJob?.cancel()
        nextJob?.cancel()
        source = newSource
        item = null
        part = null
        scrobbled = false
        plan = null
        appliedPlan = false
        memoryKey = null
        memory = null
        markers = emptyList()
        next = null
        startPositionMs = null
        previousMs = null
        currentMarker = null
        upNextCancelled = false
        upNextShown = false
        upNextPlayedMs = 0L
        startingNext = false
        sessionPlayer.hasNext = false
        mutableZoom.value = preferences.value.defaultZoom
        mutablePrompts.value = PlayerPrompts()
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
        mutableUi.value = PlayerUi()
        val server = server ?: withTimeoutOrNull(15_000) {
            container.session.state.first { it !is SessionState.Loading } as? SessionState.Ready
        }?.server?.also { server = it } ?: run {
            mutableUi.value = PlayerUi(loading = false, error = "Not connected to a Plex server")
            return@launch
        }
        val meta = runCatching { server.metadata(source.ratingKey, includeMarkers = true) ?: error("Item not found") }
            .getOrElse {
                mutableUi.value = PlayerUi(loading = false, error = it.userMessage())
                return@launch
            }
        val media = meta.media.getOrNull(source.mediaIndex) ?: meta.media.firstOrNull()
        val selectedPart = media?.parts?.firstOrNull() ?: run {
            mutableUi.value = PlayerUi(loading = false, error = "No playable file")
            return@launch
        }
        val isEpisode = meta.type == "episode"
        val key = "${server.connection.machineIdentifier}:" +
            if (isEpisode && meta.grandparentRatingKey != null) "show:${meta.grandparentRatingKey}" else "item:${meta.ratingKey}"
        memoryKey = key
        memory = runCatching { container.settings.trackMemory(key) }.getOrNull()
        memory?.zoom?.let { mutableZoom.value = it }
        val settings = container.playbackSettings.value
        val audio = TrackPlanner.pickAudio(selectedPart.streams, settings.preferredAudioLanguage, memory)
        val subtitle = TrackPlanner.pickSubtitle(
            selectedPart.streams,
            preferences.value.subtitleMode,
            settings.preferredSubtitleLanguage ?: Locale.getDefault().language,
            memory,
            audio,
        )
        plan = audio to subtitle
        item = meta
        part = selectedPart
        markers = meta.markers.sortedBy { it.startTimeOffset }
        startPositionMs = source.startMs
        mutableUi.value = PlayerUi(
            title = if (isEpisode) meta.grandparentTitle ?: meta.title else meta.title,
            subtitle = if (isEpisode) listOfNotNull(meta.subtitle, meta.title).joinToString(" · ") else meta.year?.toString(),
        )
        player.play(
            MediaRequest(
                uri = server.partUrl(selectedPart),
                title = mutableUi.value.title,
                subtitle = mutableUi.value.subtitle,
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
        if (isEpisode) {
            nextJob = launch {
                next = runCatching { server.nextEpisode(meta) }.getOrNull()
                sessionPlayer.hasNext = next != null
            }
        }
        startTicker()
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
        remember(option, type)
    }

    /** Keeps a pick for the show's other episodes (or the movie's next play). */
    private fun remember(option: TrackOption, type: Int) {
        when (type) {
            C.TRACK_TYPE_AUDIO -> {
                val stream = option.stream ?: return
                updateMemory { it.copy(audio = TrackChoice.of(stream)) }
            }
            C.TRACK_TYPE_TEXT ->
                if (option.group == null) {
                    updateMemory { it.copy(subtitle = null, subtitlesOff = true) }
                } else {
                    val stream = option.stream ?: return
                    updateMemory { it.copy(subtitle = TrackChoice.of(stream), subtitlesOff = false) }
                }
        }
    }

    private fun updateMemory(transform: (TrackMemory) -> TrackMemory) {
        val key = memoryKey ?: return
        val updated = transform(memory ?: TrackMemory())
        memory = updated
        container.appScope.launch { runCatching { container.settings.saveTrackMemory(key, updated) } }
    }

    /** Changes the zoom (kept for the show or movie) and says which one it is. */
    fun setZoom(zoom: VideoZoom) {
        mutableZoom.value = zoom
        updateMemory { it.copy(zoom = zoom) }
        showMessage(zoom.label)
    }

    /** Starts the item with the planned audio and subtitles once the player knows its tracks. */
    private fun applyPlanOnce(tracks: Tracks) {
        if (appliedPlan || tracks.groups.isEmpty()) return
        val (audio, subtitle) = plan ?: return
        appliedPlan = true
        val params = player.exoPlayer.trackSelectionParameters.buildUpon()
        audio?.let { audioGroupFor(tracks, it) }?.let { params.setOverrideForType(TrackSelectionOverride(it.mediaTrackGroup, 0)) }
        val textGroup = subtitle?.let { textGroupFor(tracks, it) }
        when {
            textGroup != null -> {
                params.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                params.setOverrideForType(TrackSelectionOverride(textGroup.mediaTrackGroup, 0))
            }
            subtitle == null -> params.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            // A planned track that couldn't be matched: leave Media3's own choice.
        }
        player.exoPlayer.trackSelectionParameters = params.build()
    }

    private fun audioStreams() = part?.streams.orEmpty().filter { it.isAudio }.sortedBy { it.index ?: Int.MAX_VALUE }

    private fun audioGroupFor(tracks: Tracks, stream: PlexStream): Tracks.Group? {
        val groups = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
        val streams = audioStreams()
        val position = streams.indexOfFirst { it.id == stream.id }
        return if (position >= 0 && groups.size == streams.size) groups[position] else null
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
        val audioStreams = audioStreams()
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
                stream = plex,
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
                stream = plex,
            )
        }
        return TrackMenu(audio, subtitles)
    }

    // ---- markers, up next, progress ----

    private fun startTicker() {
        tickerJob?.cancel()
        tickerJob = viewModelScope.launch {
            var lastReport = SystemClock.elapsedRealtime()
            lastTickAt = lastReport
            while (isActive) {
                delay(TICK_MS)
                tick()
                val now = SystemClock.elapsedRealtime()
                if (now - lastReport >= 10_000) {
                    lastReport = now
                    if (player.exoPlayer.isPlaying) report(PlexServerClient.PlaybackState.PLAYING)
                }
            }
        }
    }

    private fun tick() {
        val now = SystemClock.elapsedRealtime()
        val sinceLastTick = now - lastTickAt
        lastTickAt = now
        val exo = player.exoPlayer
        val item = item ?: return
        val state = exo.playbackState
        if (state != Player.STATE_READY && state != Player.STATE_BUFFERING) return
        val duration = exo.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: item.duration ?: return
        val ms = exo.currentPosition
        if (!settled(ms)) return
        val prefs = preferences.value
        if (exo.isPlaying && upNextShown) upNextPlayedMs += sinceLastTick
        updateMarkers(ms, duration, prefs)
        updateUpNext(ms, duration, prefs)
        if (ms >= watchedPoint(duration)) markWatched()
        previousMs = ms
    }

    /** On the first ready tick, starting at the start position counts as running into it (an intro at 0:00). */
    private fun settled(ms: Long): Boolean {
        val start = startPositionMs ?: return true
        if (player.exoPlayer.playbackState != Player.STATE_READY) return false
        startPositionMs = null
        lastSeekAt = 0L
        previousMs = if (abs(ms - start) <= 10_000) start - 1 else null
        return true
    }

    /** Playback ran into [startMs] since the last tick; a seek or a drag into it doesn't count. */
    private fun playedInto(startMs: Long, ms: Long): Boolean {
        val previous = previousMs ?: return false
        return previous < startMs && ms - previous in 0 until 2_000 && SystemClock.elapsedRealtime() - lastSeekAt > 1_500
    }

    private fun updateMarkers(ms: Long, duration: Long, prefs: PlayerPreferences) {
        // Final credits are up next's business.
        val current = markers.firstOrNull { ms >= it.startTimeOffset && ms < it.endTimeOffset - 2_000 && it.endTimeOffset < duration - 10_000 }
        if (current != currentMarker) {
            currentMarker = current
            val automatic = when {
                current == null -> false
                current.isIntro -> prefs.skipIntros
                current.isCredits -> prefs.skipCredits
                else -> false
            }
            if (current != null && automatic && playedInto(current.startTimeOffset, ms)) {
                skip(current, automatic = true)
                return
            }
        }
        val label = when {
            current == null -> null
            current.isIntro -> "Skip intro"
            current.isCredits -> "Skip credits"
            else -> "Skip"
        }
        if (mutablePrompts.value.skip?.label != label) mutablePrompts.update { it.copy(skip = label?.let(::SkipPrompt)) }
    }

    fun skipMarker() {
        currentMarker?.let { skip(it, automatic = false) }
    }

    private fun skip(marker: PlexMarker, automatic: Boolean) {
        player.exoPlayer.seekTo(marker.endTimeOffset)
        currentMarker = null
        mutablePrompts.update { it.copy(skip = null) }
        if (automatic) showMessage(if (marker.isIntro) "Skipped the intro" else "Skipped the credits")
    }

    /** Plex's last credits marker, running to the end. */
    private fun finalCredits(duration: Long): PlexMarker? =
        markers.filter { it.isCredits && (it.final || it.endTimeOffset >= duration - 10_000) }.maxByOrNull { it.startTimeOffset }

    /** Past here an item counts as watched: 90%, or the final credits if they start earlier. */
    private fun watchedPoint(duration: Long): Long = min((duration * 0.9).toLong(), creditsStart(duration))

    /** Where the final credits start: the marker, else the last 30 seconds. */
    private fun creditsStart(duration: Long): Long = finalCredits(duration)?.startTimeOffset ?: (duration - 30_000)

    private fun updateUpNext(ms: Long, duration: Long, prefs: PlayerPreferences) {
        val next = next
        val eligible = next != null && !upNextCancelled && !startingNext && prefs.upNextSeconds > 0 && duration > 60_000
        if (next == null || !eligible || ms < creditsStart(duration)) {
            if (upNextShown) {
                upNextShown = false
                upNextPlayedMs = 0L
                mutablePrompts.update { it.copy(upNext = null) }
            }
            return
        }
        if (!upNextShown) {
            val credits = finalCredits(duration)
            if (prefs.skipCredits && credits != null && playedInto(credits.startTimeOffset, ms)) {
                playNext()
                return
            }
            upNextShown = true
            upNextPlayedMs = 0L
        }
        val left = (prefs.upNextSeconds - (upNextPlayedMs / 1000).toInt()).coerceAtLeast(0)
        val prompt = UpNextPrompt(
            title = next.title,
            detail = next.subtitle,
            imageUrl = server?.imageUrl(next.thumb ?: next.grandparentArt, 480, 270),
            secondsLeft = left,
        )
        if (mutablePrompts.value.upNext != prompt) mutablePrompts.update { it.copy(upNext = prompt) }
        if (left <= 0 && player.exoPlayer.isPlaying) playNext()
    }

    fun cancelUpNext() {
        upNextCancelled = true
        upNextShown = false
        mutablePrompts.update { it.copy(upNext = null) }
    }

    fun playNext() {
        val next = next ?: return
        if (startingNext) return
        startingNext = true
        // Skipping ahead (picture-in-picture, a headset) mid-episode doesn't make it watched.
        val duration = player.exoPlayer.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: item?.duration
        if (duration != null && player.exoPlayer.currentPosition >= watchedPoint(duration)) markWatched()
        val offset = next.viewOffset?.takeIf { offset -> !next.isWatched && next.duration?.let { offset < it * 0.95 } != false } ?: 0L
        open(PlaybackSource.Plex(next.ratingKey, 0, offset))
    }

    private fun onEnded() {
        val item = item
        if (item != null) {
            markWatched()
            report(PlexServerClient.PlaybackState.STOPPED)
        }
        if (next != null && preferences.value.episodeEnd == EpisodeEndAction.PLAY_NEXT) {
            playNext()
            return
        }
        if (item?.type == "episode" && preferences.value.episodeEnd == EpisodeEndAction.RETURN_TO_SHOW) {
            item.grandparentRatingKey?.let { container.pendingOpen.value = PendingOpen.Show(it) }
        }
        mutableCloseRequested.value = true
    }

    private fun showMessage(text: String) {
        messageJob?.cancel()
        mutablePrompts.update { it.copy(message = text) }
        messageJob = viewModelScope.launch {
            delay(2_500)
            mutablePrompts.update { it.copy(message = null) }
        }
    }

    private fun report(state: PlexServerClient.PlaybackState) {
        if (!container.reportPlayback) return
        val server = server ?: return
        val item = item ?: return
        val exo = player.exoPlayer
        val position = exo.currentPosition
        val duration = exo.duration.takeIf { it > 0 } ?: item.duration ?: return
        container.appScope.launch { runCatching { server.reportTimeline(item, state, position, duration) } }
    }

    private fun markWatched() {
        if (scrobbled || !container.reportPlayback) return
        val server = server ?: return
        val item = item ?: return
        scrobbled = true
        container.appScope.launch { runCatching { server.markWatched(item.ratingKey) } }
    }

    private fun describeError(error: PlaybackException): String {
        val dv = player.diagnostics.snapshot.value.dolbyVision
        if (dv.state == DolbyVisionSession.State.UNSUPPORTED) {
            return "Dolby Vision profile ${dv.profile} needs a Dolby Vision decoder, which this device doesn't have."
        }
        return error.cause?.message?.let { "${error.errorCodeName}: $it" } ?: error.errorCodeName
    }

    override fun onCleared() {
        report(PlexServerClient.PlaybackState.STOPPED)
        tickerJob?.cancel()
        player.exoPlayer.removeListener(listener)
        mediaSession.release()
        player.release()
    }

    companion object {
        private const val SIDECAR_PREFIX = "plex-sidecar-"
        private const val TICK_MS = 250L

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
