package dev.forcetower.candela.dovi

import java.util.concurrent.atomic.AtomicLong

/**
 * Rewrites Dolby Vision HEVC access units (Annex-B) into plain HEVC that any HDR10 / HDR10+
 * decoder can play:
 *
 * - Dolby Vision RPU NAL units (type 62) are parsed and removed.
 * - Enhancement layer NAL units (type 63, single-track profile 7) are removed, leaving the
 *   HDR10-compatible base layer.
 * - In [Mode.HDR10_PLUS], an HDR10+ prefix SEI derived from the RPU's level 1 metadata is
 *   inserted before the first slice, unless the stream already carries native HDR10+.
 *
 * Only valid for profiles with an HDR10 base layer (7, 8.1). Instances are stateful (the RPU
 * parser carries state across frames): use one per track and feed access units in decode order.
 */
class DoviAccessUnitConverter(dvProfile: Int, private val mode: Mode = Mode.HDR10_PLUS) {
    enum class Mode {
        /** Strip Dolby Vision and add equivalent HDR10+ dynamic metadata. */
        HDR10_PLUS,

        /** Strip Dolby Vision only, leaving HDR10 static metadata. */
        HDR10_BASE_LAYER,
    }

    class Stats {
        val accessUnits = AtomicLong()
        val rpusParsed = AtomicLong()
        val rpuErrors = AtomicLong()
        val hdr10PlusInjected = AtomicLong()
        val nativeHdr10PlusUnits = AtomicLong()
        val enhancementLayerNalsDropped = AtomicLong()

        @Volatile var lastLevel1: DmLevel1? = null

        @Volatile var lastLevel6: DmLevel6? = null

        @Volatile var lastError: String? = null
    }

    val stats = Stats()
    private val parser = DoviRpuParser(dvProfile)

    /** The RPU parsed from the most recent access unit, or null if it had none (or it failed). */
    var lastRpu: DoviRpu? = null
        private set
    private var currentLevel1: DmLevel1? = null
    private var cachedLevel1: DmLevel1? = null
    private var cachedSei: ByteArray? = null

    /** Converts one access unit; returns the rewritten Annex-B bytes (4-byte start codes). */
    fun convert(data: ByteArray, offset: Int = 0, length: Int = data.size - offset): ByteArray {
        stats.accessUnits.incrementAndGet()
        lastRpu = null
        val units = HevcNal.split(data, offset, length)

        // Pass 1: parse the RPU (it is the last NAL of the access unit) and detect native HDR10+.
        var hasNativeHdr10Plus = false
        for (unit in units) {
            when (HevcNal.type(data, unit.first)) {
                HevcNal.TYPE_DOVI_RPU -> parseRpu(data, unit)
                HevcNal.TYPE_PREFIX_SEI -> if (!hasNativeHdr10Plus) {
                    val payload = HevcNal.unescape(data, unit.first + 2, unit.last - unit.first - 1)
                    hasNativeHdr10Plus = Hdr10PlusMetadata.containsHdr10Plus(payload)
                }
            }
        }
        if (hasNativeHdr10Plus) stats.nativeHdr10PlusUnits.incrementAndGet()

        val sei = if (mode == Mode.HDR10_PLUS && !hasNativeHdr10Plus) seiFor(currentLevel1) else null

        // Pass 2: assemble the output.
        val out = ByteArray(length + (sei?.size ?: 0) + 4 * (units.size + 1))
        var o = 0
        var seiWritten = false
        for (unit in units) {
            val type = HevcNal.type(data, unit.first)
            if (type == HevcNal.TYPE_DOVI_RPU) continue
            if (type == HevcNal.TYPE_DOVI_EL) {
                stats.enhancementLayerNalsDropped.incrementAndGet()
                continue
            }
            if (sei != null && !seiWritten && HevcNal.isVcl(type)) {
                o = writeNal(out, o, sei, 0, sei.size)
                seiWritten = true
                stats.hdr10PlusInjected.incrementAndGet()
            }
            o = writeNal(out, o, data, unit.first, unit.last - unit.first + 1)
        }
        return out.copyOf(o)
    }

    private fun parseRpu(data: ByteArray, unit: IntRange) {
        try {
            val rbsp = HevcNal.unescape(data, unit.first + 2, unit.last - unit.first - 1)
            val rpu = parser.parse(rbsp)
            lastRpu = rpu
            stats.rpusParsed.incrementAndGet()
            rpu.level1?.let {
                currentLevel1 = it
                stats.lastLevel1 = it
            }
            rpu.level6?.let { stats.lastLevel6 = it }
        } catch (e: RuntimeException) {
            // Keep the previous shot's metadata; one bad RPU must not break playback.
            stats.rpuErrors.incrementAndGet()
            stats.lastError = e.message
        }
    }

    private fun seiFor(level1: DmLevel1?): ByteArray? {
        if (level1 == null) return null
        if (level1 != cachedLevel1) {
            cachedSei = DoviHdr10PlusMapper.map(level1).toHevcPrefixSeiNal()
            cachedLevel1 = level1
        }
        return cachedSei
    }

    private fun writeNal(out: ByteArray, position: Int, src: ByteArray, srcOffset: Int, srcLength: Int): Int {
        var o = position
        out[o++] = 0
        out[o++] = 0
        out[o++] = 0
        out[o++] = 1
        System.arraycopy(src, srcOffset, out, o, srcLength)
        return o + srcLength
    }
}
