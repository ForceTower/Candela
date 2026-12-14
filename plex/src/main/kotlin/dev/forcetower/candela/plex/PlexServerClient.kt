package dev.forcetower.candela.plex

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Plex Media Server API for one server, through its current [ServerConnection]. The connection
 * can change (the phone moved between the server's network and the internet) without replacing
 * the client: requests made after [updateConnection] use the new address.
 */
class PlexServerClient(
    private val http: OkHttpClient,
    private val identity: PlexClientIdentity,
    connection: ServerConnection,
) {
    @Volatile var connection: ServerConnection = connection
        private set

    private val base: HttpUrl get() = connection.baseUrl.toHttpUrl()

    /** Switches to another address of the same server. */
    fun updateConnection(newConnection: ServerConnection) {
        require(newConnection.machineIdentifier == connection.machineIdentifier) { "Not the same server" }
        connection = newConnection
    }

    /** Headers needed for any request to this server (including media downloads by the player). */
    val requestHeaders: Map<String, String> get() = identity.headers(connection.token)

    suspend fun identity(): MediaContainer = get("identity")

    /** Server root: includes the server's friendly name. */
    suspend fun serverInfo(): MediaContainer = get("")

    suspend fun sections(): List<PlexDirectory> = get("library/sections").directories

    suspend fun sectionItems(
        sectionKey: String,
        start: Int = 0,
        size: Int = 100,
        sort: String = "titleSort",
    ): MediaContainer = get(
        "library/sections/$sectionKey/all",
        "sort" to sort,
        "X-Plex-Container-Start" to start.toString(),
        "X-Plex-Container-Size" to size.toString(),
    )

    suspend fun recentlyAdded(sectionKey: String, size: Int = 24): List<PlexMetadata> = get(
        "library/sections/$sectionKey/recentlyAdded",
        "X-Plex-Container-Start" to "0",
        "X-Plex-Container-Size" to size.toString(),
    ).metadata

    /** Full metadata for one item, including media parts and streams (and intro / credits markers). */
    suspend fun metadata(ratingKey: String, includeMarkers: Boolean = false): PlexMetadata? =
        if (includeMarkers) {
            get("library/metadata/$ratingKey", "includeMarkers" to "1").metadata.firstOrNull()
        } else {
            get("library/metadata/$ratingKey").metadata.firstOrNull()
        }

    /** Every episode of a show, in order. */
    suspend fun allEpisodes(showRatingKey: String): List<PlexMetadata> = get("library/metadata/$showRatingKey/allLeaves").metadata

    /** The episode after [episode] in its show, or null for the last one (or a non-episode). */
    suspend fun nextEpisode(episode: PlexMetadata): PlexMetadata? {
        if (episode.type != "episode") return null
        val show = episode.grandparentRatingKey ?: return null
        val episodes = allEpisodes(show)
        val index = episodes.indexOfFirst { it.ratingKey == episode.ratingKey }
        return if (index >= 0) episodes.getOrNull(index + 1) else null
    }

    /** Seasons of a show, or episodes of a season. */
    suspend fun children(ratingKey: String): List<PlexMetadata> = get("library/metadata/$ratingKey/children").metadata

    suspend fun continueWatching(count: Int = 20): List<PlexMetadata> =
        get("hubs/continueWatching", "count" to count.toString()).hubs.flatMap { it.metadata }

    suspend fun onDeck(): List<PlexMetadata> = get("library/onDeck").metadata

    suspend fun search(query: String, limit: Int = 30): List<PlexMetadata> =
        get("hubs/search", "query" to query, "limit" to limit.toString())
            .hubs.filter { it.type in setOf("movie", "show", "episode") }
            .flatMap { it.metadata }

    /** Reports playback progress; Plex uses it for resume points and the "now playing" dashboard. */
    suspend fun reportTimeline(item: PlexMetadata, state: PlaybackState, positionMs: Long, durationMs: Long) {
        get(
            ":/timeline",
            "ratingKey" to item.ratingKey,
            "key" to (item.key ?: "/library/metadata/${item.ratingKey}"),
            "state" to state.value,
            "time" to positionMs.toString(),
            "duration" to durationMs.toString(),
            "identifier" to "com.plexapp.plugins.library",
            raw = true,
        )
    }

    suspend fun markWatched(ratingKey: String) {
        get(":/scrobble", "identifier" to "com.plexapp.plugins.library", "key" to ratingKey, raw = true)
    }

    suspend fun markUnwatched(ratingKey: String) {
        get(":/unscrobble", "identifier" to "com.plexapp.plugins.library", "key" to ratingKey, raw = true)
    }

    /** Direct-play URL of a media part (authenticated through [requestHeaders]). */
    fun partUrl(part: PlexPart): String = base.resolve(part.key.trimStart('/'))?.toString()
        ?: (connection.baseUrl + part.key)

    /** URL of an external (sidecar) subtitle stream. */
    fun streamUrl(stream: PlexStream): String? = stream.key?.let { key ->
        base.newBuilder().encodedPath(key.substringBefore('?')).build().toString()
    }

    /** Resized artwork through the server's photo transcoder. Token is embedded (image loaders lack headers). */
    fun imageUrl(path: String?, width: Int, height: Int): String? {
        if (path.isNullOrEmpty()) return null
        return base.newBuilder().addPathSegments("photo/:/transcode")
            .addQueryParameter("width", width.toString())
            .addQueryParameter("height", height.toString())
            .addQueryParameter("minSize", "1")
            .addQueryParameter("upscale", "1")
            .addQueryParameter("url", path)
            .addQueryParameter("X-Plex-Token", connection.token)
            .build().toString()
    }

    private suspend fun get(path: String, vararg query: Pair<String, String>, raw: Boolean = false): MediaContainer {
        val url = base.newBuilder().addPathSegments(path).apply {
            query.forEach { (k, v) -> addQueryParameter(k, v) }
        }.build()
        val request = Request.Builder().url(url).plexHeaders(identity, connection.token).get().build()
        val body = http.executeForBody(request)
        if (raw || body.isBlank()) return MediaContainer()
        return PlexJson.decodeFromString(PlexResponse.serializer(), body).container
    }

    enum class PlaybackState(val value: String) { PLAYING("playing"), PAUSED("paused"), STOPPED("stopped"), BUFFERING("buffering") }
}
