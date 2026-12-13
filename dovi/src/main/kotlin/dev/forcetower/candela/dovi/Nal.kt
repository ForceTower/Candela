package dev.forcetower.candela.dovi

/** HEVC NAL unit helpers for Annex-B byte streams. */
object HevcNal {
    const val TYPE_VPS = 32
    const val TYPE_SPS = 33
    const val TYPE_PPS = 34
    const val TYPE_AUD = 35
    const val TYPE_PREFIX_SEI = 39
    const val TYPE_SUFFIX_SEI = 40

    /** Dolby Vision RPU NAL unit (UNSPEC62). */
    const val TYPE_DOVI_RPU = 62

    /** Dolby Vision enhancement layer NAL unit (UNSPEC63), used by single-track dual-layer profile 7. */
    const val TYPE_DOVI_EL = 63

    fun type(data: ByteArray, nalStart: Int): Int = (data[nalStart].toInt() shr 1) and 0x3F

    fun isVcl(type: Int): Boolean = type in 0..31

    /**
     * Splits an Annex-B buffer into NAL units. Each returned range covers the NAL unit
     * (header included, start code excluded, trailing zero bytes excluded).
     */
    fun split(data: ByteArray, offset: Int, length: Int): List<IntRange> {
        val end = offset + length
        val units = ArrayList<IntRange>(8)
        var nalStart = -1
        var i = offset
        while (i + 2 < end) {
            if (data[i].toInt() == 0 && data[i + 1].toInt() == 0 && data[i + 2].toInt() == 1) {
                if (nalStart >= 0) units.add(trimmed(data, nalStart, i))
                i += 3
                nalStart = i
                continue
            }
            i++
        }
        if (nalStart in offset until end) units.add(trimmed(data, nalStart, end))
        return units.filter { !it.isEmpty() }
    }

    private fun trimmed(data: ByteArray, start: Int, endExclusive: Int): IntRange {
        var e = endExclusive
        while (e > start && data[e - 1].toInt() == 0) e--
        return start until e
    }

    /** Removes emulation prevention bytes (00 00 03 -> 00 00). */
    fun unescape(data: ByteArray, offset: Int, length: Int): ByteArray {
        val out = ByteArray(length)
        var zeros = 0
        var o = 0
        for (i in offset until offset + length) {
            val b = data[i].toInt() and 0xFF
            if (zeros >= 2 && b == 0x03) {
                zeros = 0
                continue
            }
            out[o++] = b.toByte()
            zeros = if (b == 0) zeros + 1 else 0
        }
        return out.copyOf(o)
    }

    /** Inserts emulation prevention bytes so the payload never contains 00 00 0x (x <= 3). */
    fun escape(data: ByteArray): ByteArray {
        val out = java.io.ByteArrayOutputStream(data.size + 8)
        var zeros = 0
        for (byte in data) {
            val b = byte.toInt() and 0xFF
            if (zeros >= 2 && b <= 0x03) {
                out.write(0x03)
                zeros = 0
            }
            out.write(b)
            zeros = if (b == 0) zeros + 1 else 0
        }
        return out.toByteArray()
    }
}

/** CRC-32/MPEG-2 (poly 0x04C11DB7, init 0xFFFFFFFF, MSB first, no final xor). */
internal object Crc32Mpeg2 {
    private val table = IntArray(256) { n ->
        var c = n shl 24
        repeat(8) { c = if (c and 0x80000000.toInt() != 0) (c shl 1) xor 0x04C11DB7 else c shl 1 }
        c
    }

    fun compute(data: ByteArray, offset: Int, length: Int): Int {
        var crc = -1
        for (i in offset until offset + length) {
            crc = (crc shl 8) xor table[((crc ushr 24) xor (data[i].toInt() and 0xFF)) and 0xFF]
        }
        return crc
    }
}
