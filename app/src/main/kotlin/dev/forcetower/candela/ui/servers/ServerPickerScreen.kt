package dev.forcetower.candela.ui.servers

import dev.forcetower.candela.ui.components.listPadding
import dev.forcetower.candela.ui.components.FadingTopAppBar
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dev.forcetower.candela.data.SessionRepository
import dev.forcetower.candela.plex.PlexResource
import dev.forcetower.candela.ui.Loadable
import dev.forcetower.candela.ui.components.ErrorState
import dev.forcetower.candela.ui.components.LoadingState
import dev.forcetower.candela.ui.containerViewModel
import dev.forcetower.candela.ui.userMessage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class ServerPickerUi(
    val servers: Loadable<List<PlexResource>> = Loadable.Loading,
    val connecting: String? = null,
    val failed: Set<String> = emptySet(),
)

class ServerPickerViewModel(private val session: SessionRepository) : ViewModel() {
    private val mutableUi = MutableStateFlow(ServerPickerUi())
    val ui = mutableUi.asStateFlow()

    init {
        load()
    }

    fun load() = viewModelScope.launch {
        mutableUi.value = ServerPickerUi()
        mutableUi.value = runCatching { session.servers() }.fold(
            onSuccess = { ServerPickerUi(Loadable.Data(it.sortedWith(compareByDescending<PlexResource> { r -> r.owned }.thenByDescending { r -> r.presence }.thenBy { r -> r.name }))) },
            onFailure = { ServerPickerUi(Loadable.Error(it.userMessage())) },
        )
    }

    fun select(resource: PlexResource) = viewModelScope.launch {
        mutableUi.value = mutableUi.value.copy(connecting = resource.clientIdentifier)
        val ok = runCatching { session.selectServer(resource) }.getOrDefault(false)
        mutableUi.value = mutableUi.value.copy(
            connecting = null,
            failed = if (ok) mutableUi.value.failed else mutableUi.value.failed + resource.clientIdentifier,
        )
    }

    fun signOut() = viewModelScope.launch { session.signOut() }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ServerPickerScreen() {
    val vm = containerViewModel { ServerPickerViewModel(it.session) }
    val ui by vm.ui.collectAsStateWithLifecycle()
    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            FadingTopAppBar(
                title = { Text("Choose a server") },
                actions = {
                    IconButton(onClick = { vm.signOut() }) { Icon(Icons.AutoMirrored.Filled.Logout, "Sign out") }
                },
            )
        },
    ) { padding ->
        when (val servers = ui.servers) {
            Loadable.Loading -> LoadingState(Modifier.padding(padding))
            is Loadable.Error -> ErrorState(servers.message, Modifier.padding(padding), onRetry = { vm.load() })
            is Loadable.Data -> {
                if (servers.value.isEmpty()) {
                    ErrorState("No Plex Media Servers on this account.", Modifier.padding(padding), onRetry = { vm.load() })
                } else {
                    LazyColumn(Modifier.fillMaxSize(), contentPadding = listPadding(padding)) {
                        items(servers.value, key = { it.clientIdentifier }) { server ->
                            val failed = server.clientIdentifier in ui.failed
                            ListItem(
                                headlineContent = { Text(server.name) },
                                supportingContent = {
                                    Text(
                                        when {
                                            failed -> "Couldn't reach this server"
                                            !server.presence -> if (server.owned) "Your server · offline" else "Shared with you · offline"
                                            server.owned -> "Your server · ${server.platform.orEmpty()}"
                                            else -> "Shared with you"
                                        },
                                        color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                },
                                leadingContent = { Icon(Icons.Default.Dns, null) },
                                trailingContent = {
                                    if (ui.connecting == server.clientIdentifier) CircularProgressIndicator(Modifier.size(24.dp))
                                },
                                modifier = Modifier.clickable(enabled = ui.connecting == null) { vm.select(server) },
                            )
                        }
                    }
                }
            }
        }
    }
}
