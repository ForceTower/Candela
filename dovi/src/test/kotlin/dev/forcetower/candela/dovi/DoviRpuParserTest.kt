package dev.forcetower.candela.dovi

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import java.nio.ByteBuffer

/**
 * Validates the Kotlin RPU parser against FFmpeg's reference parser (libavcodec dovi_rpudec),
 * using RPUs extracted from real profile 5, 7 (FEL) and 8.1 streams. The reference files were
 * produced by decoding the same streams with libavcodec and dumping AVDOVIMetadata per frame.
 */
class DoviRpuParserTest {
    @Test fun profile8MatchesFfmpeg() = assertMatchesReference("p8", 8)

    @Test fun profile7FelMatchesFfmpeg() = assertMatchesReference("p7", 7)

    @Test fun profile5MatchesFfmpeg() = assertMatchesReference("p5", 5)

    @Test fun profile7UsesNlq() {
        val rpu = DoviRpuParser(7).parse(rbsp(loadNals("p7").first()))
        assertEquals(false, rpu.header.disableResidualFlag)
        val mapping = assertNotNullAndGet(rpu.mapping)
        assertEquals(0, mapping.nlqMethodIdc)
        assertEquals(3, mapping.nlq.size)
    }

    @Test(expected = DoviParseException::class)
    fun corruptedRpuFailsCrc() {
        val nal = loadNals("p8").first().copyOf()
        nal[nal.size / 2] = (nal[nal.size / 2].toInt() xor 0x10).toByte()
        DoviRpuParser(8).parse(rbsp(nal))
    }

    private fun assertMatchesReference(name: String, profile: Int) {
        val nals = loadNals(name)
        val reference = loadReference(name)
        assertEquals("fixture size", reference.size, nals.size)
        val parser = DoviRpuParser(profile)
        nals.forEachIndexed { index, nal ->
            val rpu = parser.parse(rbsp(nal))
            val expected = reference[index]
            assertEquals("$name[$index]", expected, describe(index, rpu))
        }
    }

    /** Formats a parsed RPU exactly like the reference dumper (doviref/dovi_ref.c). */
    private fun describe(index: Int, rpu: DoviRpu): String {
        val h = rpu.header
        val m = assertNotNullAndGet(rpu.mapping)
        val c = assertNotNullAndGet(rpu.color)
        val c0 = m.curves[0]
        val c1 = m.curves[1]
        val c1Value = if (c1.mappingIdc[0] == ReshapingCurve.MAPPING_MMR) c1.mmrConstant[0] else c1.polyCoef[0][0]
        val sb = StringBuilder()
        sb.append("$index fmt=${h.rpuFormat} denom=${h.coefLog2Denom} bl=${h.blBitDepth} el=${h.elBitDepth} vdr=${h.vdrBitDepth}")
        sb.append(" dr=${if (h.disableResidualFlag) 1 else 0} nlq=${m.nlqMethodIdc}")
        sb.append(" piv=${m.curves[0].numPivots},${m.curves[1].numPivots},${m.curves[2].numPivots}")
        sb.append(" c0p0=${c0.mappingIdc[0]}:${c0.polyCoef[0][0]}:${c0.polyCoef[0][1]}")
        sb.append(" c1p0=${c1.mappingIdc[0]}:$c1Value")
        sb.append(" smin=${c.sourceMinPq} smax=${c.sourceMaxPq} next=${rpu.numExtBlocks}")
        sb.append(rpu.level1?.let { " L1=${it.minPq},${it.maxPq},${it.avgPq}" } ?: " L1=-")
        sb.append(rpu.level2.firstOrNull()?.let { " L2=${it.targetMaxPq}" } ?: " L2=-")
        sb.append(rpu.level6?.let { " L6=${it.maxLuminance},${it.minLuminance},${it.maxCll},${it.maxFall}" } ?: " L6=-")
        return sb.toString()
    }

    private fun <T> assertNotNullAndGet(value: T?): T {
        assertNotNull(value)
        return value!!
    }

    companion object {
        /** Loads length-prefixed RPU NAL units (header included, emulation-prevention bytes intact). */
        fun loadNals(name: String): List<ByteArray> {
            val bytes = DoviRpuParserTest::class.java.getResourceAsStream("/rpu_$name.bin")!!.readBytes()
            val buffer = ByteBuffer.wrap(bytes)
            val nals = ArrayList<ByteArray>()
            while (buffer.remaining() >= 4) {
                val nal = ByteArray(buffer.int)
                buffer.get(nal)
                nals.add(nal)
            }
            return nals
        }

        fun loadReference(name: String): List<String> =
            DoviRpuParserTest::class.java.getResourceAsStream("/rpu_$name.ref.txt")!!
                .bufferedReader().readLines().filter { it.isNotBlank() }

        /** NAL unit -> RBSP after the 2-byte NAL header. */
        fun rbsp(nal: ByteArray): ByteArray = HevcNal.unescape(nal, 2, nal.size - 2)
    }
}
