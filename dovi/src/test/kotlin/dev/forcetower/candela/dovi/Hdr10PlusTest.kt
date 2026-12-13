package dev.forcetower.candela.dovi

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class Hdr10PlusTest {
    @Test fun pqRoundTrip() {
        for (nits in listOf(0.005, 0.1, 1.0, 100.0, 203.0, 1000.0, 4000.0, 10000.0)) {
            val back = Pq.toNits(Pq.fromNits(nits))
            assertTrue("$nits -> $back", abs(back - nits) / nits < 1e-6)
        }
        // Well-known anchors: PQ 0.5081 ~ 100 nits, 12-bit code 3079 ~ 1000 nits.
        assertEquals(100.0, Pq.toNits(0.508078), 0.05)
        assertEquals(1000.0, Pq.code12ToNits(3079), 5.0)
    }

    @Test fun encodesT35ThatDecodesBack() {
        val meta = Hdr10PlusMetadata(
            targetedSystemDisplayMaximumLuminance = 0,
            maxScl = intArrayOf(10000, 9000, 8000),
            averageMaxRgb = 1234,
            distributionPercentages = Hdr10PlusMetadata.STANDARD_PERCENTAGES,
            distributionValues = intArrayOf(1, 10, 50, 100, 500, 1000, 3000, 5000, 9000),
        )
        val decoded = decodeT35(meta.encodeT35())
        assertEquals(meta, decoded)
    }

    @Test fun seiNalIsWellFormed() {
        val meta = DoviHdr10PlusMapper.map(DmLevel1(minPq = 2, maxPq = 2242, avgPq = 1369))
        val nal = meta.toHevcPrefixSeiNal()
        assertEquals(HevcNal.TYPE_PREFIX_SEI, HevcNal.type(nal, 0))
        assertEquals(1, nal[1].toInt())
        val rbsp = HevcNal.unescape(nal, 2, nal.size - 2)
        assertEquals(4, rbsp[0].toInt()) // user_data_registered_itu_t_t35
        val payloadSize = rbsp[1].toInt() and 0xFF
        assertEquals(0x80, rbsp[2 + payloadSize].toInt() and 0xFF)
        assertTrue(Hdr10PlusMetadata.containsHdr10Plus(rbsp))
        assertEquals(meta, decodeT35(rbsp.copyOfRange(2, 2 + payloadSize)))
        // No forbidden start code emulation inside the NAL.
        for (i in 0 until nal.size - 2) {
            assertTrue(!(nal[i].toInt() == 0 && nal[i + 1].toInt() == 0 && (nal[i + 2].toInt() and 0xFF) <= 2))
        }
    }

    @Test fun mapperProducesMonotonicProfileA() {
        val meta = DoviHdr10PlusMapper.map(DmLevel1(minPq = 2, maxPq = 2858, avgPq = 1251))
        assertEquals(0, meta.targetedSystemDisplayMaximumLuminance)
        assertEquals(false, meta.toneMappingFlag)
        assertArrayEquals(Hdr10PlusMetadata.STANDARD_PERCENTAGES, meta.distributionPercentages)
        val v = meta.distributionValues
        for (i in 1 until v.size) assertTrue("percentiles must not decrease", v[i] >= v[i - 1])
        assertTrue(v.last() <= meta.maxScl[0])
        // Units are 0.1 nit: 12-bit PQ 2858 is ~600 nits, average 1251 is ~14 nits.
        assertEquals(Pq.code12ToNits(2858) * 10, meta.maxScl[0].toDouble(), 1.0)
        assertEquals(Pq.code12ToNits(1251) * 10, meta.averageMaxRgb.toDouble(), 1.0)
        assertTrue(meta.maxScl[0] in 5000..7000)
    }

    @Test fun escapeAndUnescapeRoundTrip() {
        val raw = byteArrayOf(0, 0, 0, 0, 0, 1, 0, 0, 2, 0, 0, 3, 5, 0, 0)
        val escaped = HevcNal.escape(raw)
        assertArrayEquals(raw, HevcNal.unescape(escaped, 0, escaped.size))
    }

    /** Minimal ST 2094-40 decoder for the subset we emit. */
    private fun decodeT35(bytes: ByteArray): Hdr10PlusMetadata {
        val r = BitReader(bytes)
        assertEquals(0xB5, r.readInt(8))
        assertEquals(0x003C, r.readInt(16))
        assertEquals(0x0001, r.readInt(16))
        assertEquals(4, r.readInt(8))
        assertEquals(1, r.readInt(8))
        assertEquals(1, r.readInt(2))
        val target = r.readInt(27)
        assertEquals(0, r.readBit())
        val maxScl = IntArray(3) { r.readInt(17) }
        val avg = r.readInt(17)
        val count = r.readInt(4)
        val pct = IntArray(count)
        val vals = IntArray(count)
        for (i in 0 until count) {
            pct[i] = r.readInt(7)
            vals[i] = r.readInt(17)
        }
        val fraction = r.readInt(10)
        assertEquals(0, r.readBit())
        val toneMapping = r.readFlag()
        var kx = 0
        var ky = 0
        var anchors: IntArray? = null
        if (toneMapping) {
            kx = r.readInt(12)
            ky = r.readInt(12)
            anchors = IntArray(r.readInt(4)) { r.readInt(10) }
        }
        assertEquals(0, r.readBit())
        return Hdr10PlusMetadata(target, maxScl, avg, pct, vals, fraction, kx, ky, anchors)
    }
}
