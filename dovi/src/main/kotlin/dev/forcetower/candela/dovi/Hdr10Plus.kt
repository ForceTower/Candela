package dev.forcetower.candela.dovi

import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt

/** SMPTE ST 2084 (PQ) transfer function. */
object Pq {
    private const val M1 = 2610.0 / 16384.0
    private const val M2 = 2523.0 / 4096.0 * 128.0
    private const val C1 = 3424.0 / 4096.0
    private const val C2 = 2413.0 / 4096.0 * 32.0
    private const val C3 = 2392.0 / 4096.0 * 32.0

    /** Normalized PQ signal (0..1) to absolute luminance in nits. */
    fun toNits(signal: Double): Double {
        val e = signal.coerceIn(0.0, 1.0).pow(1.0 / M2)
        val num = max(e - C1, 0.0)
        val den = C2 - C3 * e
        return 10000.0 * (num / den).pow(1.0 / M1)
    }

    /** Absolute luminance in nits to normalized PQ signal (0..1). */
    fun fromNits(nits: Double): Double {
        val y = (nits / 10000.0).coerceIn(0.0, 1.0).pow(M1)
        return ((C1 + C2 * y) / (1.0 + C3 * y)).pow(M2)
    }

    /** 12-bit PQ code value (as used by Dolby Vision metadata) to nits. */
    fun code12ToNits(code: Int): Double = toNits(code / 4095.0)
}

/**
 * SMPTE ST 2094-40 (HDR10+) dynamic metadata, single processing window, application version 1.
 * Luminance-like values ([maxScl], [averageMaxRgb], [distributionValues]) are in units of
 * 0.1 nit, i.e. 100000 == 10000 nits.
 */
data class Hdr10PlusMetadata(
    val targetedSystemDisplayMaximumLuminance: Int,
    val maxScl: IntArray,
    val averageMaxRgb: Int,
    val distributionPercentages: IntArray,
    val distributionValues: IntArray,
    val fractionBrightPixels: Int = 0,
    val kneePointX: Int = 0,
    val kneePointY: Int = 0,
    val bezierCurveAnchors: IntArray? = null,
) {
    init {
        require(maxScl.size == 3)
        require(distributionPercentages.size == distributionValues.size)
        require(distributionPercentages.size == 9 || distributionPercentages.size == 10)
    }

    val toneMappingFlag: Boolean get() = bezierCurveAnchors != null

    /** Serializes the ITU-T T.35 payload (country code included), as carried in an SEI message. */
    fun encodeT35(): ByteArray {
        val w = BitWriter(64)
        w.writeBits(0xB5, 8) // itu_t_t35_country_code: United States
        w.writeBits(0x003C, 16) // terminal_provider_code: Samsung
        w.writeBits(0x0001, 16) // terminal_provider_oriented_code
        w.writeBits(4, 8) // application_identifier
        w.writeBits(1, 8) // application_version
        w.writeBits(1, 2) // num_windows
        w.writeBits(targetedSystemDisplayMaximumLuminance.toLong(), 27)
        w.writeFlag(false) // targeted_system_display_actual_peak_luminance_flag
        for (v in maxScl) w.writeBits(v.coerceIn(0, 100_000).toLong(), 17)
        w.writeBits(averageMaxRgb.coerceIn(0, 100_000).toLong(), 17)
        w.writeBits(distributionPercentages.size.toLong(), 4)
        for (i in distributionPercentages.indices) {
            w.writeBits(distributionPercentages[i].toLong(), 7)
            w.writeBits(distributionValues[i].coerceIn(0, 100_000).toLong(), 17)
        }
        w.writeBits(fractionBrightPixels.toLong(), 10)
        w.writeFlag(false) // mastering_display_actual_peak_luminance_flag
        w.writeFlag(toneMappingFlag)
        bezierCurveAnchors?.let { anchors ->
            w.writeBits(kneePointX.toLong(), 12)
            w.writeBits(kneePointY.toLong(), 12)
            w.writeBits(anchors.size.toLong(), 4)
            for (a in anchors) w.writeBits(a.toLong(), 10)
        }
        w.writeFlag(false) // color_saturation_mapping_flag
        w.byteAlign()
        return w.toByteArray()
    }

    /** Builds a complete HEVC prefix SEI NAL unit (header included, no start code). */
    fun toHevcPrefixSeiNal(): ByteArray {
        val t35 = encodeT35()
        val sei = java.io.ByteArrayOutputStream(t35.size + 8)
        sei.write(4) // payloadType: user_data_registered_itu_t_t35
        var size = t35.size
        while (size >= 255) {
            sei.write(0xFF)
            size -= 255
        }
        sei.write(size)
        sei.write(t35)
        sei.write(0x80) // rbsp_trailing_bits
        val escaped = HevcNal.escape(sei.toByteArray())
        return byteArrayOf((HevcNal.TYPE_PREFIX_SEI shl 1).toByte(), 0x01) + escaped
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Hdr10PlusMetadata) return false
        return targetedSystemDisplayMaximumLuminance == other.targetedSystemDisplayMaximumLuminance &&
            maxScl.contentEquals(other.maxScl) &&
            averageMaxRgb == other.averageMaxRgb &&
            distributionPercentages.contentEquals(other.distributionPercentages) &&
            distributionValues.contentEquals(other.distributionValues) &&
            fractionBrightPixels == other.fractionBrightPixels &&
            kneePointX == other.kneePointX &&
            kneePointY == other.kneePointY &&
            (bezierCurveAnchors?.contentEquals(other.bezierCurveAnchors ?: IntArray(0)) ?: (other.bezierCurveAnchors == null))
    }

    override fun hashCode(): Int {
        var result = targetedSystemDisplayMaximumLuminance
        result = 31 * result + maxScl.contentHashCode()
        result = 31 * result + averageMaxRgb
        result = 31 * result + distributionValues.contentHashCode()
        return result
    }

    companion object {
        val STANDARD_PERCENTAGES = intArrayOf(1, 5, 10, 25, 50, 75, 90, 95, 99)

        /** Returns true if [rbsp] (an SEI NAL payload without header) contains HDR10+ T.35 data. */
        fun containsHdr10Plus(rbsp: ByteArray): Boolean {
            val signature = byteArrayOf(0xB5.toByte(), 0x00, 0x3C, 0x00, 0x01, 0x04)
            outer@ for (i in 0..rbsp.size - signature.size) {
                for (j in signature.indices) if (rbsp[i + j] != signature[j]) continue@outer
                return true
            }
            return false
        }
    }
}

/**
 * Maps Dolby Vision level 1 display management metadata (per-shot min / max / average maxRGB)
 * to HDR10+ "profile A" metadata (scene statistics, no Bezier curve, so the display's own tone
 * mapper adapts per scene).
 *
 * Dolby Vision only carries three statistics per shot, so the HDR10+ percentile distribution is
 * synthesized: linear in the PQ domain from min to average across the lower half, and a convex
 * ramp from average to max across the upper half (highlights occupy few pixels).
 */
object DoviHdr10PlusMapper {
    fun map(level1: DmLevel1): Hdr10PlusMetadata {
        val minPq = (level1.minPq / 4095.0).coerceIn(0.0, 1.0)
        val maxPq = (level1.maxPq / 4095.0).coerceIn(minPq, 1.0)
        val avgPq = (level1.avgPq / 4095.0).coerceIn(minPq, maxPq)

        fun units(pq: Double): Int = (Pq.toNits(pq) * 10.0).roundToInt().coerceIn(0, 100_000)

        val maxUnits = units(maxPq)
        val percentages = Hdr10PlusMetadata.STANDARD_PERCENTAGES
        val values = IntArray(percentages.size)
        var previous = 0
        for (i in percentages.indices) {
            val p = percentages[i].toDouble()
            val pq = if (p <= 50.0) {
                minPq + (avgPq - minPq) * (p / 50.0)
            } else {
                val t = (p - 50.0) / 50.0
                avgPq + (maxPq - avgPq) * t * t
            }
            val v = units(pq).coerceIn(previous, maxUnits)
            values[i] = v
            previous = v
        }

        return Hdr10PlusMetadata(
            targetedSystemDisplayMaximumLuminance = 0,
            maxScl = intArrayOf(maxUnits, maxUnits, maxUnits),
            averageMaxRgb = units(avgPq),
            distributionPercentages = percentages,
            distributionValues = values,
        )
    }
}
