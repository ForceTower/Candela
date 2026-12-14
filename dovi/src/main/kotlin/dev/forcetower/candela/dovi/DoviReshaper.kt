package dev.forcetower.candela.dovi

import kotlin.math.max

/**
 * Dolby Vision base layer reconstruction for profiles without a backward compatible base layer
 * (profile 5, IPTPQc2): reshape the base layer with the RPU's per-component curves, convert
 * IPT -> LMS' (nonlinear matrix), PQ -> linear, LMS -> BT.2020 RGB, back to PQ.
 *
 * Follows libplacebo (pl_shader_dovi_reshape / pl_shader_decode_color for
 * PL_COLOR_SYSTEM_DOLBYVISION), which mpv uses. This CPU version is the reference for the GPU
 * shader and is used by tests.
 */
class DoviReshapeParams(
    /** Per component: normalized pivots (code / 2^bl_bit_depth). */
    val pivots: Array<FloatArray>,
    /** Per component, per piece: 0 = polynomial, 1 = MMR. */
    val method: Array<IntArray>,
    /** Per component, per piece: polynomial coefficients c0..c2. */
    val polyCoef: Array<Array<FloatArray>>,
    /** Per component, per piece: MMR order (1..3). */
    val mmrOrder: Array<IntArray>,
    val mmrConstant: Array<FloatArray>,
    /** Per component, per piece, per order: 7 MMR coefficients. */
    val mmrCoef: Array<Array<Array<FloatArray>>>,
    /** IPT -> LMS' matrix, row major. */
    val nonlinear: FloatArray,
    val nonlinearOffset: FloatArray,
    /** Linear LMS -> BT.2020 RGB, row major (fixed HPE inverse x the RPU's matrix). */
    val lmsToRgb: FloatArray,
    /** Mastering display peak (12-bit PQ), for static HDR10 metadata. */
    val sourceMaxPq: Int = 0,
    /** Level 6 MaxCLL / MaxFALL in nits (0 when absent). */
    val maxCll: Int = 0,
    val maxFall: Int = 0,
) {
    /** Whether [other] reconstructs pixels exactly as this does (frames of one shot usually do). */
    fun sameReshaping(other: DoviReshapeParams): Boolean =
        this === other || (
            pivots.contentDeepEquals(other.pivots) &&
                method.contentDeepEquals(other.method) &&
                polyCoef.contentDeepEquals(other.polyCoef) &&
                mmrOrder.contentDeepEquals(other.mmrOrder) &&
                mmrConstant.contentDeepEquals(other.mmrConstant) &&
                mmrCoef.contentDeepEquals(other.mmrCoef) &&
                nonlinear.contentEquals(other.nonlinear) &&
                nonlinearOffset.contentEquals(other.nonlinearOffset) &&
                lmsToRgb.contentEquals(other.lmsToRgb) &&
                sourceMaxPq == other.sourceMaxPq &&
                maxCll == other.maxCll &&
                maxFall == other.maxFall
            )

    companion object {
        /** Inverse of the BT.2020-referred Hunt-Pointer-Estevez LMS matrix Dolby Vision outputs. */
        private val DOVI_LMS2RGB = floatArrayOf(
            3.064396767855625f, -2.165961226711146f, 0.1015574148869036f,
            -0.65613130540261551f, 1.7855694129834121f, -0.12943951030147041f,
            0.017360633500538487f, -0.047244531564539943f, 1.0298894699757705f,
        )

        fun from(rpu: DoviRpu): DoviReshapeParams? {
            val mapping = rpu.mapping ?: return null
            val color = rpu.color ?: return null
            val pivotScale = 1f / (1 shl rpu.header.blBitDepth)
            val coefScale = 1.0 / (1L shl rpu.header.coefLog2Denom)
            val curves = mapping.curves
            val linear = FloatArray(9) { color.rgbToLmsMatrix[it] / 16384f }
            return DoviReshapeParams(
                pivots = Array(3) { c -> FloatArray(curves[c].numPivots) { curves[c].pivots[it] * pivotScale } },
                method = Array(3) { c -> curves[c].mappingIdc.copyOf() },
                polyCoef = Array(3) { c ->
                    Array(curves[c].numPivots - 1) { i ->
                        FloatArray(3) { k -> if (k <= curves[c].polyOrder[i]) (curves[c].polyCoef[i][k] * coefScale).toFloat() else 0f }
                    }
                },
                mmrOrder = Array(3) { c -> curves[c].mmrOrder.copyOf() },
                mmrConstant = Array(3) { c -> FloatArray(curves[c].numPivots - 1) { i -> (curves[c].mmrConstant[i] * coefScale).toFloat() } },
                mmrCoef = Array(3) { c ->
                    Array(curves[c].numPivots - 1) { i ->
                        Array(3) { j -> FloatArray(7) { k -> (curves[c].mmrCoef[i][j][k] * coefScale).toFloat() } }
                    }
                },
                nonlinear = FloatArray(9) { color.yccToRgbMatrix[it] / 8192f },
                nonlinearOffset = FloatArray(3) { (color.yccToRgbOffset[it].toDouble() / color.yccToRgbOffsetDenominator[it]).toFloat() },
                lmsToRgb = multiply(DOVI_LMS2RGB, linear),
                sourceMaxPq = color.sourceMaxPq,
                maxCll = rpu.level6?.maxCll ?: 0,
                maxFall = rpu.level6?.maxFall ?: 0,
            )
        }

        private fun multiply(a: FloatArray, b: FloatArray) = FloatArray(9) { idx ->
            val r = idx / 3
            val c = idx % 3
            a[r * 3] * b[c] + a[r * 3 + 1] * b[3 + c] + a[r * 3 + 2] * b[6 + c]
        }
    }
}

object DoviReshaper {
    /**
     * Reconstructs one pixel. Inputs are base layer code values divided by 2^bl_bit_depth;
     * the result is PQ-encoded BT.2020 RGB in [0, 1].
     */
    fun apply(p: DoviReshapeParams, y: Float, cb: Float, cr: Float, out: FloatArray = FloatArray(3)): FloatArray {
        val input = floatArrayOf(y, cb, cr)
        // Clamp every component to its own pivot range (also for what MMR reads).
        val sig = FloatArray(3) { c ->
            val pv = p.pivots[c]
            input[c].coerceIn(pv.first(), pv.last())
        }
        val composed = FloatArray(3)
        for (c in 0 until 3) {
            val pv = p.pivots[c]
            val s0 = sig[c]
            var piece = 0
            for (i in 1 until pv.size - 1) if (s0 >= pv[i]) piece = i
            val s = if (p.method[c][piece] == ReshapingCurve.MAPPING_POLYNOMIAL) {
                val k = p.polyCoef[c][piece]
                (k[2] * s0 + k[1]) * s0 + k[0]
            } else {
                mmr(p, c, piece, sig)
            }
            composed[c] = s.coerceIn(0f, 1f)
        }
        // IPT -> LMS' (PQ domain), offsets in units of the composed signal.
        val n = p.nonlinear
        val o = p.nonlinearOffset
        val d0 = composed[0] - o[0]
        val d1 = composed[1] - o[1]
        val d2 = composed[2] - o[2]
        val l = n[0] * d0 + n[1] * d1 + n[2] * d2
        val m = n[3] * d0 + n[4] * d1 + n[5] * d2
        val sv = n[6] * d0 + n[7] * d1 + n[8] * d2
        // PQ -> linear, LMS -> RGB, linear -> PQ.
        val ll = Pq.toNits(l.toDouble()).toFloat()
        val lm = Pq.toNits(m.toDouble()).toFloat()
        val ls = Pq.toNits(sv.toDouble()).toFloat()
        val t = p.lmsToRgb
        out[0] = Pq.fromNits(max(0f, t[0] * ll + t[1] * lm + t[2] * ls).toDouble()).toFloat()
        out[1] = Pq.fromNits(max(0f, t[3] * ll + t[4] * lm + t[5] * ls).toDouble()).toFloat()
        out[2] = Pq.fromNits(max(0f, t[6] * ll + t[7] * lm + t[8] * ls).toDouble()).toFloat()
        return out
    }

    private fun mmr(p: DoviReshapeParams, c: Int, piece: Int, sig: FloatArray): Float {
        val x = sig[0]
        val y = sig[1]
        val z = sig[2]
        val sx = floatArrayOf(x * y, x * z, y * z, x * y * z)
        var s = p.mmrConstant[c][piece]
        val order = p.mmrOrder[c][piece]
        for (j in 0 until order) {
            val k = p.mmrCoef[c][piece][j]
            val e = j + 1
            s += k[0] * pow(x, e) + k[1] * pow(y, e) + k[2] * pow(z, e)
            s += k[3] * pow(sx[0], e) + k[4] * pow(sx[1], e) + k[5] * pow(sx[2], e) + k[6] * pow(sx[3], e)
        }
        return s
    }

    private fun pow(v: Float, e: Int): Float = when (e) {
        1 -> v
        2 -> v * v
        else -> v * v * v
    }
}
