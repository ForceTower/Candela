package dev.forcetower.candela.plex

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
internal data class PlexResponse(@SerialName("MediaContainer") val container: MediaContainer)

@Serializable
data class MediaContainer(
    val size: Int = 0,
    val totalSize: Int? = null,
    val offset: Int? = null,
    val title1: String? = null,
    val title2: String? = null,
    val machineIdentifier: String? = null,
    val friendlyName: String? = null,
    val librarySectionID: Int? = null,
    @SerialName("Metadata") val metadata: List<PlexMetadata> = emptyList(),
    @SerialName("Directory") val directories: List<PlexDirectory> = emptyList(),
    @SerialName("Hub") val hubs: List<PlexHub> = emptyList(),
)

@Serializable
data class PlexDirectory(
    val key: String,
    val title: String,
    val type: String? = null,
    val agent: String? = null,
    val thumb: String? = null,
    val art: String? = null,
    val uuid: String? = null,
)

@Serializable
data class PlexHub(
    val hubIdentifier: String? = null,
    val title: String? = null,
    val type: String? = null,
    val key: String? = null,
    val size: Int = 0,
    val more: Boolean = false,
    @SerialName("Metadata") val metadata: List<PlexMetadata> = emptyList(),
)

@Serializable
data class PlexMetadata(
    val ratingKey: String,
    val key: String? = null,
    val type: String = "",
    val title: String = "",
    val titleSort: String? = null,
    val originalTitle: String? = null,
    val summary: String? = null,
    val tagline: String? = null,
    val year: Int? = null,
    val index: Int? = null,
    val parentIndex: Int? = null,
    val parentRatingKey: String? = null,
    val parentTitle: String? = null,
    val parentThumb: String? = null,
    val grandparentRatingKey: String? = null,
    val grandparentTitle: String? = null,
    val grandparentThumb: String? = null,
    val grandparentArt: String? = null,
    val thumb: String? = null,
    val art: String? = null,
    val contentRating: String? = null,
    val studio: String? = null,
    val duration: Long? = null,
    val viewOffset: Long? = null,
    val viewCount: Int? = null,
    val leafCount: Int? = null,
    val viewedLeafCount: Int? = null,
    val childCount: Int? = null,
    val addedAt: Long? = null,
    val lastViewedAt: Long? = null,
    val originallyAvailableAt: String? = null,
    val librarySectionID: Int? = null,
    val audienceRating: Double? = null,
    @SerialName("Media") val media: List<PlexMedia> = emptyList(),
    @SerialName("Genre") val genres: List<PlexTag> = emptyList(),
    @SerialName("Marker") val markers: List<PlexMarker> = emptyList(),
) {
    val isWatched: Boolean get() = (viewCount ?: 0) > 0 && (viewOffset ?: 0L) == 0L

    /** Display title for episodes ("S1 · E3 · Title") and everything else. */
    val subtitle: String?
        get() = when (type) {
            "episode" -> listOfNotNull(
                parentIndex?.let { "S$it" },
                index?.let { "E$it" },
            ).joinToString(" · ").ifEmpty { null }
            "season" -> parentTitle
            else -> year?.toString()
        }
}

@Serializable
data class PlexTag(val tag: String)

/** Intro / credits span detected by Plex (requested with includeMarkers=1). */
@Serializable
data class PlexMarker(
    val type: String,
    val startTimeOffset: Long,
    val endTimeOffset: Long,
    /** The last credits of the episode (as opposed to mid-episode credits). */
    val final: Boolean = false,
) {
    val isIntro: Boolean get() = type == "intro"
    val isCredits: Boolean get() = type == "credits"
}

@Serializable
data class PlexMedia(
    val id: Long,
    val duration: Long? = null,
    val bitrate: Int? = null,
    val width: Int? = null,
    val height: Int? = null,
    val aspectRatio: Double? = null,
    val audioChannels: Int? = null,
    val audioCodec: String? = null,
    val videoCodec: String? = null,
    val videoResolution: String? = null,
    val videoProfile: String? = null,
    val videoFrameRate: String? = null,
    val container: String? = null,
    val audioProfile: String? = null,
    @SerialName("Part") val parts: List<PlexPart> = emptyList(),
)

@Serializable
data class PlexPart(
    val id: Long,
    val key: String,
    val duration: Long? = null,
    val file: String? = null,
    val size: Long? = null,
    val container: String? = null,
    @SerialName("Stream") val streams: List<PlexStream> = emptyList(),
)

@Serializable
data class PlexStream(
    val id: Long,
    val streamType: Int,
    val codec: String? = null,
    val index: Int? = null,
    val key: String? = null,
    val format: String? = null,
    val displayTitle: String? = null,
    val extendedDisplayTitle: String? = null,
    val title: String? = null,
    val language: String? = null,
    val languageCode: String? = null,
    val languageTag: String? = null,
    val selected: Boolean = false,
    val default: Boolean = false,
    val forced: Boolean = false,
    val hearingImpaired: Boolean = false,
    val channels: Int? = null,
    val audioChannelLayout: String? = null,
    val samplingRate: Int? = null,
    val bitrate: Int? = null,
    val profile: String? = null,
    val bitDepth: Int? = null,
    val width: Int? = null,
    val height: Int? = null,
    val frameRate: Double? = null,
    val colorTrc: String? = null,
    val colorPrimaries: String? = null,
    @SerialName("DOVIPresent") val doviPresent: Boolean = false,
    @SerialName("DOVIProfile") val doviProfile: Int? = null,
    @SerialName("DOVIBLCompatID") val doviBlCompatId: Int? = null,
    @SerialName("DOVIELPresent") val doviElPresent: Boolean = false,
) {
    val isVideo: Boolean get() = streamType == TYPE_VIDEO
    val isAudio: Boolean get() = streamType == TYPE_AUDIO
    val isSubtitle: Boolean get() = streamType == TYPE_SUBTITLE

    /** True for subtitles stored as separate files on the server (sidecar .srt/.ass). */
    val isExternal: Boolean get() = key != null

    companion object {
        const val TYPE_VIDEO = 1
        const val TYPE_AUDIO = 2
        const val TYPE_SUBTITLE = 3
    }
}

/** A Plex Media Server as listed by plex.tv. */
@Serializable
data class PlexResource(
    val name: String,
    val product: String? = null,
    val productVersion: String? = null,
    val platform: String? = null,
    val clientIdentifier: String,
    val provides: String = "",
    val owned: Boolean = false,
    val accessToken: String? = null,
    val publicAddress: String? = null,
    val httpsRequired: Boolean = false,
    val presence: Boolean = false,
    val connections: List<PlexConnection> = emptyList(),
) {
    /** plex.tv sometimes reports a server's `provides` as just "player", so also trust the product. */
    val isServer: Boolean
        get() = provides.split(',').any { it.trim() == "server" } || product == "Plex Media Server"
}

@Serializable
data class PlexConnection(
    val protocol: String = "http",
    val address: String = "",
    val port: Int = 32400,
    val uri: String,
    val local: Boolean = false,
    val relay: Boolean = false,
    @SerialName("IPv6") val ipv6: Boolean = false,
)

@Serializable
data class PlexPin(
    val id: Long,
    val code: String,
    val authToken: String? = null,
    val expiresIn: Int? = null,
)

@Serializable
data class PlexUser(
    val id: Long? = null,
    val uuid: String? = null,
    val username: String? = null,
    val title: String? = null,
    val thumb: String? = null,
)
