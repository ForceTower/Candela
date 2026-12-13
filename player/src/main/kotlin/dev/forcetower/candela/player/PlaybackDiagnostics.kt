package dev.forcetower.candela.player

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.PlaybackException
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioSink
import dev.forcetower.candela.player.dovi.DolbyVisionSession
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** What is actually happening inside the player: decoders, formats, audio output, Dolby Vision. */
data class DiagnosticsSnapshot(
    val videoDecoder: String? = null,
    val audioDecoder: String? = null,
    val videoFormat: Format? = null,
    val audioFormat: Format? = null,
    val audioOutputChannels: Int? = null,
    val audioOutputEncoding: Int? = null,
    val droppedFrames: Int = 0,
    val firstFrameRendered: Boolean = false,
    val dolbyVision: DolbyVisionSession.Status = DolbyVisionSession.Status(),
    val error: String? = null,
) {
    val audioOutputDescription: String?
        get() = audioOutputChannels?.let { channels ->
            val layout = when (channels) {
                1 -> "Mono"
                2 -> "Stereo"
                6 -> "5.1"
                8 -> "7.1"
                10 -> "5.1.4"
                12 -> "7.1.4"
                else -> "$channels ch"
            }
            val encoding = when (audioOutputEncoding) {
                C.ENCODING_PCM_FLOAT -> "PCM float"
                C.ENCODING_PCM_16BIT -> "PCM 16-bit"
                C.ENCODING_PCM_24BIT -> "PCM 24-bit"
                C.ENCODING_AC3 -> "AC-3 passthrough"
                C.ENCODING_E_AC3, C.ENCODING_E_AC3_JOC -> "E-AC-3 passthrough"
                C.ENCODING_DOLBY_TRUEHD -> "TrueHD passthrough"
                C.ENCODING_DTS, C.ENCODING_DTS_HD -> "DTS passthrough"
                else -> null
            }
            listOfNotNull(layout, encoding).joinToString(" · ")
        }
}

class PlaybackDiagnostics(private val dolbyVision: DolbyVisionSession) : AnalyticsListener {
    private val state = MutableStateFlow(DiagnosticsSnapshot())
    val snapshot: StateFlow<DiagnosticsSnapshot> = state.asStateFlow()

    /** Re-reads live counters (Dolby Vision stats are updated on the loading thread). */
    fun refresh(droppedFrames: Int? = null) = state.update {
        it.copy(dolbyVision = dolbyVision.status, droppedFrames = droppedFrames ?: it.droppedFrames)
    }

    fun reset() {
        dolbyVision.reset()
        state.value = DiagnosticsSnapshot()
    }

    override fun onVideoDecoderInitialized(
        eventTime: AnalyticsListener.EventTime,
        decoderName: String,
        initializedTimestampMs: Long,
        initializationDurationMs: Long,
    ) = state.update { it.copy(videoDecoder = decoderName, dolbyVision = dolbyVision.status) }

    override fun onAudioDecoderInitialized(
        eventTime: AnalyticsListener.EventTime,
        decoderName: String,
        initializedTimestampMs: Long,
        initializationDurationMs: Long,
    ) = state.update { it.copy(audioDecoder = decoderName) }

    override fun onVideoInputFormatChanged(
        eventTime: AnalyticsListener.EventTime,
        format: Format,
        decoderReuseEvaluation: DecoderReuseEvaluation?,
    ) = state.update { it.copy(videoFormat = format, dolbyVision = dolbyVision.status) }

    override fun onAudioInputFormatChanged(
        eventTime: AnalyticsListener.EventTime,
        format: Format,
        decoderReuseEvaluation: DecoderReuseEvaluation?,
    ) = state.update { it.copy(audioFormat = format) }

    override fun onAudioTrackInitialized(eventTime: AnalyticsListener.EventTime, audioTrackConfig: AudioSink.AudioTrackConfig) =
        state.update {
            it.copy(
                audioOutputChannels = Integer.bitCount(audioTrackConfig.channelConfig),
                audioOutputEncoding = audioTrackConfig.encoding,
            )
        }

    override fun onDroppedVideoFrames(eventTime: AnalyticsListener.EventTime, droppedFrames: Int, elapsedMs: Long) =
        state.update { it.copy(droppedFrames = it.droppedFrames + droppedFrames) }

    override fun onRenderedFirstFrame(eventTime: AnalyticsListener.EventTime, output: Any, renderTimeMs: Long) =
        state.update { it.copy(firstFrameRendered = true, dolbyVision = dolbyVision.status) }

    override fun onPlayerError(eventTime: AnalyticsListener.EventTime, error: PlaybackException) =
        state.update { it.copy(error = "${error.errorCodeName}: ${error.cause?.message ?: error.message}") }
}
