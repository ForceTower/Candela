package dev.forcetower.candela.player

import dev.forcetower.candela.data.SubtitleMode
import dev.forcetower.candela.plex.PlexStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TrackPlannerTest {
    private var nextId = 1L

    private fun audio(
        language: String,
        codec: String,
        channels: Int,
        profile: String? = null,
        title: String? = null,
        selected: Boolean = false,
    ) = PlexStream(
        id = nextId++,
        streamType = PlexStream.TYPE_AUDIO,
        codec = codec,
        channels = channels,
        profile = profile,
        title = title,
        languageCode = language,
        selected = selected,
    )

    private fun subtitle(language: String, forced: Boolean = false, title: String? = null, codec: String = "srt") = PlexStream(
        id = nextId++,
        streamType = PlexStream.TYPE_SUBTITLE,
        codec = codec,
        languageCode = language,
        forced = forced,
        title = title,
    )

    @Test fun languageKeys() {
        assertEquals("por", Languages.key("pt-BR"))
        assertEquals("por", Languages.key("por"))
        assertEquals("eng", Languages.key("en"))
        assertEquals("fra", Languages.key("fre"))
        assertEquals("deu", Languages.key("ger"))
        assertNull(Languages.key("und"))
        assertNull(Languages.key(null))
    }

    @Test fun picksAtmosThenLosslessWithinTheLanguage() {
        val plain = audio("eng", "ac3", 6, selected = true)
        val atmos = audio("eng", "truehd", 8, profile = "truehd atmos")
        val lossless = audio("eng", "dca", 8, profile = "ma")
        val foreignAtmos = audio("spa", "eac3", 6, profile = "atmos")
        assertEquals(atmos, TrackPlanner.pickAudio(listOf(plain, lossless, foreignAtmos, atmos), null, null))
        assertEquals(foreignAtmos, TrackPlanner.pickAudio(listOf(plain, lossless, foreignAtmos, atmos), "es", null))
    }

    @Test fun commentaryOnlyWinsWhenAlone() {
        val main = audio("eng", "eac3", 6, selected = true)
        val commentary = audio("eng", "flac", 2, title = "Director's Commentary")
        assertEquals(main, TrackPlanner.pickAudio(listOf(commentary, main), null, null))
    }

    @Test fun followsTheShowsChoiceAcrossEpisodes() {
        // Picked in an earlier episode: the Portuguese 2.0 dub.
        val picked = audio("por", "aac", 2, title = "Dublado")
        val memory = TrackMemory(audio = TrackChoice.of(picked))
        // This episode orders its tracks differently and has a 5.1 original.
        val original = audio("jpn", "eac3", 6, selected = true)
        val dub = audio("por", "aac", 2, title = "Dublado")
        assertEquals(dub, TrackPlanner.pickAudio(listOf(original, dub), null, memory))
        // A file without that language falls back to the normal rules.
        assertEquals(original, TrackPlanner.pickAudio(listOf(original), null, memory))
    }

    @Test fun subtitlesForForeignAudio() {
        val english = subtitle("eng")
        val englishForced = subtitle("eng", forced = true)
        val japaneseSigns = subtitle("jpn", forced = true)
        val subtitles = listOf(englishForced, english, japaneseSigns)
        val japaneseAudio = audio("jpn", "flac", 2)
        val englishAudio = audio("eng", "eac3", 6)
        // Japanese audio, an English reader: full English subtitles.
        assertEquals(english, TrackPlanner.pickSubtitle(subtitles, SubtitleMode.FOREIGN_AUDIO, "en", null, japaneseAudio))
        // English audio: only the forced English track.
        assertEquals(englishForced, TrackPlanner.pickSubtitle(subtitles, SubtitleMode.FOREIGN_AUDIO, "en", null, englishAudio))
        assertEquals(japaneseSigns, TrackPlanner.pickSubtitle(subtitles, SubtitleMode.FORCED_ONLY, "en", null, japaneseAudio))
        assertNull(TrackPlanner.pickSubtitle(subtitles, SubtitleMode.OFF, "en", null, japaneseAudio))
        assertEquals(english, TrackPlanner.pickSubtitle(subtitles, SubtitleMode.ALWAYS, "en", null, englishAudio))
    }

    @Test fun subtitleMemory() {
        val english = subtitle("eng", title = "English (SDH)")
        val englishPlain = subtitle("eng")
        val audio = audio("eng", "eac3", 6)
        val off = TrackMemory(subtitlesOff = true)
        assertNull(TrackPlanner.pickSubtitle(listOf(english), SubtitleMode.ALWAYS, "en", off, audio))
        val sdh = TrackMemory(subtitle = TrackChoice.of(subtitle("eng", title = "English (SDH)")))
        assertEquals(english, TrackPlanner.pickSubtitle(listOf(englishPlain, english), SubtitleMode.OFF, "en", sdh, audio))
    }
}
