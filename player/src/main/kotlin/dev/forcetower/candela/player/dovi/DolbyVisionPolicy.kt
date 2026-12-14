package dev.forcetower.candela.player.dovi

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import dev.forcetower.candela.dovi.DoviAccessUnitConverter
import dev.forcetower.candela.dovi.DoviAccessUnitConverter.Stats
import dev.forcetower.candela.player.DeviceCapabilities
import dev.forcetower.candela.player.DolbyVisionMode

/** Decides, per video track, whether Dolby Vision is played natively or converted. */
class DolbyVisionPolicy(
    private val capabilities: DeviceCapabilities,
    private val mode: () -> DolbyVisionMode,
) {
    sealed interface Decision {
        data class Convert(val profile: Int, val mode: DoviAccessUnitConverter.Mode) : Decision

        /** Profile 5: decode the IPT base layer as HEVC and reconstruct it on the GPU. */
        data class Reshape(val profile: Int) : Decision

        data class PassThrough(val unsupportedProfile: Int? = null, val nativeDolbyVision: Boolean = false) : Decision
    }

    fun decide(format: Format): Decision {
        if (format.sampleMimeType != MimeTypes.VIDEO_DOLBY_VISION) return Decision.PassThrough()
        val codecs = format.codecs ?: return Decision.PassThrough()
        val profile = profileOf(codecs) ?: return Decision.PassThrough()
        val hevcBaseLayer = codecs.startsWith("dvhe") || codecs.startsWith("dvh1")
        val currentMode = mode()

        if (currentMode == DolbyVisionMode.AUTO && capabilities.hasDolbyVisionDecoder) {
            return Decision.PassThrough(nativeDolbyVision = true)
        }
        if (hevcBaseLayer && profile == 5) return Decision.Reshape(profile)
        // Profile 7 (dual layer, HDR10 base) and 8.x (single layer, HDR10/SDR/HLG base) are
        // convertible.
        if (!hevcBaseLayer || profile !in setOf(7, 8)) {
            return Decision.PassThrough(unsupportedProfile = profile)
        }
        val transfer = format.colorInfo?.colorTransfer ?: Format.NO_VALUE
        val pqBaseLayer = transfer == Format.NO_VALUE || transfer == C.COLOR_TRANSFER_ST2084
        val converterMode = if (currentMode == DolbyVisionMode.HDR10 || !pqBaseLayer) {
            // HDR10+ metadata only makes sense on a PQ base layer (not 8.2 SDR or 8.4 HLG).
            DoviAccessUnitConverter.Mode.HDR10_BASE_LAYER
        } else {
            DoviAccessUnitConverter.Mode.HDR10_PLUS
        }
        return Decision.Convert(profile, converterMode)
    }

    companion object {
        /** "dvhe.07.06" -> 7 */
        fun profileOf(codecs: String): Int? = codecs.split('.').getOrNull(1)?.toIntOrNull()
    }
}

/** Live Dolby Vision status for one player, for diagnostics and the UI. */
class DolbyVisionSession {
    data class Status(
        val profile: Int? = null,
        val state: State = State.NONE,
        val stats: Stats? = null,
    )

    enum class State { NONE, NATIVE, CONVERTED_HDR10_PLUS, CONVERTED_HDR10, RESHAPED, UNSUPPORTED }

    @Volatile var status: Status = Status()
        private set

    /** Per-frame reshaping parameters for profile 5 (read by the GL renderer). */
    val timeline = dev.forcetower.candela.player.dovi.gl.DoviFrameTimeline()

    /** Called (on the loading thread) when a track needs GPU reshaping. */
    @Volatile var onReshapeRequired: (() -> Unit)? = null

    internal fun onReshaping(profile: Int, stats: Stats) {
        val changed = status.state != State.RESHAPED
        status = Status(profile, State.RESHAPED, stats)
        if (changed) onReshapeRequired?.invoke()
    }

    internal fun onConverting(profile: Int, mode: DoviAccessUnitConverter.Mode, stats: Stats) {
        val state = if (mode == DoviAccessUnitConverter.Mode.HDR10_PLUS) State.CONVERTED_HDR10_PLUS else State.CONVERTED_HDR10
        status = Status(profile, state, stats)
    }

    internal fun onUnsupported(profile: Int) {
        status = Status(profile, State.UNSUPPORTED)
    }

    internal fun onNative() {
        status = Status(state = State.NATIVE)
    }

    fun reset() {
        status = Status()
        timeline.clear()
    }
}
