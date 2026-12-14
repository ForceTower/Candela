package dev.forcetower.candela.player

import dev.forcetower.candela.data.SubtitleMode
import dev.forcetower.candela.plex.PlexStream
import dev.forcetower.candela.ui.MediaInfo
import kotlinx.serialization.Serializable
import java.util.Locale

/** Language codes from files and Plex ("pt", "pt-BR", "por", "fre") reduced to one comparable key. */
object Languages {
    /** ISO 639-2/B codes some files and servers use, to their 639-2/T form (what Locale reports). */
    private val bibliographic = mapOf(
        "alb" to "sqi", "arm" to "hye", "baq" to "eus", "bur" to "mya", "chi" to "zho", "cze" to "ces",
        "dut" to "nld", "fre" to "fra", "geo" to "kat", "ger" to "deu", "gre" to "ell", "ice" to "isl",
        "mac" to "mkd", "mao" to "mri", "may" to "msa", "per" to "fas", "rum" to "ron", "slo" to "slk",
        "tib" to "bod", "wel" to "cym",
    )
    private val undetermined = setOf("und", "zxx", "mul", "mis", "qaa")

    /** "por" for "pt", "pt-BR" and "por"; null for missing or undetermined languages. */
    fun key(code: String?): String? {
        if (code.isNullOrBlank()) return null
        val language = Locale.forLanguageTag(code.trim().replace('_', '-')).language.ifEmpty { code.trim().lowercase() }
        if (language in undetermined) return null
        bibliographic[language]?.let { return it }
        if (language.length == 3) return language
        return runCatching { Locale.forLanguageTag(language).isO3Language }.getOrNull()?.ifEmpty { null } ?: language
    }

    fun of(stream: PlexStream): String? = key(stream.languageTag ?: stream.languageCode)

    fun displayName(code: String): String {
        val locale = Locale.forLanguageTag(code)
        return locale.getDisplayLanguage(Locale.getDefault()).replaceFirstChar { it.titlecase() }.ifEmpty { code }
    }

    /** Languages offered in settings: the device's first, then common ones. */
    fun choices(): List<String> {
        val device = Locale.getDefault().language
        val common = listOf(
            "en", "pt", "es", "fr", "de", "it", "ja", "ko", "zh", "ru", "nl", "sv", "da", "no", "fi", "pl",
            "tr", "ar", "he", "hi", "th", "id", "cs", "el", "hu", "ro", "uk",
        )
        return (listOf(device) + common).distinct()
    }
}

/**
 * What a picked track is, so the same kind of track can be found in another file (episodes don't
 * always order their tracks the same way). From Marquee.
 */
@Serializable
data class TrackChoice(
    val language: String?,
    val tag: String?,
    val title: String?,
    val codec: String?,
    val channels: Int?,
    val forced: Boolean,
    val external: Boolean,
) {
    fun sameLanguage(stream: PlexStream) = Languages.of(stream) == language

    /** A track with the same name is most likely the same track of the same release. */
    fun sameTitle(stream: PlexStream) = title != null && stream.title.equals(title, ignoreCase = true)

    /** How like the picked track [stream] is: name over forced flag over regional variant, then codec / channels / sidecar. */
    fun likeness(stream: PlexStream): Int =
        (if (sameTitle(stream)) 16 else 0) +
            (if (stream.forced == forced) 8 else 0) +
            (if ((stream.languageTag ?: stream.languageCode).equals(tag, ignoreCase = true)) 4 else 0) +
            (if (stream.codec.equals(codec, ignoreCase = true)) 1 else 0) +
            (if (stream.channels == channels) 1 else 0) +
            (if (stream.isExternal == external) 1 else 0)

    companion object {
        fun of(stream: PlexStream) = TrackChoice(
            language = Languages.of(stream),
            tag = stream.languageTag ?: stream.languageCode,
            title = stream.title,
            codec = stream.codec,
            channels = stream.channels,
            forced = stream.forced,
            external = stream.isExternal,
        )
    }
}

/** The audio, subtitles and zoom last picked for a show (all its episodes) or a movie. */
@Serializable
data class TrackMemory(
    val audio: TrackChoice? = null,
    val subtitle: TrackChoice? = null,
    val subtitlesOff: Boolean = false,
    val zoom: dev.forcetower.candela.data.VideoZoom? = null,
)

/** Chooses the audio and subtitle tracks a Plex item starts with. */
object TrackPlanner {
    /**
     * The track most like the one remembered for the show, when the file has its language.
     * Otherwise the preferred language (else Plex's pick, which follows the account's language
     * settings, else the file's default), and within it: Atmos / DTS:X, lossless, most channels.
     * Commentary and described-video tracks only win when nothing else is in that language.
     */
    fun pickAudio(streams: List<PlexStream>, preferredLanguage: String?, memory: TrackMemory?): PlexStream? {
        val audio = streams.filter { it.isAudio }
        if (audio.isEmpty()) return null
        memory?.audio?.let { choice ->
            val same = audio.filter { choice.sameLanguage(it) }
            if (same.isNotEmpty()) return best(same) { choice.likeness(it) }
        }
        val language = Languages.key(preferredLanguage)
            ?: Languages.of(audio.firstOrNull { it.selected } ?: audio.firstOrNull { it.default } ?: audio.first())
        val candidates = audio.filter { Languages.of(it) == language }.ifEmpty { audio }
        return best(candidates)
    }

    /**
     * The subtitles remembered for the show (or none if they were turned off there); otherwise by
     * [mode]. [subtitleLanguage] is the language the viewer reads (preferred, else the device's).
     */
    fun pickSubtitle(
        streams: List<PlexStream>,
        mode: SubtitleMode,
        subtitleLanguage: String?,
        memory: TrackMemory?,
        audio: PlexStream?,
    ): PlexStream? {
        if (memory?.subtitlesOff == true) return null
        val subtitles = streams.filter { it.isSubtitle }
        memory?.subtitle?.let { choice ->
            subtitles
                .filter { choice.sameLanguage(it) && (it.forced == choice.forced || choice.sameTitle(it)) }
                .maxWithOrNull(compareBy<PlexStream> { choice.likeness(it) }.thenBy { it.default })
                ?.let { return it }
        }
        val audioLanguage = audio?.let(Languages::of)
        val reader = Languages.key(subtitleLanguage)
        fun forced() = subtitles.firstOrNull { it.forced && (audioLanguage == null || Languages.of(it) == audioLanguage) }
        fun full(language: String?) = language?.let { l -> subtitles.firstOrNull { !it.forced && Languages.of(it) == l } }
        return when (mode) {
            SubtitleMode.OFF -> null
            SubtitleMode.FORCED_ONLY -> forced()
            SubtitleMode.FOREIGN_AUDIO ->
                if (reader != null && audioLanguage != null && audioLanguage != reader) full(reader) ?: forced() else forced()
            SubtitleMode.ALWAYS -> full(reader ?: audioLanguage) ?: forced()
        }
    }

    private fun isSecondary(stream: PlexStream): Boolean {
        val name = listOfNotNull(stream.title, stream.displayTitle).joinToString(" ").lowercase()
        return "commentary" in name || "descri" in name || "narrat" in name
    }

    private fun best(candidates: List<PlexStream>, first: (PlexStream) -> Int = { 0 }): PlexStream = candidates
        .sortedWith(
            compareByDescending<PlexStream> { first(it) }
                .thenBy { isSecondary(it) }
                .thenByDescending { MediaInfo.audioRank(it) }
                .thenByDescending { it.default },
        )
        .first()
}
