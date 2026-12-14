package dev.forcetower.candela.player

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.media.AudioManager
import android.provider.Settings
import kotlin.math.roundToInt

/**
 * Screen brightness and media volume for the player's swipe gestures, as 0..1 levels.
 *
 * Brightness only changes the player window (the system setting is untouched and comes back when
 * the player closes). Volume is the media stream's, set without the system's volume panel; the
 * level is kept as a fraction so slow swipes move smoothly between the stream's steps.
 */
class PlayerLevels(private val context: Context) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val activity: Activity? = generateSequence(context) { (it as? ContextWrapper)?.baseContext }.filterIsInstance<Activity>().firstOrNull()
    private var volume: Float? = null

    fun get(kind: Adjustment.Kind): Float = when (kind) {
        Adjustment.Kind.BRIGHTNESS -> brightness()
        Adjustment.Kind.VOLUME -> {
            val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            val index = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
            // The fraction from the last swipe, unless the volume buttons have moved it since.
            volume?.takeIf { (it * max).roundToInt() == index } ?: (index.toFloat() / max)
        }
    }

    /** Sets [kind] to [level] (clamped) and returns what was applied. */
    fun set(kind: Adjustment.Kind, level: Float): Float {
        val value = level.coerceIn(0f, 1f)
        when (kind) {
            Adjustment.Kind.BRIGHTNESS -> activity?.window?.let { window ->
                // Never fully black: the picture would vanish.
                window.attributes = window.attributes.apply { screenBrightness = value.coerceAtLeast(MIN_BRIGHTNESS) }
            }
            Adjustment.Kind.VOLUME -> {
                volume = value
                val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                runCatching { audio.setStreamVolume(AudioManager.STREAM_MUSIC, (value * max).roundToInt(), 0) }
            }
        }
        return value
    }

    private fun brightness(): Float {
        val window = activity?.window?.attributes?.screenBrightness ?: -1f
        if (window >= 0f) return window
        // Following the system: start from its setting (0..255).
        val system = runCatching { Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS) }.getOrDefault(128)
        return (system / 255f).coerceIn(0f, 1f)
    }

    private companion object {
        const val MIN_BRIGHTNESS = 0.02f
    }
}
