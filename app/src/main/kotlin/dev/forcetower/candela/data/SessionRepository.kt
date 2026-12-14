package dev.forcetower.candela.data

import dev.forcetower.candela.plex.PlexClientIdentity
import dev.forcetower.candela.plex.PlexException
import dev.forcetower.candela.plex.PlexResource
import dev.forcetower.candela.plex.PlexServerClient
import dev.forcetower.candela.plex.PlexTvClient
import dev.forcetower.candela.plex.ServerConnection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient

sealed interface SessionState {
    data object Loading : SessionState

    data object SignedOut : SessionState

    data class ChoosingServer(val account: Account) : SessionState

    data class Ready(val account: Account?, val server: PlexServerClient) : SessionState
}

/** Owns the signed-in account and the active server connection. */
class SessionRepository(
    private val settings: SettingsStore,
    private val http: OkHttpClient,
    private val identityProvider: suspend () -> PlexClientIdentity,
    private val scope: CoroutineScope,
) {
    private val mutableState = MutableStateFlow<SessionState>(SessionState.Loading)
    val state: StateFlow<SessionState> = mutableState.asStateFlow()

    val currentServer: PlexServerClient? get() = (state.value as? SessionState.Ready)?.server

    suspend fun plexTv(): PlexTvClient = PlexTvClient(http, identityProvider())

    fun restore() = scope.launch {
        val account = settings.account.first()
        val saved = settings.server.first()
        mutableState.value = when {
            saved != null -> SessionState.Ready(account, serverClient(saved))
            account != null -> SessionState.ChoosingServer(account)
            else -> SessionState.SignedOut
        }
        // Manual connections: pick up the server's friendly name (talks to the server only).
        if (saved != null && account == null && saved.name == "Plex") {
            val name = runCatching { serverClient(saved).serverInfo().friendlyName }.getOrNull()
            if (!name.isNullOrBlank()) {
                val named = saved.copy(name = name)
                settings.saveServer(named)
                mutableState.value = SessionState.Ready(null, serverClient(named))
            }
        }
        // Addresses change (DHCP, remote access): re-resolve the best connection in the background.
        if (saved != null && account != null && saved.machineIdentifier.isNotEmpty()) {
            val refreshed = withTimeoutOrNull(8_000) {
                runCatching {
                    val resource = plexTv().servers(account.token).firstOrNull { it.clientIdentifier == saved.machineIdentifier }
                    resource?.let { plexTv().selectConnection(it) }
                }.getOrNull()
            }
            if (refreshed != null && refreshed != saved) {
                settings.saveServer(refreshed)
                mutableState.value = SessionState.Ready(account, serverClient(refreshed))
            }
        }
    }

    suspend fun onSignedIn(token: String) {
        val user = runCatching { plexTv().user(token) }.getOrNull()
        val account = Account(token, user?.title ?: user?.username, user?.thumb)
        settings.saveAccount(account)
        settings.saveServer(null)
        mutableState.value = SessionState.ChoosingServer(account)
    }

    suspend fun servers(): List<PlexResource> {
        val account = settings.account.first() ?: throw PlexException("Not signed in")
        return plexTv().servers(account.token)
    }

    /** Probes the server's connections and makes the best one active. */
    suspend fun selectServer(resource: PlexResource): Boolean {
        val connection = plexTv().selectConnection(resource) ?: return false
        settings.saveServer(connection)
        mutableState.value = SessionState.Ready(settings.account.first(), serverClient(connection))
        return true
    }

    /** Direct connection without a plex.tv account (server URL + token). */
    suspend fun connectManually(url: String, token: String) {
        val trimmed = url.trim().trimEnd('/')
        val probe = serverClient(ServerConnection(trimmed, token.trim(), "", "Plex"))
        val identity = probe.identity()
        val info = runCatching { probe.serverInfo() }.getOrNull()
        val connection = ServerConnection(
            baseUrl = trimmed,
            token = token.trim(),
            machineIdentifier = identity.machineIdentifier.orEmpty(),
            name = info?.friendlyName ?: "Plex",
            isLocal = true,
        )
        settings.saveServer(connection)
        mutableState.value = SessionState.Ready(settings.account.first(), serverClient(connection))
    }

    suspend fun switchServer() {
        settings.saveServer(null)
        val account = settings.account.first()
        mutableState.value = if (account != null) SessionState.ChoosingServer(account) else SessionState.SignedOut
    }

    suspend fun signOut() {
        settings.saveServer(null)
        settings.saveAccount(null)
        mutableState.value = SessionState.SignedOut
    }

    private suspend fun serverClient(connection: ServerConnection) = PlexServerClient(http, identityProvider(), connection)
}
