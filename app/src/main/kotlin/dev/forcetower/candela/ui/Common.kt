package dev.forcetower.candela.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.forcetower.candela.AppContainer
import dev.forcetower.candela.appContainer
import dev.forcetower.candela.plex.PlexServerClient

sealed interface Loadable<out T> {
    data object Loading : Loadable<Nothing>

    data class Error(val message: String) : Loadable<Nothing>

    data class Data<T>(val value: T) : Loadable<T>
}

/** Converts a failure into a short user-facing message. */
fun Throwable.userMessage(): String = when (this) {
    is dev.forcetower.candela.plex.PlexException -> when (code) {
        401 -> "Your Plex session expired. Sign in again."
        403 -> "This Plex server refused the request (remote access may need a Plex Pass)."
        null -> "Can't reach the Plex server. Check your connection."
        else -> message ?: "Plex error"
    }
    else -> message ?: javaClass.simpleName
}

/** The active Plex server, provided to every screen of the signed-in UI. */
val LocalServer = staticCompositionLocalOf<PlexServerClient> { error("No server") }

@Composable
inline fun <reified VM : ViewModel> containerViewModel(key: String? = null, crossinline create: (AppContainer) -> VM): VM {
    val container = LocalContext.current.appContainer
    return viewModel(key = key) { create(container) }
}
