package dev.forcetower.candela.player

import dev.forcetower.candela.data.VideoZoom
import org.junit.Assert.assertEquals
import org.junit.Test

class PictureSizeTest {
    // A 19.5:9 phone in landscape.
    private val screenWidth = 3120f
    private val screenHeight = 1440f

    private fun size(zoom: VideoZoom, aspect: Float) = pictureSize(zoom, aspect, screenWidth, screenHeight)

    private fun assertSize(expectedWidth: Float, expectedHeight: Float, actual: Pair<Float, Float>) {
        assertEquals(expectedWidth, actual.first, 0.5f)
        assertEquals(expectedHeight, actual.second, 0.5f)
    }

    @Test fun sixteenByNine() {
        val aspect = 16f / 9f
        assertSize(2560f, 1440f, size(VideoZoom.FIT, aspect)) // bars at the sides
        // As wide as the screen: a 16:9 file with a 2.39:1 film inside loses only its own bars.
        assertSize(3120f, 1755f, size(VideoZoom.FIT_WIDTH, aspect))
        assertSize(3120f, 1755f, size(VideoZoom.FILL, aspect))
        assertSize(2560f, 1440f, size(VideoZoom.FIT_HEIGHT, aspect))
        assertSize(3120f, 1440f, size(VideoZoom.STRETCH, aspect))
    }

    @Test fun scope() {
        val aspect = 2.39f
        assertSize(3120f, 1305.4f, size(VideoZoom.FIT, aspect)) // bars top and bottom
        assertSize(3120f, 1305.4f, size(VideoZoom.FIT_WIDTH, aspect))
        assertSize(3441.6f, 1440f, size(VideoZoom.FILL, aspect))
        assertSize(3441.6f, 1440f, size(VideoZoom.FIT_HEIGHT, aspect))
    }

    @Test fun tapCyclesThroughModesThatLookDifferent() {
        val wide = 16f / 9f
        assertEquals(VideoZoom.FIT_WIDTH, nextZoom(VideoZoom.FIT, wide, screenWidth, screenHeight))
        assertEquals(VideoZoom.STRETCH, nextZoom(VideoZoom.FIT_WIDTH, wide, screenWidth, screenHeight))
        assertEquals(VideoZoom.FIT, nextZoom(VideoZoom.STRETCH, wide, screenWidth, screenHeight))
        // Picked from the menu: fill looks like fit width here, so the next one is stretch.
        assertEquals(VideoZoom.STRETCH, nextZoom(VideoZoom.FILL, wide, screenWidth, screenHeight))
        val scope = 2.39f
        assertEquals(VideoZoom.FIT_HEIGHT, nextZoom(VideoZoom.FIT, scope, screenWidth, screenHeight))
        assertEquals(VideoZoom.STRETCH, nextZoom(VideoZoom.FIT_HEIGHT, scope, screenWidth, screenHeight))
        // Size not known yet: every mode in turn.
        assertEquals(VideoZoom.FIT_WIDTH, nextZoom(VideoZoom.FIT, 0f, screenWidth, screenHeight))
    }
}
