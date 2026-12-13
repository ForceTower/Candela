package dev.forcetower.candela.player

import android.media.MediaCodec
import android.media.MediaFormat
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.DiscardingTrackOutput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.forcetower.candela.player.dovi.DolbyVisionExtractorsFactory
import dev.forcetower.candela.player.dovi.DolbyVisionPolicy
import dev.forcetower.candela.player.dovi.DolbyVisionSession
import okhttp3.OkHttpClient
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer

/**
 * Feeds Dolby Vision frames converted by [DolbyVisionExtractorsFactory] straight into the
 * device's HEVC decoder and checks that the decoder reports HDR10+ metadata on its output
 * buffers, i.e. that the hardware actually parses the generated ST 2094-40 SEI.
 */
@RunWith(AndroidJUnit4::class)
class Hdr10PlusDecoderTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun decoderSeesHdr10PlusMetadata() {
        DeviceTestArgs.requireConfigured()
        val cases = DeviceTestArgs.cases.filter { it.name.startsWith("dv_") || it.name.startsWith("hdr10plus") }
        for (case in cases) {
            val line = runCatching { check(case.partKey) }.getOrElse { "EXCEPTION ${it.javaClass.simpleName}: ${it.message}" }
            report("hdr10plus-decoder:${case.name}", line)
        }
    }

    private fun check(partKey: String): String {
        val capabilities = DeviceCapabilities.probe(context)
        val session = DolbyVisionSession()
        val factory = DolbyVisionExtractorsFactory(
            DefaultExtractorsFactory(),
            DolbyVisionPolicy(capabilities) { DolbyVisionMode.HDR10_PLUS },
            session,
        )
        val collector = CollectingOutput(maxSamples = 72)
        extract(factory, Uri.parse(DeviceTestArgs.baseUrl + partKey), collector)
        val format = collector.videoFormat ?: return "no video track"

        val mediaFormat = MediaFormat.createVideoFormat(format.sampleMimeType!!, format.width, format.height)
        format.initializationData.forEachIndexed { i, data -> mediaFormat.setByteBuffer("csd-$i", ByteBuffer.wrap(data)) }
        val codec = MediaCodec.createDecoderByType(format.sampleMimeType!!)
        val surface = OffscreenSurface()
        var decoded = 0
        var withHdr10Plus = 0
        var firstInfoSize = -1
        try {
            codec.configure(mediaFormat, surface.surface, null, 0)
            codec.start()
            val info = MediaCodec.BufferInfo()
            var next = 0
            var inputDone = false
            val deadline = System.currentTimeMillis() + 20_000
            while (System.currentTimeMillis() < deadline) {
                if (!inputDone) {
                    val inIndex = codec.dequeueInputBuffer(10_000)
                    if (inIndex >= 0) {
                        if (next < collector.samples.size) {
                            val sample = collector.samples[next++]
                            codec.getInputBuffer(inIndex)!!.put(sample.data)
                            codec.queueInputBuffer(inIndex, 0, sample.data.size, sample.timeUs, 0)
                        } else {
                            codec.queueInputBuffer(inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        }
                    }
                }
                val outIndex = codec.dequeueOutputBuffer(info, 10_000)
                if (outIndex >= 0) {
                    decoded++
                    val outFormat = codec.getOutputFormat(outIndex)
                    if (outFormat.containsKey(MediaFormat.KEY_HDR10_PLUS_INFO)) {
                        withHdr10Plus++
                        if (firstInfoSize < 0) firstInfoSize = outFormat.getByteBuffer(MediaFormat.KEY_HDR10_PLUS_INFO)?.remaining() ?: 0
                    }
                    codec.releaseOutputBuffer(outIndex, true)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
            }
            val status = session.status
            return "decoder=${codec.name} input=${format.sampleMimeType} ${format.codecs} samples=${collector.samples.size} " +
                "decoded=$decoded withHdr10PlusInfo=$withHdr10Plus infoBytes=$firstInfoSize " +
                "dv=${status.state} p${status.profile} injected=${status.stats?.hdr10PlusInjected}"
        } finally {
            codec.release()
            surface.close()
        }
    }

    /** Runs the extractor until [collector] has enough samples, following RESULT_SEEK requests. */
    private fun extract(factory: DolbyVisionExtractorsFactory, uri: Uri, collector: CollectingOutput) {
        val dataSource = OkHttpDataSource.Factory(OkHttpClient()).setDefaultRequestProperties(DeviceTestArgs.headers).createDataSource()
        var extractor: Extractor? = null
        var position = 0L
        while (!collector.done) {
            val remaining = dataSource.open(DataSpec.Builder().setUri(uri).setPosition(position).build())
            val total = if (remaining == C.LENGTH_UNSET.toLong()) C.LENGTH_UNSET.toLong() else position + remaining
            val input = DefaultExtractorInput(dataSource, position, total)
            if (extractor == null) {
                extractor = factory.createExtractors().first { candidate ->
                    val sniffed = runCatching { candidate.sniff(input) }.getOrDefault(false)
                    input.resetPeekPosition()
                    sniffed
                }
                extractor.init(collector)
            }
            val holder = PositionHolder()
            var result = Extractor.RESULT_CONTINUE
            while (result == Extractor.RESULT_CONTINUE && !collector.done) result = extractor.read(input, holder)
            dataSource.close()
            if (result == Extractor.RESULT_SEEK) position = holder.position else break
        }
        extractor?.release()
    }

    class Sample(val timeUs: Long, val data: ByteArray)

    /** Collects the first video track's samples (already passed through the Dolby Vision wrapper). */
    class CollectingOutput(private val maxSamples: Int) : ExtractorOutput {
        var videoFormat: Format? = null
        val samples = mutableListOf<Sample>()
        val done: Boolean get() = samples.size >= maxSamples
        private var videoTrack: TrackOutput? = null

        override fun track(id: Int, type: Int): TrackOutput {
            if (type == C.TRACK_TYPE_VIDEO && videoTrack == null) return VideoCollector().also { videoTrack = it }
            return DiscardingTrackOutput()
        }

        override fun endTracks() = Unit

        override fun seekMap(seekMap: SeekMap) = Unit

        private inner class VideoCollector : TrackOutput {
            private var buffer = ByteArray(1 shl 20)
            private var size = 0

            override fun format(format: Format) {
                videoFormat = format
            }

            override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int): Int {
                ensure(size + length)
                val read = input.read(buffer, size, length)
                if (read == C.RESULT_END_OF_INPUT) return read
                size += read
                return read
            }

            override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) {
                ensure(size + length)
                data.readBytes(buffer, size, length)
                size += length
            }

            override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
                val start = this.size - offset - size
                if (samples.size < maxSamples) samples += Sample(timeUs, buffer.copyOfRange(start, start + size))
                if (offset > 0) System.arraycopy(buffer, this.size - offset, buffer, 0, offset)
                this.size = offset
            }

            private fun ensure(capacity: Int) {
                if (capacity > buffer.size) buffer = buffer.copyOf(maxOf(capacity, buffer.size * 2))
            }
        }
    }
}
