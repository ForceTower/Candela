package dev.forcetower.candela.ui.detail

import dev.forcetower.candela.ui.components.safeHorizontalPadding
import dev.forcetower.candela.ui.components.PageChrome
import dev.forcetower.candela.ui.components.heroHeight
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewModelScope
import dev.forcetower.candela.appContainer
import dev.forcetower.candela.player.PlayerActivity
import dev.forcetower.candela.plex.PlexMedia
import dev.forcetower.candela.plex.PlexMetadata
import dev.forcetower.candela.plex.PlexServerClient
import dev.forcetower.candela.plex.PlexStream
import dev.forcetower.candela.ui.LocalServer
import dev.forcetower.candela.ui.Loadable
import dev.forcetower.candela.ui.MediaInfo
import dev.forcetower.candela.ui.components.Artwork
import dev.forcetower.candela.ui.components.BadgeChip
import dev.forcetower.candela.ui.components.ErrorState
import dev.forcetower.candela.ui.components.LoadingState
import dev.forcetower.candela.ui.components.scrimBrush
import dev.forcetower.candela.ui.userMessage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** [preview]: the item as the list that opened it showed it, drawn until the full item arrives. */
class DetailViewModel(private val server: PlexServerClient, private val ratingKey: String, preview: PlexMetadata? = null) : ViewModel() {
    private val mutableItem = MutableStateFlow<Loadable<PlexMetadata>>(preview?.let { Loadable.Data(it) } ?: Loadable.Loading)
    val item = mutableItem.asStateFlow()

    fun load() = viewModelScope.launch {
        // Keep what's on screen (the preview, or the item before a refresh) while loading.
        if (mutableItem.value !is Loadable.Data) mutableItem.value = Loadable.Loading
        mutableItem.value = runCatching { server.metadata(ratingKey) ?: error("Item not found") }
            .fold({ Loadable.Data(it) }, { if (mutableItem.value is Loadable.Data) mutableItem.value else Loadable.Error(it.userMessage()) })
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DetailScreen(vm: DetailViewModel, onBack: () -> Unit) {
    val server = LocalServer.current
    val context = LocalContext.current
    val capabilities = context.appContainer.capabilities
    val state by vm.item.collectAsStateWithLifecycle()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    // Refresh on every resume so the resume point reflects what was just watched.
    LaunchedEffect(Unit) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { vm.load() }
    }

    when (val s = state) {
        Loadable.Loading -> LoadingState()
        is Loadable.Error -> ErrorState(s.message, onRetry = { vm.load() })
        is Loadable.Data -> {
            val item = s.value
            var mediaIndex by rememberSaveable(item.ratingKey) { mutableIntStateOf(0) }
            val media = item.media.getOrNull(mediaIndex)
            val background = MaterialTheme.colorScheme.background
            val isEpisode = item.type == "episode"

            Box(Modifier.fillMaxSize()) {
                Column(
                    Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .navigationBarsPadding(),
                ) {
                    Box(Modifier.fillMaxWidth().height(heroHeight())) {
                        Artwork(server.imageUrl(if (isEpisode) item.thumb ?: item.art else item.art ?: item.thumb, 1280, 800), Modifier.fillMaxSize())
                        Box(Modifier.fillMaxSize().background(scrimBrush(background)))
                    }
                    Row(Modifier.safeHorizontalPadding().padding(horizontal = 16.dp).offset(y = (-56).dp)) {
                        if (!isEpisode) {
                            Artwork(
                                server.imageUrl(item.thumb, 300, 450),
                                Modifier.width(110.dp).aspectRatio(2f / 3f).clip(RoundedCornerShape(12.dp)),
                            )
                            Spacer(Modifier.width(16.dp))
                        }
                        Column(Modifier.weight(1f).align(Alignment.Bottom)) {
                            if (isEpisode && item.grandparentTitle != null) {
                                Text(item.grandparentTitle!!, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                            }
                            Text(item.title, style = MaterialTheme.typography.headlineSmall)
                            Text(
                                listOfNotNull(
                                    if (isEpisode) item.subtitle else item.year?.toString(),
                                    MediaInfo.duration(media?.duration ?: item.duration),
                                    item.contentRating,
                                ).joinToString(" · "),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    Column(Modifier.safeHorizontalPadding().padding(horizontal = 16.dp).offset(y = (-40).dp)) {
                        if (media != null) {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                MediaInfo.badges(media, capabilities).forEach { BadgeChip(it) }
                            }
                            Spacer(Modifier.height(16.dp))
                        }

                        val offset = item.viewOffset ?: 0L
                        val canResume = offset > 0 && (item.duration ?: 0L) > 0
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = { PlayerActivity.start(context, item.ratingKey, mediaIndex, if (canResume) offset else 0L) },
                                enabled = media != null,
                            ) {
                                Icon(Icons.Default.PlayArrow, null)
                                Spacer(Modifier.width(6.dp))
                                Text(if (canResume) "Resume ${MediaInfo.timestamp(offset)}" else "Play")
                            }
                            if (canResume) {
                                OutlinedButton(onClick = { PlayerActivity.start(context, item.ratingKey, mediaIndex, 0L) }) {
                                    Icon(Icons.Default.Replay, null)
                                    Spacer(Modifier.width(6.dp))
                                    Text("From start")
                                }
                            }
                        }

                        if (item.media.size > 1) {
                            Spacer(Modifier.height(16.dp))
                            Text("Version", style = MaterialTheme.typography.titleSmall)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                item.media.forEachIndexed { index, m ->
                                    FilterChip(
                                        selected = index == mediaIndex,
                                        onClick = { mediaIndex = index },
                                        label = { Text(versionLabel(m)) },
                                    )
                                }
                            }
                        }

                        item.summary?.takeIf { it.isNotBlank() }?.let {
                            Spacer(Modifier.height(16.dp))
                            Text(it, style = MaterialTheme.typography.bodyMedium)
                        }

                        if (media != null) {
                            Spacer(Modifier.height(24.dp))
                            TechnicalDetails(media)
                        }
                    }
                }
                PageChrome(onBack)
            }
        }
    }
}

private fun versionLabel(media: PlexMedia) = listOfNotNull(
    MediaInfo.resolution(media),
    media.videoCodec?.uppercase(),
    MediaInfo.fileSize(media.parts.firstOrNull()?.size),
).joinToString(" · ")

@Composable
private fun TechnicalDetails(media: PlexMedia) {
    val part = media.parts.firstOrNull() ?: return
    val streams = part.streams
    Text("Technical details", style = MaterialTheme.typography.titleMedium)
    Spacer(Modifier.height(8.dp))
    streams.filter { it.isVideo }.forEach { DetailLine("Video", videoLine(it)) }
    streams.filter { it.isAudio }.forEach { DetailLine("Audio", listOfNotNull(it.language, MediaInfo.audioLabel(it), it.title).joinToString(" · ")) }
    streams.filter { it.isSubtitle }.forEach {
        DetailLine("Subtitle", listOfNotNull(it.language, it.codec?.uppercase(), it.title, if (it.forced) "Forced" else null, if (it.isExternal) "External" else null).joinToString(" · "))
    }
    HorizontalDivider(Modifier.padding(vertical = 8.dp))
    DetailLine("File", listOfNotNull(part.container?.uppercase(), MediaInfo.fileSize(part.size), media.bitrate?.let { "${it / 1000} Mbps" }).joinToString(" · "))
}

private fun videoLine(stream: PlexStream): String = listOfNotNull(
    stream.width?.let { w -> stream.height?.let { h -> "${w}x$h" } },
    stream.codec?.uppercase(),
    stream.profile,
    stream.bitDepth?.let { "$it-bit" },
    stream.frameRate?.let { "%.3f fps".format(it) },
    if (stream.doviPresent) "Dolby Vision P${stream.doviProfile}${if (stream.doviElPresent) " (EL)" else ""}" else null,
    stream.colorTrc,
).joinToString(" · ")

@Composable
private fun DetailLine(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(72.dp))
        Text(value, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
    }
}
