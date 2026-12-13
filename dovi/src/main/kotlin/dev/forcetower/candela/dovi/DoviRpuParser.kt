package dev.forcetower.candela.dovi

/**
 * Parser for Dolby Vision RPUs carried in HEVC NAL units of type 62.
 *
 * This is a port of FFmpeg's libavcodec/dovi_rpudec.c (rpu_type 2 only). The parser is stateful:
 * RPUs may omit the sequence header or reuse a previous mapping, so one instance must be used per
 * video track, fed in decode order.
 *
 * @param dvProfile Dolby Vision profile from the container configuration record (dvcC/dvvC).
 */
class DoviRpuParser(private val dvProfile: Int) {
    private var header: RpuHeader? = null
    private val mappings = arrayOfNulls<DataMapping>(MAX_DM_ID + 1)
    private val colors = arrayOfNulls<ColorMetadata>(MAX_DM_ID + 1)

    /**
     * Parses an RPU from the RBSP of a type-62 NAL unit, starting right after the 2-byte NAL
     * header (the first byte must be the 0x19 RPU prefix).
     */
    fun parse(rbsp: ByteArray, offset: Int = 0, length: Int = rbsp.size - offset, checkCrc: Boolean = true): DoviRpu {
        if (length < 6) throw DoviParseException("RPU too short")
        var start = offset
        var end = offset + length
        if (rbsp[start].toInt() and 0xFF != 0x19) throw DoviParseException("Missing RPU NAL prefix")
        start++
        while (end > start && rbsp[end - 1].toInt() == 0) end--
        if (end <= start || rbsp[end - 1].toInt() and 0xFF != 0x80) throw DoviParseException("Missing RPU terminator")
        if (checkCrc && Crc32Mpeg2.compute(rbsp, start, end - start - 1) != 0) {
            throw DoviParseException("RPU CRC mismatch")
        }

        val r = BitReader(rbsp, start, end - start)

        val rpuType = r.readInt(6)
        if (rpuType != 2) throw DoviParseException("Unsupported rpu_type $rpuType")
        val rpuFormat = r.readInt(11)
        val vdrRpuProfile = r.readInt(4)
        val vdrRpuLevel = r.readInt(4)

        val vdrSeqInfoPresent = r.readFlag()
        val hdr: RpuHeader
        if (vdrSeqInfoPresent) {
            val chromaResamplingExplicitFilterFlag = r.readFlag()
            val coefDataType = r.readInt(2)
            validate(coefDataType, RpuHeader.COEF_FIXED, RpuHeader.COEF_FLOAT, "coef_data_type")
            val coefLog2Denom = if (coefDataType == RpuHeader.COEF_FIXED) {
                r.readUe().toInt().also { validate(it, 13, 32, "coef_log2_denom") }
            } else {
                32
            }
            val vdrRpuNormalizedIdc = r.readInt(2)
            val blVideoFullRange = r.readFlag()
            var blBitDepth = header?.blBitDepth ?: 10
            var elBitDepth = header?.elBitDepth ?: 10
            var vdrBitDepth = header?.vdrBitDepth ?: 12
            var spatialResampling = header?.spatialResamplingFilterFlag ?: false
            var elSpatialResampling = header?.elSpatialResamplingFilterFlag ?: false
            var disableResidual = header?.disableResidualFlag ?: true
            if ((rpuFormat and 0x700) == 0) {
                val blMinus8 = r.readUe().toInt()
                val elMinus8 = r.readUe().toInt()
                val vdrMinus8 = r.readUe().toInt()
                validate(blMinus8, 0, 8, "bl_bit_depth_minus8")
                validate(elMinus8, 0, 8, "el_bit_depth_minus8")
                validate(vdrMinus8, 0, 8, "vdr_bit_depth_minus8")
                blBitDepth = blMinus8 + 8
                elBitDepth = elMinus8 + 8
                vdrBitDepth = vdrMinus8 + 8
                spatialResampling = r.readFlag()
                r.skip(3)
                elSpatialResampling = r.readFlag()
                disableResidual = r.readFlag()
            }
            hdr = RpuHeader(
                rpuFormat = rpuFormat,
                vdrRpuProfile = vdrRpuProfile,
                vdrRpuLevel = vdrRpuLevel,
                chromaResamplingExplicitFilterFlag = chromaResamplingExplicitFilterFlag,
                coefDataType = coefDataType,
                coefLog2Denom = coefLog2Denom,
                vdrRpuNormalizedIdc = vdrRpuNormalizedIdc,
                blVideoFullRangeFlag = blVideoFullRange,
                blBitDepth = blBitDepth,
                elBitDepth = elBitDepth,
                vdrBitDepth = vdrBitDepth,
                spatialResamplingFilterFlag = spatialResampling,
                elSpatialResamplingFilterFlag = elSpatialResampling,
                disableResidualFlag = disableResidual,
            )
            header = hdr
        } else {
            hdr = header?.copy(rpuFormat = rpuFormat, vdrRpuProfile = vdrRpuProfile, vdrRpuLevel = vdrRpuLevel)
                ?: throw DoviParseException("RPU without sequence header and no previous header")
        }

        val vdrDmMetadataPresent = r.readFlag()
        val usePrevVdrRpu = r.readFlag()
        val useNlq = hdr.useNlq
        if (dvProfile == 5 && useNlq) throw DoviParseException("Profile 5 RPU cannot use NLQ")

        val mapping: DataMapping?
        if (usePrevVdrRpu) {
            val prevId = r.readUe().toInt()
            validate(prevId, 0, MAX_DM_ID, "prev_vdr_rpu_id")
            mapping = mappings[prevId] ?: mappings[0]
        } else {
            mapping = parseMapping(r, hdr, useNlq)
            mappings[mapping.vdrRpuId] = mapping
        }

        var color: ColorMetadata? = null
        var level1: DmLevel1? = null
        var level6: DmLevel6? = null
        val level2 = ArrayList<DmLevel2>(2)
        var numExtBlocks = 0
        if (vdrDmMetadataPresent) {
            val affectedDmId = r.readUe().toInt()
            val currentDmId = r.readUe().toInt()
            validate(affectedDmId, 0, MAX_DM_ID, "affected_dm_metadata_id")
            validate(currentDmId, 0, MAX_DM_ID, "current_dm_metadata_id")
            val sceneRefreshFlag = r.readUe().toInt()
            val yccToRgb = IntArray(9) { r.readSigned(16) }
            val offsets = LongArray(3)
            val offsetDenoms = LongArray(3)
            for (i in 0 until 3) {
                var denom = if (dvProfile == 4) 1L shl 30 else 1L shl 28
                var value = r.readBits(32)
                if (value > Int.MAX_VALUE) {
                    value = value shr 1
                    denom = denom shr 1
                }
                offsets[i] = value
                offsetDenoms[i] = denom
            }
            val rgbToLms = IntArray(9) { r.readSigned(16) }
            val signalEotf = r.readInt(16)
            val signalEotfParam0 = r.readInt(16)
            val signalEotfParam1 = r.readInt(16)
            val signalEotfParam2 = r.readBits(32)
            val signalBitDepth = r.readInt(5)
            validate(signalBitDepth, 8, 16, "signal_bit_depth")
            val signalColorSpace = r.readInt(2)
            val signalChromaFormat = r.readInt(2)
            val signalFullRange = r.readInt(2)
            val sourceMinPq = r.readInt(12)
            val sourceMaxPq = r.readInt(12)
            val sourceDiagonal = r.readInt(10)
            val parsed = ColorMetadata(
                dmMetadataId = affectedDmId,
                sceneRefreshFlag = sceneRefreshFlag,
                yccToRgbMatrix = yccToRgb,
                yccToRgbOffset = offsets,
                yccToRgbOffsetDenominator = offsetDenoms,
                rgbToLmsMatrix = rgbToLms,
                signalEotf = signalEotf,
                signalEotfParam0 = signalEotfParam0,
                signalEotfParam1 = signalEotfParam1,
                signalEotfParam2 = signalEotfParam2,
                signalBitDepth = signalBitDepth,
                signalColorSpace = signalColorSpace,
                signalChromaFormat = signalChromaFormat,
                signalFullRangeFlag = signalFullRange,
                sourceMinPq = sourceMinPq,
                sourceMaxPq = sourceMaxPq,
                sourceDiagonal = sourceDiagonal,
            )
            colors[affectedDmId] = parsed
            color = colors[currentDmId] ?: parsed

            // Content mapping v2.9 extension blocks.
            val v29Count = r.readUe().toInt()
            r.byteAlign()
            repeat(v29Count) {
                when (val block = parseExtBlock(r)) {
                    is DmLevel1 -> level1 = block
                    is DmLevel2 -> level2.add(block)
                    is DmLevel6 -> level6 = block
                }
            }
            numExtBlocks += v29Count
            // Content mapping v4.0 extension blocks (more than CRC32 + terminator + padding left).
            if (r.bitsLeft > 48) {
                val v40Count = r.readUe().toInt()
                r.byteAlign()
                repeat(v40Count) { parseExtBlock(r) }
                numExtBlocks += v40Count
            }
        }

        return DoviRpu(hdr, mapping, color, level1, level2, level6, numExtBlocks)
    }

    private fun parseMapping(r: BitReader, hdr: RpuHeader, useNlq: Boolean): DataMapping {
        val vdrRpuId = r.readUe().toInt()
        validate(vdrRpuId, 0, MAX_DM_ID, "vdr_rpu_id")
        val mappingColorSpace = r.readUe().toInt()
        val mappingChromaFormatIdc = r.readUe().toInt()

        val numPivots = IntArray(3)
        val pivots = Array(3) { IntArray(ReshapingCurve.MAX_PIECES + 1) }
        for (c in 0 until 3) {
            val numPivotsMinus2 = r.readUe().toInt()
            validate(numPivotsMinus2, 0, ReshapingCurve.MAX_PIECES - 1, "num_pivots_minus2")
            numPivots[c] = numPivotsMinus2 + 2
            var pivot = 0
            for (i in 0 until numPivots[c]) {
                pivot += r.readInt(hdr.blBitDepth)
                pivots[c][i] = pivot.coerceIn(0, 0xFFFF)
            }
        }

        var nlqMethodIdc = -1
        val nlqPivots = IntArray(2)
        if (useNlq) {
            nlqMethodIdc = r.readInt(3)
            var nlqPivot = 0
            for (i in 0 until 2) {
                nlqPivot += r.readInt(hdr.blBitDepth)
                nlqPivots[i] = nlqPivot.coerceIn(0, 0xFFFF)
            }
            validate(nlqMethodIdc, 0, 0, "nlq_method_idc")
        }

        val numXPartitions = (r.readUe() + 1).toInt()
        val numYPartitions = (r.readUe() + 1).toInt()
        if (numXPartitions != 1 || numYPartitions != 1) {
            throw DoviParseException("Unsupported RPU partitioning ${numXPartitions}x$numYPartitions")
        }

        val curves = ArrayList<ReshapingCurve>(3)
        for (c in 0 until 3) {
            val pieces = numPivots[c] - 1
            val mappingIdc = IntArray(pieces)
            val polyOrder = IntArray(pieces)
            val polyCoef = Array(pieces) { LongArray(3) }
            val mmrOrder = IntArray(pieces)
            val mmrConstant = LongArray(pieces)
            val mmrCoef = Array(pieces) { Array(3) { LongArray(7) } }
            for (i in 0 until pieces) {
                val idc = r.readUe().toInt()
                validate(idc, 0, 1, "mapping_idc")
                mappingIdc[i] = idc
                if (idc == ReshapingCurve.MAPPING_POLYNOMIAL) {
                    val orderMinus1 = r.readUe().toInt()
                    validate(orderMinus1, 0, 1, "poly_order_minus1")
                    polyOrder[i] = orderMinus1 + 1
                    if (orderMinus1 == 0 && r.readFlag()) {
                        throw DoviParseException("Unsupported linear interpolation mapping")
                    }
                    for (k in 0..polyOrder[i]) polyCoef[i][k] = readSeCoef(r, hdr)
                } else {
                    val orderMinus1 = r.readInt(2)
                    validate(orderMinus1, 0, 2, "mmr_order_minus1")
                    mmrOrder[i] = orderMinus1 + 1
                    mmrConstant[i] = readSeCoef(r, hdr)
                    for (j in 0 until mmrOrder[i]) {
                        for (k in 0 until 7) mmrCoef[i][j][k] = readSeCoef(r, hdr)
                    }
                }
            }
            curves.add(
                ReshapingCurve(
                    numPivots = numPivots[c],
                    pivots = pivots[c].copyOf(numPivots[c]),
                    mappingIdc = mappingIdc,
                    polyOrder = polyOrder,
                    polyCoef = polyCoef,
                    mmrOrder = mmrOrder,
                    mmrConstant = mmrConstant,
                    mmrCoef = mmrCoef,
                ),
            )
        }

        val nlq = ArrayList<NlqParams>(3)
        if (useNlq) {
            for (c in 0 until 3) {
                val nlqOffset = r.readInt(hdr.elBitDepth)
                val vdrInMax = readUeCoef(r, hdr)
                val slope = readUeCoef(r, hdr)
                val threshold = readUeCoef(r, hdr)
                nlq.add(NlqParams(nlqOffset, vdrInMax, slope, threshold))
            }
        }

        return DataMapping(
            vdrRpuId = vdrRpuId,
            mappingColorSpace = mappingColorSpace,
            mappingChromaFormatIdc = mappingChromaFormatIdc,
            curves = curves,
            nlqMethodIdc = nlqMethodIdc,
            nlqPivots = nlqPivots,
            numXPartitions = numXPartitions,
            numYPartitions = numYPartitions,
            nlq = nlq,
        )
    }

    private fun parseExtBlock(r: BitReader): Any? {
        val lengthBytes = r.readUe()
        val level = r.readInt(8)
        val startPosition = r.position
        val block: Any? = when (level) {
            1 -> DmLevel1(minPq = r.readInt(12), maxPq = r.readInt(12), avgPq = r.readInt(12))
            2 -> DmLevel2(
                targetMaxPq = r.readInt(12),
                trimSlope = r.readInt(12),
                trimOffset = r.readInt(12),
                trimPower = r.readInt(12),
                trimChromaWeight = r.readInt(12),
                trimSaturationGain = r.readInt(12),
                msWeight = r.readInt(13) - 8192,
            )
            6 -> DmLevel6(
                maxLuminance = r.readInt(16),
                minLuminance = r.readInt(16),
                maxCll = r.readInt(16),
                maxFall = r.readInt(16),
            )
            else -> null
        }
        val parsedBits = r.position - startPosition
        if (parsedBits > lengthBytes * 8) throw DoviParseException("Extension block $level overflow")
        r.skip(lengthBytes * 8 - parsedBits)
        return block
    }

    private fun readUeCoef(r: BitReader, hdr: RpuHeader): Long = when (hdr.coefDataType) {
        RpuHeader.COEF_FIXED -> {
            val integer = r.readUe()
            val fraction = r.readBits(hdr.coefLog2Denom)
            (integer shl hdr.coefLog2Denom) or fraction
        }
        else -> (Float.fromBits(r.readBits(32).toInt()) * (1L shl hdr.coefLog2Denom).toFloat()).toLong()
    }

    private fun readSeCoef(r: BitReader, hdr: RpuHeader): Long = when (hdr.coefDataType) {
        RpuHeader.COEF_FIXED -> {
            val integer = r.readSe()
            val fraction = r.readBits(hdr.coefLog2Denom)
            (integer shl hdr.coefLog2Denom) or fraction
        }
        else -> (Float.fromBits(r.readBits(32).toInt()) * (1L shl hdr.coefLog2Denom).toFloat()).toLong()
    }

    private fun validate(value: Int, min: Int, max: Int, name: String) {
        if (value < min || value > max) throw DoviParseException("$name out of range: $value")
    }

    companion object {
        const val MAX_DM_ID = 15
    }
}
