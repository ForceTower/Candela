package dev.forcetower.candela.ui.settings

import dev.forcetower.candela.data.LocalNetworkAccess
import dev.forcetower.candela.ui.components.listPadding
import dev.forcetower.candela.ui.components.FadingTopAppBar
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.WindowInsets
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
import dev.forcetower.candela.data.EpisodeEndAction
import dev.forcetower.candela.data.PlayerPreferences
import dev.forcetower.candela.data.SubtitleColor
import dev.forcetower.candela.data.SubtitleEdge
import dev.forcetower.candela.data.SubtitleMode
import dev.forcetower.candela.data.SubtitleSize
import dev.forcetower.candela.data.VideoZoom
import dev.forcetower.candela.player.Languages
import dev.forcetower.candela.ui.LocalServer
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val container = context.appContainer
    val settings by container.playbackSettings.collectAsStateWithLifecycle()
    val player by container.playerPreferences.collectAsStateWithLifecycle()
    val capabilities = container.capabilities
    val server = LocalServer.current
    val scope = rememberCoroutineScope()

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            FadingTopAppBar(
                title = { Text("Settings") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
    ) { padding ->
        // Scrolls under the bars: the padding is inside the scrolling content.
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(listPadding(padding)),
        ) {
            fun updatePlayer(transform: (PlayerPreferences) -> PlayerPreferences) {
                scope.launch { container.settings.updatePlayer(transform) }
            }

            Header("Playback")
            Toggle("Skip intros", "Jump past an intro when playback reaches it", player.skipIntros) { on -> updatePlayer { it.copy(skipIntros = on) } }
            Toggle("Skip credits", "Jump past credits; at an episode's end, go to the next one", player.skipCredits) { on -> updatePlayer { it.copy(skipCredits = on) } }
            Picker(
                "Up next countdown",
                PlayerPreferences.UP_NEXT_CHOICES.map { it to if (it == 0) "Off" else "$it seconds" },
                player.upNextSeconds,
            ) { seconds -> updatePlayer { it.copy(upNextSeconds = seconds) } }
            Picker(
                "When an episode ends",
                listOf(EpisodeEndAction.PLAY_NEXT to "Play the next episode", EpisodeEndAction.RETURN_TO_SHOW to "Go back to the show"),
                player.episodeEnd,
            ) { action -> updatePlayer { it.copy(episodeEnd = action) } }

            Picker("Zoom", VideoZoom.entries.map { it to it.label }, player.defaultZoom) { zoom -> updatePlayer { it.copy(defaultZoom = zoom) } }

            Header("Audio and subtitles")
            val languages = listOf<String?>(null) + Languages.choices()
            Picker(
                "Audio language",
                languages.map { it to (it?.let(Languages::displayName) ?: "The file's own (Plex's choice)") },
                settings.preferredAudioLanguage,
            ) { language -> scope.launch { container.settings.updatePlayback { it.copy(preferredAudioLanguage = language) } } }
            Picker(
                "Subtitles",
                listOf(
                    SubtitleMode.OFF to "Off",
                    SubtitleMode.FORCED_ONLY to "Forced only",
                    SubtitleMode.FOREIGN_AUDIO to "When the audio is in another language",
                    SubtitleMode.ALWAYS to "Always",
                ),
                player.subtitleMode,
            ) { mode -> updatePlayer { it.copy(subtitleMode = mode) } }
            Picker(
                "Subtitle language",
                languages.map { it to (it?.let(Languages::displayName) ?: "This device's (${Languages.displayName(java.util.Locale.getDefault().language)})") },
                settings.preferredSubtitleLanguage,
            ) { language -> scope.launch { container.settings.updatePlayback { it.copy(preferredSubtitleLanguage = language) } } }
            Picker("Subtitle size", SubtitleSize.entries.map { it to it.label }, player.subtitleSize) { size -> updatePlayer { it.copy(subtitleSize = size) } }
            Picker("Subtitle colour", SubtitleColor.entries.map { it to it.label }, player.subtitleColor) { color -> updatePlayer { it.copy(subtitleColor = color) } }
            Picker("Subtitle style", SubtitleEdge.entries.map { it to it.label }, player.subtitleEdge) { edge -> updatePlayer { it.copy(subtitleEdge = edge) } }
            val remembered by container.settings.trackMemoryCount.collectAsStateWithLifecycle(0)
            ListItem(
                headlineContent = { Text("Forget audio, subtitle and zoom choices") },
                supportingContent = {
                    Text(
                        when (remembered) {
                            0 -> "Nothing remembered yet"
                            1 -> "Kept for 1 show or movie"
                            else -> "Kept for $remembered shows and movies"
                        },
                    )
                },
                modifier = Modifier.clickable(enabled = remembered > 0) { scope.launch { container.settings.clearTrackMemory() } },
            )
            Text(
                "Audio, subtitles and zoom picked in the player are kept for the rest of the show's episodes.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )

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
            Info(
                server.connection.name,
                server.connection.baseUrl + when {
                    server.connection.isRelay -> " (Plex relay)"
                    server.connection.isLocal -> " (local network)"
                    else -> " (internet)"
                },
            )
            if (LocalNetworkAccess.isRequired(context)) {
                val granted = LocalNetworkAccess.isGranted(context)
                ListItem(
                    headlineContent = { Text("Local network access") },
                    supportingContent = {
                        Text(if (granted) "Allowed: the server is used on your Wi-Fi when it's there" else "Not allowed: the server is only reached over the internet. Tap to allow.")
                    },
                    modifier = Modifier.clickable(enabled = !granted) {
                        context.startActivity(
                            android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                                .setData(android.net.Uri.fromParts("package", context.packageName, null)),
                        )
                    },
                )
            }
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

@Composable
private fun Toggle(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = { Text(subtitle) },
        trailingContent = { Switch(checked = checked, onCheckedChange = onChange) },
        modifier = Modifier.clickable { onChange(!checked) },
    )
}

/** A setting with a few values: shows the current one, picks in a dialog. */
@Composable
private fun <T> Picker(title: String, options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = { Text(options.firstOrNull { it.first == selected }?.second ?: "") },
        modifier = Modifier.clickable { open = true },
    )
    if (open) {
        AlertDialog(
            onDismissRequest = { open = false },
            title = { Text(title) },
            text = {
                LazyColumn(Modifier.heightIn(max = 420.dp)) {
                    items(options) { (value, label) ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .selectable(
                                    selected = value == selected,
                                    onClick = {
                                        onSelect(value)
                                        open = false
                                    },
                                    role = Role.RadioButton,
                                )
                                .padding(vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = value == selected, onClick = null)
                            Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(start = 16.dp))
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { open = false }) { Text("Close") } },
        )
    }
}
