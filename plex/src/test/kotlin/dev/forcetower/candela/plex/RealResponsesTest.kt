package dev.forcetower.candela.plex

import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Opt-in: parses every JSON response captured from a real server (-Pplex.responseDir=/path) to
 * catch schema surprises that hand-written fixtures miss.
 */
class RealResponsesTest {
    @Test fun parsesCapturedResponses() {
        val dir = System.getProperty("plex.responseDir").orEmpty()
        assumeTrue("plex.responseDir not set", dir.isNotEmpty())
        val files = File(dir).listFiles { f -> f.extension == "json" }.orEmpty()
        assumeTrue(files.isNotEmpty())
        for (file in files) {
            val container = PlexJson.decodeFromString(PlexResponse.serializer(), file.readText()).container
            val items = container.metadata + container.hubs.flatMap { it.metadata }
            println("${file.name}: ${container.directories.size} dirs, ${items.size} items, " +
                "${items.sumOf { m -> m.media.sumOf { it.parts.sumOf { p -> p.streams.size } } }} streams")
            assertTrue(container.size >= 0)
        }
    }
}
