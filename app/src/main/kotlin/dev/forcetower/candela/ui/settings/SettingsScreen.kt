package dev.forcetower.candela.ui.settings

import android.view.Display
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.forcetower.candela.BuildConfig
import dev.forcetower.candela.appContainer
import dev.forcetower.candela.player.DolbyAudioDecoder
import dev.forcetower.candela.player.DolbyVisionMode
import dev.forcetower.candela.ui.LocalServer
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(onBack: () -> Unit) {
    val container = LocalContext.current.appContainer
    val settings by container.playbackSettings.collectAsStateWithLifecycle()
    val capabilities = container.capabilities
    val server = LocalServer.current
    val scope = rememberCoroutineScope()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState()),
        ) {
            Header("Dolby Vision")
            Choice(
                "Automatic",
                if (capabilities.hasDolbyVisionDecoder) "Native Dolby Vision on this device" else "Converted to HDR10+ (this device has no Dolby Vision decoder)",
                settings.dolbyVisionMode == DolbyVisionMode.AUTO,
            ) { scope.launch { container.settings.updatePlayback { it.copy(dolbyVisionMode = DolbyVisionMode.AUTO) } } }
            Choice(
                "Always HDR10+",
                "Convert profile 7 / 8 to HDR10+ dynamic metadata",
                settings.dolbyVisionMode == DolbyVisionMode.HDR10_PLUS,
            ) { scope.launch { container.settings.updatePlayback { it.copy(dolbyVisionMode = DolbyVisionMode.HDR10_PLUS) } } }
            Choice(
                "HDR10 base layer",
                "Static HDR10 metadata only",
                settings.dolbyVisionMode == DolbyVisionMode.HDR10,
            ) { scope.launch { container.settings.updatePlayback { it.copy(dolbyVisionMode = DolbyVisionMode.HDR10) } } }

            Header("Dolby audio decoder")
            Choice(
                "Automatic",
                if (capabilities.hasAtmosCapableDolbyDecoder) "Device decoder — renders Atmos height channels" else "FFmpeg — this device's Dolby decoder can't render Atmos",
                settings.dolbyAudioDecoder == DolbyAudioDecoder.AUTO,
            ) { scope.launch { container.settings.updatePlayback { it.copy(dolbyAudioDecoder = DolbyAudioDecoder.AUTO) } } }
            Choice("Device", "Use the phone's Dolby decoder", settings.dolbyAudioDecoder == DolbyAudioDecoder.DEVICE) {
                scope.launch { container.settings.updatePlayback { it.copy(dolbyAudioDecoder = DolbyAudioDecoder.DEVICE) } }
            }
            Choice("FFmpeg", "Decode the full channel bed in software", settings.dolbyAudioDecoder == DolbyAudioDecoder.FFMPEG) {
                scope.launch { container.settings.updatePlayback { it.copy(dolbyAudioDecoder = DolbyAudioDecoder.FFMPEG) } }
            }

            Header("Video")
            ListItem(
                headlineContent = { Text("Software decoding fallback") },
                supportingContent = { Text("Use FFmpeg for video the hardware can't decode") },
                trailingContent = {
                    Switch(
                        checked = settings.softwareVideoFallback,
                        onCheckedChange = { checked -> scope.launch { container.settings.updatePlayback { it.copy(softwareVideoFallback = checked) } } },
                    )
                },
            )

            Header("This device")
            Info("Dolby Vision decoder", capabilities.dolbyVisionDecoders.joinToString().ifEmpty { "None" })
            Info("Atmos (JOC) decoder", capabilities.atmosCapableDolbyDecoders.joinToString().ifEmpty { "None" })
            Info("Display HDR", hdrTypes(capabilities.displayHdrTypes))

            Header("Server")
            Info(server.connection.name, server.connection.baseUrl + if (server.connection.isRelay) " (relay)" else "")
            ListItem(
                headlineContent = { Text("Switch server") },
                modifier = Modifier.clickable { scope.launch { container.session.switchServer() } },
            )
            ListItem(
                headlineContent = { Text("Sign out", color = MaterialTheme.colorScheme.error) },
                modifier = Modifier.clickable { scope.launch { container.session.signOut() } },
            )
            HorizontalDivider()
            Info("Candela", "Version ${BuildConfig.VERSION_NAME}")
        }
    }
}

private fun hdrTypes(types: Set<Int>): String = types.mapNotNull {
    when (it) {
        Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION -> "Dolby Vision"
        Display.HdrCapabilities.HDR_TYPE_HDR10 -> "HDR10"
        Display.HdrCapabilities.HDR_TYPE_HLG -> "HLG"
        Display.HdrCapabilities.HDR_TYPE_HDR10_PLUS -> "HDR10+"
        else -> null
    }
}.joinToString().ifEmpty { "SDR" }

@Composable
private fun Header(title: String) {
    Text(
        title,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, top = 24.dp, bottom = 4.dp),
    )
}

@Composable
private fun Choice(title: String, subtitle: String, selected: Boolean, onSelect: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .selectable(selected = selected, onClick = onSelect, role = Role.RadioButton)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Column(Modifier.padding(start = 16.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun Info(title: String, value: String) {
    ListItem(headlineContent = { Text(title) }, supportingContent = { Text(value) })
}
