package dev.forcetower.candela.data

/** Which subtitles start on by themselves. */
enum class SubtitleMode {
    OFF,

    /** Forced subtitles (signs, foreign dialogue) in the audio's language. */
    FORCED_ONLY,

    /** Full subtitles when the audio isn't in the subtitle language; otherwise forced only. */
    FOREIGN_AUDIO,

    ALWAYS,
}

/** What happens when an episode plays to its very end. */
enum class EpisodeEndAction { PLAY_NEXT, RETURN_TO_SHOW }

enum class SubtitleSize(val scale: Float, val label: String) {
    SMALL(0.8f, "Small"),
    NORMAL(1f, "Normal"),
    LARGE(1.25f, "Large"),
    LARGER(1.5f, "Larger"),
}

enum class SubtitleColor(val argb: Int, val label: String) {
    WHITE(0xFFFFFFFF.toInt(), "White"),
    YELLOW(0xFFFFE14D.toInt(), "Yellow"),
}

enum class SubtitleEdge(val label: String) {
    OUTLINE("Outline"),
    SHADOW("Drop shadow"),
    BOX("Box"),
}

/** How the picture is sized on the screen. */
enum class VideoZoom(val label: String, val description: String) {
    FIT("Fit", "The whole picture"),
    FIT_WIDTH("Fit width", "As wide as the screen; trims the top and bottom"),
    FIT_HEIGHT("Fit height", "As tall as the screen; trims the sides"),
    FILL("Fill", "No bars; trims what doesn't fit"),
    STRETCH("Stretch", "No bars; changes the picture's shape"),
}

/** Player behaviour that lives in the app (the player module only knows decoding settings). */
data class PlayerPreferences(
    /** Jump past an intro when playback runs into it (never after a seek into it). */
    val skipIntros: Boolean = false,
    /** Jump past credits when playback runs into them; an episode's final credits go to the next one. */
    val skipCredits: Boolean = false,
    /** The up next countdown over the final credits; 0 shows no countdown. */
    val upNextSeconds: Int = 10,
    val episodeEnd: EpisodeEndAction = EpisodeEndAction.PLAY_NEXT,
    val subtitleMode: SubtitleMode = SubtitleMode.FOREIGN_AUDIO,
    val subtitleSize: SubtitleSize = SubtitleSize.NORMAL,
    val subtitleColor: SubtitleColor = SubtitleColor.WHITE,
    val subtitleEdge: SubtitleEdge = SubtitleEdge.OUTLINE,
    /** Zoom for shows and movies without one picked in the player. */
    val defaultZoom: VideoZoom = VideoZoom.FIT,
) {
    companion object {
        val UP_NEXT_CHOICES = listOf(0, 5, 10, 20)
    }
}
