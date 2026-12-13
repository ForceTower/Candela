package dev.forcetower.candela.player

import android.content.Context
import android.hardware.display.DisplayManager
import android.media.MediaCodecList
import android.os.Build
import android.view.Display

/**
 * What this device can decode and display, probed once at startup. Drives the decoder policy:
 * phones differ a lot (e.g. Samsung ships a Dolby decoder that renders E-AC-3 Atmos to 7.1.4,
 * Pixels ship one that downmixes to 5.1; neither ships a Dolby Vision decoder).
 */
data class DeviceCapabilities(
    val dolbyVisionDecoders: List<String>,
    val atmosCapableDolbyDecoders: List<String>,
    val dolbyAudioDecoders: List<String>,
    val displayHdrTypes: Set<Int>,
) {
    val hasDolbyVisionDecoder: Boolean get() = dolbyVisionDecoders.isNotEmpty()
    val hasAtmosCapableDolbyDecoder: Boolean get() = atmosCapableDolbyDecoders.isNotEmpty()
    val displaySupportsHdr10: Boolean get() = Display.HdrCapabilities.HDR_TYPE_HDR10 in displayHdrTypes
    val displaySupportsHdr10Plus: Boolean get() = Display.HdrCapabilities.HDR_TYPE_HDR10_PLUS in displayHdrTypes
    val displaySupportsDolbyVision: Boolean get() = Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION in displayHdrTypes

    companion object {
        fun probe(context: Context): DeviceCapabilities {
            val dv = mutableListOf<String>()
            val joc = mutableListOf<String>()
            val dolby = mutableListOf<String>()
            for (info in MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos) {
                if (info.isEncoder) continue
                for (type in info.supportedTypes) {
                    when (type.lowercase()) {
                        "video/dolby-vision" -> dv += info.name
                        "audio/eac3-joc" -> joc += info.name
                        "audio/eac3", "audio/ac3" -> dolby += info.name
                    }
                }
            }
            return DeviceCapabilities(dv.distinct(), joc.distinct(), dolby.distinct(), displayHdrTypes(context))
        }

        @Suppress("DEPRECATION")
        private fun displayHdrTypes(context: Context): Set<Int> {
            val display = context.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)
                ?: return emptySet()
            return if (Build.VERSION.SDK_INT >= 34) {
                display.mode.supportedHdrTypes.toSet()
            } else {
                display.hdrCapabilities?.supportedHdrTypes?.toSet() ?: emptySet()
            }
        }
    }
}
