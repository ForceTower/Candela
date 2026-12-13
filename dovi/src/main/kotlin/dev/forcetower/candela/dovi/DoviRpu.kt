package dev.forcetower.candela.dovi

/** RPU data header (rpu_type 2). Field names follow FFmpeg's AVDOVIRpuDataHeader. */
data class RpuHeader(
    val rpuFormat: Int,
    val vdrRpuProfile: Int,
    val vdrRpuLevel: Int,
    val chromaResamplingExplicitFilterFlag: Boolean,
    val coefDataType: Int,
    val coefLog2Denom: Int,
    val vdrRpuNormalizedIdc: Int,
    val blVideoFullRangeFlag: Boolean,
    val blBitDepth: Int,
    val elBitDepth: Int,
    val vdrBitDepth: Int,
    val spatialResamplingFilterFlag: Boolean,
    val elSpatialResamplingFilterFlag: Boolean,
    val disableResidualFlag: Boolean,
) {
    val useNlq: Boolean get() = (rpuFormat and 0x700) == 0 && !disableResidualFlag

    companion object {
        const val COEF_FIXED = 0
        const val COEF_FLOAT = 1
    }
}

/** Reshaping curve for one component: up to 8 pieces, each polynomial or MMR. */
class ReshapingCurve(
    val numPivots: Int,
    val pivots: IntArray,
    val mappingIdc: IntArray,
    val polyOrder: IntArray,
    /** [piece][coefficient 0..2], fixed point with coefLog2Denom fractional bits. */
    val polyCoef: Array<LongArray>,
    val mmrOrder: IntArray,
    val mmrConstant: LongArray,
    /** [piece][order 0..2][coefficient 0..6], fixed point with coefLog2Denom fractional bits. */
    val mmrCoef: Array<Array<LongArray>>,
) {
    companion object {
        const val MAX_PIECES = 8
        const val MAPPING_POLYNOMIAL = 0
        const val MAPPING_MMR = 1
    }
}

class NlqParams(
    val nlqOffset: Int,
    val vdrInMax: Long,
    val linearDeadzoneSlope: Long,
    val linearDeadzoneThreshold: Long,
)

class DataMapping(
    val vdrRpuId: Int,
    val mappingColorSpace: Int,
    val mappingChromaFormatIdc: Int,
    val curves: List<ReshapingCurve>,
    /** -1 when NLQ is not used, 0 for linear dead zone. */
    val nlqMethodIdc: Int,
    val nlqPivots: IntArray,
    val numXPartitions: Int,
    val numYPartitions: Int,
    val nlq: List<NlqParams>,
)

class ColorMetadata(
    val dmMetadataId: Int,
    val sceneRefreshFlag: Int,
    /** 3x3, row major, scale 1/8192. */
    val yccToRgbMatrix: IntArray,
    val yccToRgbOffset: LongArray,
    val yccToRgbOffsetDenominator: LongArray,
    /** 3x3, row major, scale 1/16384. */
    val rgbToLmsMatrix: IntArray,
    val signalEotf: Int,
    val signalEotfParam0: Int,
    val signalEotfParam1: Int,
    val signalEotfParam2: Long,
    val signalBitDepth: Int,
    val signalColorSpace: Int,
    val signalChromaFormat: Int,
    val signalFullRangeFlag: Int,
    val sourceMinPq: Int,
    val sourceMaxPq: Int,
    val sourceDiagonal: Int,
)

/** Display management level 1: per-shot min / max / average of maxRGB, 12-bit PQ codes. */
data class DmLevel1(val minPq: Int, val maxPq: Int, val avgPq: Int)

/** Display management level 2: trims for a target display. */
data class DmLevel2(
    val targetMaxPq: Int,
    val trimSlope: Int,
    val trimOffset: Int,
    val trimPower: Int,
    val trimChromaWeight: Int,
    val trimSaturationGain: Int,
    val msWeight: Int,
)

/** Display management level 6: static HDR10 fallback metadata (nits). */
data class DmLevel6(val maxLuminance: Int, val minLuminance: Int, val maxCll: Int, val maxFall: Int)

/** One parsed RPU. [color] is null when the RPU carried no display management payload. */
class DoviRpu(
    val header: RpuHeader,
    val mapping: DataMapping?,
    val color: ColorMetadata?,
    val level1: DmLevel1?,
    val level2: List<DmLevel2>,
    val level6: DmLevel6?,
    val numExtBlocks: Int,
)

class DoviParseException(message: String) : RuntimeException(message)
