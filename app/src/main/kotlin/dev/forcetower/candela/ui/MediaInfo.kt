package dev.forcetower.candela.ui

import dev.forcetower.candela.player.DeviceCapabilities
import dev.forcetower.candela.plex.PlexMedia
import dev.forcetower.candela.plex.PlexStream

/** A short technical label shown on detail pages ("4K", "Dolby Vision", "TrueHD Atmos 7.1"). */
data class MediaBadge(val label: String, val detail: String? = null, val highlight: Boolean = false)

object MediaInfo {
    fun resolution(media: PlexMedia): String? = when (val r = media.videoResolution?.lowercase()) {
        null -> media.height?.let { heightLabel(it) }
        "4k" -> "4K"
        "sd" -> "SD"
        else -> if (r.all(Char::isDigit)) "${r}p" else r.uppercase()
    }

    private fun heightLabel(height: Int) = when {
        height >= 2000 -> "4K"
        height >= 1000 -> "1080p"
        height >= 700 -> "720p"
        else -> "SD"
    }

    fun badges(media: PlexMedia, capabilities: DeviceCapabilities?): List<MediaBadge> {
        val streams = media.parts.firstOrNull()?.streams.orEmpty()
        val video = streams.firstOrNull { it.isVideo }
        val audio = streams.filter { it.isAudio }.maxByOrNull(::audioRank)
        return buildList {
            resolution(media)?.let { add(MediaBadge(it)) }
            video?.let { hdrBadge(it, capabilities) }?.let(::add)
            audio?.let { add(MediaBadge(audioLabel(it), highlight = isImmersive(it))) }
            media.container?.let { add(MediaBadge(it.uppercase())) }
        }
    }

    fun hdrBadge(video: PlexStream, capabilities: DeviceCapabilities?): MediaBadge? {
        if (video.doviPresent) {
            val profile = video.doviProfile
            val native = capabilities?.hasDolbyVisionDecoder == true
            val detail = when {
                native -> profile?.let { "Profile $it" }
                profile == 7 || profile == 8 -> if (video.doviBlCompatId == 4) "P$profile · as HLG" else "P$profile · as HDR10+"
                else -> "P$profile · unsupported"
            }
            return MediaBadge("Dolby Vision", detail, highlight = true)
        }
        return when (video.colorTrc) {
            "smpte2084" -> MediaBadge("HDR10", highlight = true)
            "arib-std-b67" -> MediaBadge("HLG", highlight = true)
            else -> null
        }
    }

    /** Ranks audio tracks so badges show the best one in the file (Atmos / DTS:X, then lossless, then channels). */
    fun audioRank(audio: PlexStream): Int {
        val profile = audio.profile.orEmpty().lowercase()
        val lossless = audio.codec in setOf("truehd", "flac", "pcm", "alac") || profile == "ma" || "ma " in "$profile "
        return (if (isImmersive(audio)) 1000 else 0) + (if (lossless) 100 else 0) + (audio.channels ?: 0)
    }

    fun isImmersive(audio: PlexStream): Boolean {
        val profile = audio.profile.orEmpty().lowercase()
        return "atmos" in profile || "dts:x" in profile
    }

    fun audioLabel(audio: PlexStream): String {
        val profile = audio.profile.orEmpty().lowercase()
        val codec = when (audio.codec?.lowercase()) {
            "truehd" -> if ("atmos" in profile) "TrueHD Atmos" else "TrueHD"
            "eac3" -> if ("atmos" in profile) "DD+ Atmos" else "Dolby Digital+"
            "ac3" -> "Dolby Digital"
            "dca", "dts" -> when {
                "dts:x" in profile -> "DTS:X"
                profile == "ma" || "ma" in profile.split(' ') -> "DTS-HD MA"
                profile == "hra" -> "DTS-HD HRA"
                else -> "DTS"
            }
            "aac" -> "AAC"
            "flac" -> "FLAC"
            "opus" -> "Opus"
            "mp3" -> "MP3"
            "pcm" -> "PCM"
            null -> "Audio"
            else -> audio.codec!!.uppercase()
        }
        return "$codec ${channelLayout(audio.channels)}".trim()
    }

    fun channelLayout(channels: Int?): String = when (channels) {
        null -> ""
        1 -> "Mono"
        2 -> "Stereo"
        6 -> "5.1"
        7 -> "6.1"
        8 -> "7.1"
        else -> "${channels}ch"
    }

    fun duration(ms: Long?): String? {
        if (ms == null || ms <= 0) return null
        val totalMinutes = ms / 60_000
        val h = totalMinutes / 60
        val m = totalMinutes % 60
        return if (h > 0) "${h}h ${m}m" else "${m}m"
    }

    fun timestamp(ms: Long): String {
        val total = (ms / 1000).coerceAtLeast(0)
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
    }

    fun fileSize(bytes: Long?): String? {
        if (bytes == null || bytes <= 0) return null
        val gb = bytes / 1_000_000_000.0
        return if (gb >= 1) "%.1f GB".format(gb) else "%.0f MB".format(bytes / 1_000_000.0)
    }
}
