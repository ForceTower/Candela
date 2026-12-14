package dev.forcetower.candela.player

import android.content.Intent
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.forcetower.candela.appContainer
import dev.forcetower.candela.data.SessionState
import dev.forcetower.candela.data.VideoZoom
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Pinches the playing video with two (injected) fingers: out fills the screen, in fits the
 * picture. Needs the app connected to a server and an item:
 *
 *   adb shell am instrument -w -e class dev.forcetower.candela.player.PinchZoomTest \
 *     -e ratingKey <key> dev.forcetower.candela.debug.test/androidx.test.runner.AndroidJUnitRunner
 *
 * Install with installDebugAndroidTest (connectedAndroidTest would uninstall the app and its
 * sign-in afterwards). Nothing is reported to the server, and the item's remembered choices are
 * restored at the end.
 */
@RunWith(AndroidJUnit4::class)
class PinchZoomTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test fun pinchSwitchesBetweenFitAndFill() {
        val ratingKey = InstrumentationRegistry.getArguments().getString("ratingKey")
        assumeTrue("ratingKey not set", ratingKey != null)
        val container = context.appContainer
        container.reportPlayback = false
        val server = runBlocking {
            withTimeout(20_000) { (container.session.state.first { it is SessionState.Ready } as SessionState.Ready).server }
        }
        val item = runBlocking { server.metadata(ratingKey!!) }!!
        val key = "${server.connection.machineIdentifier}:" +
            (item.grandparentRatingKey?.takeIf { item.type == "episode" }?.let { "show:$it" } ?: "item:${item.ratingKey}")
        val before = runBlocking { container.settings.trackMemory(key) }
        val intent = Intent(context, PlayerActivity::class.java)
            .putExtra("rating_key", ratingKey)
            .putExtra("start_ms", 600_000L)
        try {
            ActivityScenario.launch<PlayerActivity>(intent).use { scenario ->
                SystemClock.sleep(6_000)
                var width = 0
                var height = 0
                scenario.onActivity {
                    width = it.window.decorView.width
                    height = it.window.decorView.height
                }
                pinch(width / 2f, height / 2f, from = height * 0.08f, to = height * 0.35f)
                assertEquals(VideoZoom.FILL, zoomOf(key))
                pinch(width / 2f, height / 2f, from = height * 0.35f, to = height * 0.08f)
                assertEquals(VideoZoom.FIT, zoomOf(key))
            }
        } finally {
            runBlocking {
                if (before == null) container.settings.forgetTrackMemory(key) else container.settings.saveTrackMemory(key, before)
            }
        }
    }

    private fun zoomOf(key: String): VideoZoom? {
        SystemClock.sleep(800)
        return runBlocking { context.appContainer.settings.trackMemory(key)?.zoom }
    }

    /** Two fingers on a horizontal line through ([cx], [cy]), from [from] to [to] px off centre. */
    private fun pinch(cx: Float, cy: Float, from: Float, to: Float) {
        val automation = instrumentation.uiAutomation
        val downTime = SystemClock.uptimeMillis()
        var time = downTime

        fun inject(action: Int, spread: Float, pointers: Int) {
            val properties = Array(pointers) { i ->
                MotionEvent.PointerProperties().apply {
                    id = i
                    toolType = MotionEvent.TOOL_TYPE_FINGER
                }
            }
            val coords = Array(pointers) { i ->
                MotionEvent.PointerCoords().apply {
                    x = if (i == 0) cx - spread else cx + spread
                    y = cy
                    pressure = 1f
                    size = 1f
                }
            }
            val event = MotionEvent.obtain(downTime, time, action, pointers, properties, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
            automation.injectInputEvent(event, true)
            event.recycle()
        }

        val second = 1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT
        inject(MotionEvent.ACTION_DOWN, from, 1)
        time += 10
        inject(MotionEvent.ACTION_POINTER_DOWN or second, from, 2)
        for (step in 1..12) {
            time += 16
            inject(MotionEvent.ACTION_MOVE, from + (to - from) * step / 12, 2)
            SystemClock.sleep(16)
        }
        time += 10
        inject(MotionEvent.ACTION_POINTER_UP or second, to, 2)
        time += 10
        inject(MotionEvent.ACTION_UP, to, 1)
    }
}
