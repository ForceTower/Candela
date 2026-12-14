package dev.forcetower.candela.player

import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import androidx.media3.common.Player
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import okhttp3.OkHttpClient
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Plays real media from a Plex server on the device (headless, muted) and reports which decoders
 * were used, the audio output layout, frames rendered / dropped and the Dolby Vision conversion.
 */
@RunWith(AndroidJUnit4::class)
class DevicePlaybackTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun playbackMatrix() {
        DeviceTestArgs.requireConfigured()
        val capabilities = DeviceCapabilities.probe(context)
        report(
            "device",
            "dvDecoders=${capabilities.dolbyVisionDecoders} atmosDecoders=${capabilities.atmosCapableDolbyDecoders} " +
                "hdrTypes=${capabilities.displayHdrTypes}",
        )
        val failures = mutableListOf<String>()
        for (case in DeviceTestArgs.cases) {
            val result = runCatching { playCase(capabilities, case) }
            val line = result.getOrElse { "EXCEPTION ${it.javaClass.simpleName}: ${it.message}" }
            report(case.name, line)
            if (result.isFailure || line.startsWith("FAIL")) failures += "${case.name}: $line"
        }
        assertTrue("Failures:\n" + failures.joinToString("\n"), failures.isEmpty())
    }

    private fun playCase(capabilities: DeviceCapabilities, case: DeviceTestArgs.Case): String {
        val name = case.name
        val thread = HandlerThread("player-$name").apply { start() }
        val handler = Handler(thread.looper)
        val surface = OffscreenSurface()
        val player = handler.await {
            CandelaPlayer.create(
                context,
                capabilities,
                OkHttpClient(),
                DeviceTestArgs.headers,
                looper = thread.looper,
            ) { PlaybackSettings() }.also {
                it.exoPlayer.volume = 0f
                it.videoOutput.setDisplaySurface(surface.surface, 1920, 1080)
                it.play(MediaRequest(uri = DeviceTestArgs.baseUrl + case.partKey, title = name, startPositionMs = 120_000))
            }
        }
        // Like the app's video view: the GPU path (profile 5) gets a surface the decoder never held.
        var gpuSurface: OffscreenSurface? = null
        fun output() = gpuSurface ?: surface
        fun followRoute() {
            if (gpuSurface != null) return
            val reshaping = handler.await { player.videoOutput.reshapingState.value }
            if (reshaping) {
                val fresh = OffscreenSurface()
                gpuSurface = fresh
                handler.await { player.videoOutput.setDisplaySurface(fresh.surface, 1920, 1080) }
            }
        }
        try {
            // Wait for playback to start (or fail).
            val startDeadline = SystemClock.elapsedRealtime() + 45_000
            var started = false
            while (SystemClock.elapsedRealtime() < startDeadline) {
                followRoute()
                val (state, playing, error) = handler.await {
                    Triple(player.exoPlayer.playbackState, player.exoPlayer.isPlaying, player.exoPlayer.playerError)
                }
                if (error != null) break
                if (state == Player.STATE_READY && playing) {
                    started = true
                    break
                }
                SystemClock.sleep(250)
            }
            if (started && case.audioMimeTypes.isNotEmpty()) {
                // A track's "default" flag outranks MIME preferences, so force the track explicitly.
                handler.await {
                    val exo = player.exoPlayer
                    val group = exo.currentTracks.groups.firstOrNull { g ->
                        g.type == androidx.media3.common.C.TRACK_TYPE_AUDIO &&
                            (0 until g.length).any { g.getTrackFormat(it).sampleMimeType in case.audioMimeTypes }
                    }
                    if (group != null) {
                        exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
                            .setOverrideForType(androidx.media3.common.TrackSelectionOverride(group.mediaTrackGroup, 0))
                            .build()
                    }
                }
                SystemClock.sleep(3_000)
            }
            val startMs = handler.await { player.exoPlayer.currentPosition }
            followRoute()
            val framesAtStart = output().frames.get()
            if (started) SystemClock.sleep(DeviceTestArgs.seconds * 1000L)

            return handler.await {
                val exo = player.exoPlayer
                player.diagnostics.refresh()
                val d = player.diagnostics.snapshot.value
                val v = exo.videoDecoderCounters
                val dv = d.dolbyVision
                val playedMs = exo.currentPosition - startMs
                val frames = output().frames.get() - framesAtStart
                val fps = if (playedMs > 0) frames * 1000.0 / playedMs else 0.0
                val timeline = player.videoOutput.timeline
                // Profile 5: (nearly) every frame must be reshaped with its own RPU.
                val reshapedOk = player.videoOutput.renderer == null ||
                    timeline.exactFrames.get() >= 0.95 * (timeline.exactFrames.get() + timeline.nearestFrames.get() + timeline.unmatchedFrames.get())
                val ok = started && exo.playerError == null && frames > 0 && reshapedOk
                buildString {
                    append(if (ok) "OK" else "FAIL")
                    append(" | video=${d.videoDecoder} ${d.videoFormat?.sampleMimeType} ${d.videoFormat?.codecs} ${d.videoFormat?.width}x${d.videoFormat?.height}")
                    append(" transfer=${d.videoFormat?.colorInfo?.colorTransfer}")
                    append(" | fps=${"%.1f".format(fps)} rendered=${v?.renderedOutputBufferCount} dropped=${v?.droppedBufferCount}")
                    append(" | audio=${d.audioDecoder} ${d.audioFormat?.sampleMimeType} in=${d.audioFormat?.channelCount}ch out=${d.audioOutputDescription}")
                    if (dv.state != dev.forcetower.candela.player.dovi.DolbyVisionSession.State.NONE) {
                        val s = dv.stats
                        append(" | DV p${dv.profile} ${dv.state}")
                        if (s != null) append(" rpus=${s.rpusParsed} err=${s.rpuErrors} hdr10+=${s.hdr10PlusInjected} el=${s.enhancementLayerNalsDropped} L1=${s.lastLevel1}")
                        player.videoOutput.renderer?.let { r ->
                            append(" gpu=${r.framesRendered} noParams=${r.framesWithoutParams} hdrOut=${r.hdrOutput}")
                            append(" rpuFrames exact=${timeline.exactFrames} nearest=${timeline.nearestFrames} unmatched=${timeline.unmatchedFrames}")
                        }
                    }
                    exo.playerError?.let { append(" | ERROR ${it.errorCodeName}: ${it.cause?.message ?: it.message}") }
                }
            }
        } finally {
            handler.await { player.release() }
            surface.close()
            gpuSurface?.close()
            thread.quitSafely()
        }
    }
}
