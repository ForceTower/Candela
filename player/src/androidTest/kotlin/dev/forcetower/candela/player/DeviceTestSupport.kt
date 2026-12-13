package dev.forcetower.candela.player

import android.graphics.ImageFormat
import android.hardware.HardwareBuffer
import android.media.ImageReader
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assume.assumeTrue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Configuration for on-device playback tests, passed as instrumentation arguments:
 *
 * - `baseUrl`: Plex server URL reachable from the device (e.g. http://127.0.0.1:32400 with
 *   `adb reverse tcp:32400 tcp:32400`).
 * - `token`: Plex token for that server.
 * - `cases`: `name|/library/parts/...[|audio/mime1,audio/mime2];name2|...` media parts to play,
 *   optionally with preferred audio MIME types (to pick e.g. the DTS track over a default one).
 * - `seconds`: how long to play each case (default 8).
 */
object DeviceTestArgs {
    data class Case(val name: String, val partKey: String, val audioMimeTypes: List<String>)

    private val args: Bundle get() = InstrumentationRegistry.getArguments()
    val baseUrl: String get() = args.getString("baseUrl").orEmpty().trimEnd('/')
    val token: String get() = args.getString("token").orEmpty()
    val seconds: Int get() = args.getString("seconds")?.toIntOrNull() ?: 8
    val cases: List<Case>
        get() = args.getString("cases").orEmpty().split(';').filter { it.contains('|') }.map {
            val parts = it.split('|')
            Case(parts[0], parts[1], parts.getOrNull(2)?.split(',')?.filter(String::isNotBlank).orEmpty())
        }

    fun requireConfigured() {
        assumeTrue("Plex device test arguments not provided", baseUrl.isNotEmpty() && token.isNotEmpty())
    }

    val headers: Map<String, String>
        get() = mapOf(
            "X-Plex-Token" to token,
            "X-Plex-Client-Identifier" to "candela-device-tests",
            "X-Plex-Product" to "Candela",
        )
}

/** Runs [block] on [handler]'s thread and waits for it. */
fun <T> Handler.await(block: () -> T): T {
    var result: Result<T>? = null
    val latch = CountDownLatch(1)
    post {
        result = runCatching(block)
        latch.countDown()
    }
    check(latch.await(30, TimeUnit.SECONDS)) { "Timed out on handler thread" }
    return result!!.getOrThrow()
}

/** An offscreen video sink that consumes and counts frames (works with the screen off). */
class OffscreenSurface(width: Int = 1920, height: Int = 1080) : AutoCloseable {
    private val thread = HandlerThread("offscreen-surface").apply { start() }
    val frames = AtomicInteger()
    private val reader = ImageReader.newInstance(
        width,
        height,
        ImageFormat.PRIVATE,
        4,
        HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE,
    ).apply {
        setOnImageAvailableListener({ r ->
            r.acquireLatestImage()?.let {
                frames.incrementAndGet()
                it.close()
            }
        }, Handler(thread.looper))
    }
    val surface = reader.surface

    override fun close() {
        reader.close()
        thread.quitSafely()
    }
}

fun report(key: String, value: String) {
    Log.i("CandelaDeviceTest", "$key: $value")
    InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply { putString(key, value) })
}
