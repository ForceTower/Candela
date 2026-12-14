package dev.forcetower.candela.player

import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Player
import java.util.concurrent.CopyOnWriteArraySet

/**
 * The player as the media session (and so picture-in-picture, headsets and Bluetooth) sees it:
 * the playlist only ever holds the current item, so "next" is added here and plays the show's
 * next episode while there is one.
 *
 * The session reads the available commands from this player and refreshes them when a listener
 * hears [Player.Listener.onAvailableCommandsChanged], so [hasNext] changes are announced to the
 * listeners added here.
 */
class SessionPlayer(player: Player) : ForwardingPlayer(player) {
    private val listeners = CopyOnWriteArraySet<Player.Listener>()

    /** Plays the next episode. */
    var onNext: (() -> Unit)? = null

    /** Whether there is a next episode. Must be set on the player's application thread. */
    var hasNext = false
        set(value) {
            if (field == value) return
            field = value
            val commands = availableCommands
            listeners.forEach { it.onAvailableCommandsChanged(commands) }
        }

    override fun addListener(listener: Player.Listener) {
        listeners += listener
        super.addListener(listener)
    }

    override fun removeListener(listener: Player.Listener) {
        listeners -= listener
        super.removeListener(listener)
    }

    override fun getAvailableCommands(): Player.Commands =
        super.getAvailableCommands().buildUpon().addIf(Player.COMMAND_SEEK_TO_NEXT, hasNext).build()

    override fun isCommandAvailable(command: Int): Boolean =
        (command == Player.COMMAND_SEEK_TO_NEXT && hasNext) || super.isCommandAvailable(command)

    override fun seekToNext() {
        val next = onNext
        if (hasNext && next != null) next() else super.seekToNext()
    }
}
