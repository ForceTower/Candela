package dev.forcetower.candela.dovi

import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.imageio.ImageIO
import kotlin.math.max
import kotlin.math.pow

/**
 * Opt-in checks of the Dolby Vision reconstruction on real decoded frames: directories with
 * frameN.yuv (yuv420p10le 3840x2160) + frameN.rpu (the frame's RPU, from libavcodec's
 * AV_FRAME_DATA_DOVI_RPU_BUFFER).
 *
 * - -Pdovi.p8FrameDir: profile 8.1's base layer is plain HDR10 and its reshaping is the
 *   identity, so the full pipeline (reshape, IPT/YCbCr matrix + offsets, PQ, LMS) must
 *   reproduce a standard BT.2020 decode pixel for pixel. This validates the matrix chain.
 * - -Pdovi.p5FrameDir: profile 5 (IPTPQc2) has no such reference; the test checks the output
 *   range and writes frameN.preview.png (reconstruction) / frameN.naive.png (what a plain HEVC
 *   decoder shows) for visual inspection. (Level 1 "avg" is not usable here: some streams carry
 *   a near-constant value.)
 */
class DoviReshaperTest {
    @Test fun profile8PipelineMatchesStandardHdr10Decode() {
        val dir = System.getProperty("dovi.p8FrameDir").orEmpty()
        assumeTrue("dovi.p8FrameDir not set", dir.isNotEmpty())
        for ((name, params) in frames(dir, 8)) {
            val yuv = load(File(dir, "$name.yuv"))
            val out = FloatArray(3)
            var sumDiff = 0.0
            var maxDiff = 0.0
            var n = 0
            forEachPixel(yuv, step = 3) { y, cb, cr ->
                DoviReshaper.apply(params, y / 1024f, cb / 1024f, cr / 1024f, out)
                val ref = standardPq(y, cb, cr)
                for (c in 0 until 3) {
                    val d = kotlin.math.abs(out[c] - ref[c]).toDouble()
                    sumDiff += d
                    if (d > maxDiff) maxDiff = d
                }
                n++
            }
            val mean = sumDiff / (n * 3)
            println("p8 $name: mean |diff| = %.5f, max |diff| = %.5f (normalized PQ)".format(mean, maxDiff))
            assertTrue("mean difference $mean", mean < 0.002)
            assertTrue("max difference $maxDiff", maxDiff < 0.02)
        }
    }

    @Test fun profile5ReconstructionIsInRange() {
        val dir = System.getProperty("dovi.p5FrameDir").orEmpty()
        assumeTrue("dovi.p5FrameDir not set", dir.isNotEmpty())
        for ((name, params) in frames(dir, 5)) {
            val stats = reconstruct(File(dir, "$name.yuv"), 3840, 2160, params, File(dir, "$name.preview.png"), File(dir, "$name.naive.png"))
            println("p5 $name: mean maxRGB=%.1f, 99.99%% maxRGB=%.1f (12-bit PQ)".format(stats.first * 4095, stats.second * 4095))
            assertTrue(stats.first in 0.0..1.0 && stats.second <= 1.0)
        }
    }

    private fun frames(dir: String, profile: Int): List<Pair<String, DoviReshapeParams>> =
        File(dir).listFiles { f -> f.name.endsWith(".rpu") }.orEmpty().sortedBy { it.name }.map { file ->
            val raw = file.readBytes()
            val rpu = DoviRpuParser(profile).parse(HevcNal.unescape(raw, 0, raw.size))
            file.name.removeSuffix(".rpu") to DoviReshapeParams.from(rpu)!!
        }

    private fun load(file: File) = ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()

    private inline fun forEachPixel(yuv: java.nio.ShortBuffer, step: Int, block: (Int, Int, Int) -> Unit) {
        val w = 3840
        val h = 2160
        val ySize = w * h
        val cw = w / 2
        val cSize = cw * (h / 2)
        for (y in 0 until h step step) for (x in 0 until w step step) {
            val ci = (y / 2) * cw + x / 2
            block(yuv.get(y * w + x).toInt() and 0x3FF, yuv.get(ySize + ci).toInt() and 0x3FF, yuv.get(ySize + cSize + ci).toInt() and 0x3FF)
        }
    }

    /** Standard BT.2020 non-constant-luminance, limited range, 10-bit -> R'G'B' (PQ). */
    private fun standardPq(y: Int, cb: Int, cr: Int): FloatArray {
        val yn = (y - 64) / 876f
        val u = (cb - 512) / 896f
        val v = (cr - 512) / 896f
        return floatArrayOf(
            (yn + 1.4746f * v).coerceIn(0f, 1f),
            (yn - 0.16455f * u - 0.57135f * v).coerceIn(0f, 1f),
            (yn + 1.8814f * u).coerceIn(0f, 1f),
        )
    }

    /** Returns (mean maxRGB, max maxRGB) in normalized PQ, and writes previews. */
    private fun reconstruct(yuv: File, w: Int, h: Int, p: DoviReshapeParams, preview: File, naive: File): Pair<Double, Double> {
        val bytes = ByteBuffer.wrap(yuv.readBytes()).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val ySize = w * h
        val cw = w / 2
        val cSize = cw * (h / 2)
        val scale = 1f / 1024f // code / 2^bl_bit_depth
        var sum = 0.0
        var peak = 0.0
        val out = FloatArray(3)
        val pw = w / 4
        val ph = h / 4
        val img = BufferedImage(pw, ph, BufferedImage.TYPE_INT_RGB)
        val naiveImg = BufferedImage(pw, ph, BufferedImage.TYPE_INT_RGB)
        val maxRgbs = FloatArray(ySize)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val yc = bytes.get(y * w + x).toInt() and 0x3FF
                val ci = (y / 2) * cw + x / 2
                val cb = bytes.get(ySize + ci).toInt() and 0x3FF
                val cr = bytes.get(ySize + cSize + ci).toInt() and 0x3FF
                DoviReshaper.apply(p, yc * scale, cb * scale, cr * scale, out)
                val m = max(out[0], max(out[1], out[2]))
                maxRgbs[y * w + x] = m
                sum += m
                if (m > peak) peak = m.toDouble()
                if (x % 4 == 0 && y % 4 == 0 && x / 4 < pw && y / 4 < ph) {
                    img.setRGB(x / 4, y / 4, toSdr(out))
                    naiveImg.setRGB(x / 4, y / 4, toSdr(standardPq(yc, cb, cr)))
                }
            }
        }
        ImageIO.write(img, "png", preview)
        ImageIO.write(naiveImg, "png", naive)
        // Dolby's max ignores isolated pixels; use the 99.99th percentile as "max".
        maxRgbs.sort()
        val p9999 = maxRgbs[(maxRgbs.size * 0.9999).toInt()].toDouble()
        return sum / ySize to p9999
    }

    /** PQ BT.2020 -> simple SDR sRGB preview (BT.2020 -> BT.709, Reinhard around 203 nits). */
    private fun toSdr(pq: FloatArray): Int {
        val r = Pq.toNits(pq[0].toDouble())
        val g = Pq.toNits(pq[1].toDouble())
        val b = Pq.toNits(pq[2].toDouble())
        val r7 = 1.6605 * r - 0.5876 * g - 0.0728 * b
        val g7 = -0.1246 * r + 1.1329 * g - 0.0083 * b
        val b7 = -0.0182 * r - 0.1006 * g + 1.1187 * b
        fun ch(v: Double): Int {
            val n = max(0.0, v) / 203.0
            val t = n / (1 + n / 4.0)
            return (255 * t.coerceIn(0.0, 1.0).pow(1 / 2.2)).toInt()
        }
        return (ch(r7) shl 16) or (ch(g7) shl 8) or ch(b7)
    }
}
