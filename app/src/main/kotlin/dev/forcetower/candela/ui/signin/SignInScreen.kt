package dev.forcetower.candela.ui.signin

import android.content.Intent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dev.forcetower.candela.R
import dev.forcetower.candela.data.SessionRepository
import dev.forcetower.candela.ui.containerViewModel
import dev.forcetower.candela.ui.userMessage
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

sealed interface SignInUi {
    data object Idle : SignInUi

    data object Working : SignInUi

    data class WaitingForApproval(val authUrl: String) : SignInUi

    data class Failed(val message: String) : SignInUi
}

class SignInViewModel(private val session: SessionRepository) : ViewModel() {
    private val mutableUi = MutableStateFlow<SignInUi>(SignInUi.Idle)
    val ui = mutableUi.asStateFlow()
    private var job: Job? = null

    fun startPlexSignIn(openBrowser: (String) -> Unit) {
        job?.cancel()
        job = viewModelScope.launch {
            mutableUi.value = SignInUi.Working
            runCatching {
                val plexTv = session.plexTv()
                val pin = plexTv.createPin()
                val url = plexTv.authUrl(pin)
                mutableUi.value = SignInUi.WaitingForApproval(url)
                openBrowser(url)
                plexTv.awaitAuthToken(pin) ?: error("Sign-in timed out")
            }.onSuccess { token ->
                session.onSignedIn(token)
            }.onFailure {
                mutableUi.value = SignInUi.Failed(it.userMessage())
            }
        }
    }

    fun connectManually(url: String, token: String) {
        job?.cancel()
        job = viewModelScope.launch {
            mutableUi.value = SignInUi.Working
            runCatching { session.connectManually(url, token) }
                .onFailure { mutableUi.value = SignInUi.Failed(it.userMessage()) }
        }
    }
}

@Composable
fun SignInScreen() {
    val vm = containerViewModel { SignInViewModel(it.session) }
    val ui by vm.ui.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var manual by rememberSaveable { mutableStateOf(false) }
    val openBrowser = remember(context) {
        { url: String -> context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri())) }
    }

    Column(
        Modifier
            .fillMaxSize()
            .systemBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Image(painterResource(R.drawable.ic_launcher_foreground), null, Modifier.size(120.dp))
        Text("Candela", style = MaterialTheme.typography.displaySmall)
        Spacer(Modifier.height(8.dp))
        Text(
            "Your Plex library with Dolby Vision, HDR10+, Atmos, TrueHD and DTS — no codec packs.",
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(40.dp))

        when (val state = ui) {
            SignInUi.Working -> CircularProgressIndicator()
            is SignInUi.WaitingForApproval -> {
                CircularProgressIndicator()
                Spacer(Modifier.height(16.dp))
                Text("Approve Candela in the browser, then come back here.", textAlign = TextAlign.Center)
                TextButton(onClick = { openBrowser(state.authUrl) }) { Text("Open browser again") }
            }
            else -> {
                Button(onClick = { vm.startPlexSignIn(openBrowser) }, modifier = Modifier.fillMaxWidth()) {
                    Text("Sign in with Plex")
                }
                if (state is SignInUi.Failed) {
                    Spacer(Modifier.height(12.dp))
                    Text(state.message, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
                }
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = { manual = !manual }, modifier = Modifier.fillMaxWidth()) {
                    Text("Connect to a server manually")
                }
            }
        }

        AnimatedVisibility(manual && ui !is SignInUi.Working) {
            ManualConnect(onConnect = vm::connectManually)
        }
    }
}

@Composable
private fun ManualConnect(onConnect: (String, String) -> Unit) {
    var url by rememberSaveable { mutableStateOf("http://") }
    var token by rememberSaveable { mutableStateOf("") }
    Column(Modifier.padding(top = 16.dp)) {
        OutlinedTextField(
            value = url,
            onValueChange = { url = it },
            label = { Text("Server URL") },
            placeholder = { Text("http://192.168.1.10:32400") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = token,
            onValueChange = { token = it },
            label = { Text("Plex token") },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(12.dp))
        Button(
            onClick = { onConnect(url, token) },
            enabled = url.length > 8 && token.isNotBlank(),
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Connect") }
    }
}
