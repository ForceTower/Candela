package dev.forcetower.candela.dovi

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class DoviAccessUnitConverterTest {
    private val aud = byteArrayOf(0x46, 0x01, 0x50)
    private val sliceIdr = byteArrayOf(0x26, 0x01, 0xAF.toByte(), 0x10, 0x20)
    private val elNal = byteArrayOf(0x7E, 0x01, 0x11, 0x22, 0x33)

    @Test fun stripsDolbyVisionAndInsertsHdr10PlusBeforeFirstSlice() {
        val rpu = DoviRpuParserTest.loadNals("p7").first()
        val au = annexB(aud, sliceIdr, elNal, rpu)
        val converter = DoviAccessUnitConverter(7)

        val out = converter.convert(au)
        val types = HevcNal.split(out, 0, out.size).map { HevcNal.type(out, it.first) }

        assertEquals(listOf(HevcNal.TYPE_AUD, HevcNal.TYPE_PREFIX_SEI, 19), types)
        assertEquals(1L, converter.stats.rpusParsed.get())
        assertEquals(1L, converter.stats.hdr10PlusInjected.get())
        assertEquals(1L, converter.stats.enhancementLayerNalsDropped.get())
        assertEquals(DmLevel1(12, 2104, 819), converter.stats.lastLevel1)
    }

    @Test fun baseLayerModeOnlyStrips() {
        val rpu = DoviRpuParserTest.loadNals("p8").first()
        val converter = DoviAccessUnitConverter(8, DoviAccessUnitConverter.Mode.HDR10_BASE_LAYER)
        val out = converter.convert(annexB(aud, sliceIdr, rpu))
        val types = HevcNal.split(out, 0, out.size).map { HevcNal.type(out, it.first) }
        assertEquals(listOf(HevcNal.TYPE_AUD, 19), types)
    }

    @Test fun keepsNativeHdr10Plus() {
        val rpu = DoviRpuParserTest.loadNals("p8").first()
        val nativeSei = DoviHdr10PlusMapper.map(DmLevel1(0, 3000, 1500)).toHevcPrefixSeiNal()
        val converter = DoviAccessUnitConverter(8)
        val out = converter.convert(annexB(aud, nativeSei, sliceIdr, rpu))
        val types = HevcNal.split(out, 0, out.size).map { HevcNal.type(out, it.first) }
        assertEquals(listOf(HevcNal.TYPE_AUD, HevcNal.TYPE_PREFIX_SEI, 19), types)
        assertEquals(0L, converter.stats.hdr10PlusInjected.get())
        assertEquals(1L, converter.stats.nativeHdr10PlusUnits.get())
    }

    @Test fun corruptRpuKeepsPlaying() {
        val rpu = DoviRpuParserTest.loadNals("p8").first().copyOf()
        rpu[rpu.size - 8] = (rpu[rpu.size - 8].toInt() xor 0xFF).toByte()
        val converter = DoviAccessUnitConverter(8)
        val out = converter.convert(annexB(aud, sliceIdr, rpu))
        assertEquals(1L, converter.stats.rpuErrors.get())
        assertTrue(out.isNotEmpty())
    }

    /**
     * End-to-end conversion of real Annex-B samples (opt-in: -Pdovi.sampleDir=/path). Writes
     * <name>.hdr10plus.hevc next to each input so the result can be inspected with ffprobe.
     */
    @Test fun convertsSampleFiles() {
        val dir = System.getProperty("dovi.sampleDir").orEmpty()
        assumeTrue("dovi.sampleDir not set", dir.isNotEmpty())
        for ((name, profile) in listOf("p8" to 8, "p7" to 7)) {
            val input = File(dir, "$name.hevc")
            if (!input.exists()) continue
            val data = input.readBytes()
            val converter = DoviAccessUnitConverter(profile)
            File(dir, "$name.hdr10plus.hevc").outputStream().use { os ->
                for (au in splitAccessUnits(data)) os.write(converter.convert(data, au.first, au.last - au.first + 1))
            }
            val s = converter.stats
            println("$name: AUs=${s.accessUnits} rpus=${s.rpusParsed} errors=${s.rpuErrors} hdr10+=${s.hdr10PlusInjected} elDropped=${s.enhancementLayerNalsDropped} lastL1=${s.lastLevel1}")
            assertEquals(0L, s.rpuErrors.get())
            assertEquals(s.accessUnits.get(), s.hdr10PlusInjected.get())
        }
    }

    private fun annexB(vararg nals: ByteArray): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        for (nal in nals) {
            out.write(byteArrayOf(0, 0, 0, 1))
            out.write(nal)
        }
        return out.toByteArray()
    }

    /** Splits an Annex-B elementary stream into access units at access unit delimiters. */
    private fun splitAccessUnits(data: ByteArray): List<IntRange> {
        val nals = HevcNal.split(data, 0, data.size)
        val starts = nals.filter { HevcNal.type(data, it.first) == HevcNal.TYPE_AUD }.map { it.first - 4 }
        return starts.mapIndexed { i, s -> s until (if (i + 1 < starts.size) starts[i + 1] else data.size) }
    }
}
