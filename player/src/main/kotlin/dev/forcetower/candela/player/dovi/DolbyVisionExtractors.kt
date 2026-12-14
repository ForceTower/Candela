package dev.forcetower.candela.player.dovi

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.ColorInfo
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.CodecSpecificDataUtil
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.container.NalUnitUtil
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SniffFailure
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.text.SubtitleParser
import dev.forcetower.candela.dovi.DoviAccessUnitConverter
import dev.forcetower.candela.dovi.DoviReshapeParams
import dev.forcetower.candela.dovi.HevcNal
import java.io.EOFException

/**
 * Wraps an [ExtractorsFactory] so that Dolby Vision video tracks with an HDR10 base layer are
 * rewritten into plain HEVC (+ HDR10+ metadata) before they reach the decoder.
 */
class DolbyVisionExtractorsFactory(
    private val delegate: ExtractorsFactory,
    private val policy: DolbyVisionPolicy,
    private val session: DolbyVisionSession,
) : ExtractorsFactory {
    override fun createExtractors(): Array<Extractor> = delegate.createExtractors().map(::wrap).toTypedArray()

    override fun createExtractors(uri: Uri, responseHeaders: Map<String, List<String>>): Array<Extractor> =
        delegate.createExtractors(uri, responseHeaders).map(::wrap).toTypedArray()

    // DefaultMediaSourceFactory configures subtitle parsing on the factory: forward it.
    @Deprecated("Forwarded to the delegate factory")
    @Suppress("DEPRECATION")
    override fun experimentalSetTextTrackTranscodingEnabled(textTrackTranscodingEnabled: Boolean): ExtractorsFactory {
        delegate.experimentalSetTextTrackTranscodingEnabled(textTrackTranscodingEnabled)
        return this
    }

    override fun setSubtitleParserFactory(subtitleParserFactory: SubtitleParser.Factory): ExtractorsFactory {
        delegate.setSubtitleParserFactory(subtitleParserFactory)
        return this
    }

    override fun experimentalSetCodecsToParseWithinGopSampleDependencies(codecsToParseWithinGopSampleDependencies: Int): ExtractorsFactory {
        delegate.experimentalSetCodecsToParseWithinGopSampleDependencies(codecsToParseWithinGopSampleDependencies)
        return this
    }

    private fun wrap(extractor: Extractor): Extractor = DolbyVisionExtractor(extractor, policy, session)
}

private class DolbyVisionExtractor(
    private val delegate: Extractor,
    private val policy: DolbyVisionPolicy,
    private val session: DolbyVisionSession,
) : Extractor {
    private var output: DolbyVisionExtractorOutput? = null

    override fun sniff(input: ExtractorInput): Boolean = delegate.sniff(input)

    override fun getSniffFailureDetails(): List<SniffFailure> = delegate.sniffFailureDetails

    override fun init(output: ExtractorOutput) {
        val wrapped = DolbyVisionExtractorOutput(output, policy, session)
        this.output = wrapped
        delegate.init(wrapped)
    }

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int = delegate.read(input, seekPosition)

    override fun seek(position: Long, timeUs: Long) {
        output?.discardPendingSamples()
        delegate.seek(position, timeUs)
    }

    override fun release() = delegate.release()

    override fun getUnderlyingImplementation(): Extractor = delegate.underlyingImplementation
}

private class DolbyVisionExtractorOutput(
    private val delegate: ExtractorOutput,
    private val policy: DolbyVisionPolicy,
    private val session: DolbyVisionSession,
) : ExtractorOutput {
    private val videoOutputs = mutableListOf<DolbyVisionTrackOutput>()

    override fun track(id: Int, type: Int): TrackOutput {
        val track = delegate.track(id, type)
        if (type != C.TRACK_TYPE_VIDEO) return track
        return DolbyVisionTrackOutput(track, policy, session).also { videoOutputs += it }
    }

    override fun endTracks() = delegate.endTracks()

    override fun seekMap(seekMap: SeekMap) = delegate.seekMap(seekMap)

    fun discardPendingSamples() = videoOutputs.forEach { it.discardPendingSample() }
}

/**
 * Buffers each video sample, converts it when the track is a convertible Dolby Vision stream,
 * and forwards it to the real [TrackOutput].
 */
internal class DolbyVisionTrackOutput(
    private val delegate: TrackOutput,
    private val policy: DolbyVisionPolicy,
    private val session: DolbyVisionSession,
) : TrackOutput {
    private var converter: DoviAccessUnitConverter? = null
    private var converterKey: Pair<Int, DoviAccessUnitConverter.Mode>? = null
    private var reshaping = false
    private var buffer = ByteArray(512 * 1024)
    private var size = 0
    private var pendingEncryptionBytes = 0
    private val scratch = ParsableByteArray()

    override fun format(format: Format) {
        when (val decision = policy.decide(format)) {
            is DolbyVisionPolicy.Decision.Convert -> {
                reshaping = false
                val key = decision.profile to decision.mode
                if (converterKey != key) {
                    converter = DoviAccessUnitConverter(decision.profile, decision.mode)
                    converterKey = key
                }
                session.onConverting(decision.profile, decision.mode, converter!!.stats)
                delegate.format(convertedFormat(format))
            }
            is DolbyVisionPolicy.Decision.Reshape -> {
                // Strip the RPU (keeping its parameters per frame) and decode the base layer.
                val key = decision.profile to DoviAccessUnitConverter.Mode.HDR10_BASE_LAYER
                if (converterKey != key) {
                    converter = DoviAccessUnitConverter(decision.profile, DoviAccessUnitConverter.Mode.HDR10_BASE_LAYER)
                    converterKey = key
                }
                reshaping = true
                session.onReshaping(decision.profile, converter!!.stats)
                delegate.format(convertedFormat(format))
            }
            is DolbyVisionPolicy.Decision.PassThrough -> {
                converter = null
                converterKey = null
                reshaping = false
                decision.unsupportedProfile?.let(session::onUnsupported)
                if (decision.nativeDolbyVision) session.onNative()
                delegate.format(format)
            }
        }
    }

    override fun durationUs(durationUs: Long) = delegate.durationUs(durationUs)

    override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int): Int {
        if (converter == null || sampleDataPart == TrackOutput.SAMPLE_DATA_PART_ENCRYPTION) {
            if (converter != null) pendingEncryptionBytes += length
            return delegate.sampleData(input, length, allowEndOfInput, sampleDataPart)
        }
        ensureCapacity(size + length)
        val read = input.read(buffer, size, length)
        if (read == C.RESULT_END_OF_INPUT) {
            if (allowEndOfInput) return C.RESULT_END_OF_INPUT
            throw EOFException()
        }
        size += read
        return read
    }

    override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) {
        if (converter == null || sampleDataPart == TrackOutput.SAMPLE_DATA_PART_ENCRYPTION) {
            if (converter != null) pendingEncryptionBytes += length
            delegate.sampleData(data, length, sampleDataPart)
            return
        }
        ensureCapacity(size + length)
        data.readBytes(buffer, size, length)
        size += length
    }

    /**
     * Main and supplemental parts are buffered in arrival order. When the sample carries
     * supplemental data (Matroska tracks declaring block additions, common for Dolby Vision),
     * Media3 lays it out as: 4-byte main size || main data || supplemental data.
     */
    override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
        val conv = converter
        if (conv == null) {
            delegate.sampleMetadata(timeUs, flags, size, offset, cryptoData)
            return
        }
        val bufferedSize = size - pendingEncryptionBytes
        pendingEncryptionBytes = 0
        val start = this.size - offset - bufferedSize
        if (start < 0 || bufferedSize < 0) {
            // Inconsistent bookkeeping: drop the sample rather than corrupting the stream.
            this.size = 0
            return
        }
        if (cryptoData != null) {
            // Encrypted samples cannot be rewritten; forward them untouched.
            scratch.reset(buffer.copyOfRange(start, start + bufferedSize))
            delegate.sampleData(scratch, bufferedSize)
            delegate.sampleMetadata(timeUs, flags, size, 0, cryptoData)
        } else {
            var mainStart = start
            var mainSize = bufferedSize
            var outFlags = flags
            if (flags and C.BUFFER_FLAG_HAS_SUPPLEMENTAL_DATA != 0 && bufferedSize >= 4) {
                val declared = ((buffer[start].toInt() and 0xFF) shl 24) or ((buffer[start + 1].toInt() and 0xFF) shl 16) or
                    ((buffer[start + 2].toInt() and 0xFF) shl 8) or (buffer[start + 3].toInt() and 0xFF)
                mainStart = start + 4
                mainSize = declared.coerceIn(0, bufferedSize - 4)
                // Supplemental data is only meaningful for VP9 (HDR10+) and Opus, never HEVC.
                outFlags = flags and C.BUFFER_FLAG_HAS_SUPPLEMENTAL_DATA.inv()
            }
            val out = conv.convert(buffer, mainStart, mainSize)
            if (reshaping) {
                conv.lastRpu?.let(DoviReshapeParams::from)?.let { session.timeline.put(timeUs, it) }
            }
            scratch.reset(out)
            delegate.sampleData(scratch, out.size)
            delegate.sampleMetadata(timeUs, outFlags, out.size, 0, null)
        }
        // Keep bytes that already belong to the next sample.
        if (offset > 0) System.arraycopy(buffer, this.size - offset, buffer, 0, offset)
        this.size = offset
    }

    fun discardPendingSample() {
        size = 0
        pendingEncryptionBytes = 0
    }

    private fun ensureCapacity(capacity: Int) {
        if (capacity > buffer.size) buffer = buffer.copyOf(maxOf(capacity, buffer.size * 2))
    }

    private fun convertedFormat(format: Format): Format = format.buildUpon()
        .setSampleMimeType(MimeTypes.VIDEO_H265)
        .setCodecs(hevcCodecs(format))
        .setColorInfo(
            format.colorInfo?.takeIf { it.colorTransfer != Format.NO_VALUE } ?: ColorInfo.Builder()
                .setColorSpace(C.COLOR_SPACE_BT2020)
                .setColorRange(C.COLOR_RANGE_LIMITED)
                .setColorTransfer(C.COLOR_TRANSFER_ST2084)
                .setHdrStaticInfo(format.colorInfo?.hdrStaticInfo)
                .build(),
        )
        .build()

    /** Builds an RFC 6381 HEVC codecs string from the SPS in the initialization data. */
    private fun hevcCodecs(format: Format): String? = runCatching {
        for (init in format.initializationData) {
            for (nal in HevcNal.split(init, 0, init.size)) {
                if (HevcNal.type(init, nal.first) != HevcNal.TYPE_SPS) continue
                val sps = NalUnitUtil.parseH265SpsNalUnit(init, nal.first, nal.last + 1, null)
                val ptl = sps.profileTierLevel ?: continue
                return@runCatching CodecSpecificDataUtil.buildHevcCodecString(
                    ptl.generalProfileSpace,
                    ptl.generalTierFlag,
                    ptl.generalProfileIdc,
                    ptl.generalProfileCompatibilityFlags,
                    ptl.constraintBytes,
                    ptl.generalLevelIdc,
                )
            }
        }
        null
    }.getOrNull()
}
