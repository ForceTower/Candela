package dev.forcetower.candela.player.audio

import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import dev.forcetower.candela.player.DeviceCapabilities
import dev.forcetower.candela.player.DolbyAudioDecoder

/**
 * Chooses between the device's MediaCodec audio decoders and FFmpeg.
 *
 * Returning no decoders for a MIME type makes the MediaCodec renderer report the format as
 * unsupported, so the FFmpeg renderer (next in the renderer list) takes the track.
 *
 * Dolby Digital (Plus) is the interesting case: a device decoder that understands JOC renders
 * Atmos objects (Samsung outputs 7.1.4), while one that doesn't may even fold 7.1 down to 5.1
 * (Pixel). FFmpeg always decodes the full channel bed. TrueHD and DTS use the device decoder when
 * one exists, FFmpeg otherwise (no phone we know of has them).
 */
class AudioCodecSelector(
    private val capabilities: DeviceCapabilities,
    private val preference: () -> DolbyAudioDecoder,
) : MediaCodecSelector {
    override fun getDecoderInfos(
        mimeType: String,
        requiresSecureDecoder: Boolean,
        requiresTunnelingDecoder: Boolean,
    ): List<MediaCodecInfo> {
        if (mimeType in DOLBY_MIME_TYPES && !useDeviceDolbyDecoder()) return emptyList()
        return MediaCodecSelector.DEFAULT.getDecoderInfos(mimeType, requiresSecureDecoder, requiresTunnelingDecoder)
    }

    fun useDeviceDolbyDecoder(): Boolean = when (preference()) {
        DolbyAudioDecoder.DEVICE -> true
        DolbyAudioDecoder.FFMPEG -> false
        DolbyAudioDecoder.AUTO -> capabilities.hasAtmosCapableDolbyDecoder
    }

    companion object {
        val DOLBY_MIME_TYPES = setOf(MimeTypes.AUDIO_AC3, MimeTypes.AUDIO_E_AC3, MimeTypes.AUDIO_E_AC3_JOC)
    }
}
