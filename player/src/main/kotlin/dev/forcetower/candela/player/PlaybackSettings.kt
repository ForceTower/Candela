package dev.forcetower.candela.player

/** How Dolby Vision video is handled. */
enum class DolbyVisionMode {
    /** Native Dolby Vision when the device can decode it, otherwise convert to HDR10+. */
    AUTO,

    /** Always convert profile 7 / 8 to HDR10+ (even on Dolby Vision capable devices). */
    HDR10_PLUS,

    /** Strip Dolby Vision and play the HDR10 base layer with static metadata only. */
    HDR10,
}

/** Which decoder handles Dolby Digital / Dolby Digital Plus (incl. Atmos) audio. */
enum class DolbyAudioDecoder {
    /** Device decoder when it can render Atmos (keeps height channels), otherwise FFmpeg. */
    AUTO,
    DEVICE,
    FFMPEG,
}

data class PlaybackSettings(
    val dolbyVisionMode: DolbyVisionMode = DolbyVisionMode.AUTO,
    val dolbyAudioDecoder: DolbyAudioDecoder = DolbyAudioDecoder.AUTO,
    val preferredAudioLanguage: String? = null,
    val preferredSubtitleLanguage: String? = null,
    val softwareVideoFallback: Boolean = true,
)
