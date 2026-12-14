package dev.forcetower.candela.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import dev.forcetower.candela.player.dovi.DolbyVisionSession
import dev.forcetower.candela.ui.MediaInfo
import kotlinx.coroutines.delay

@Composable
fun PlayerScreen(vm: PlayerViewModel, onBack: () -> Unit) {
    val exo = vm.player.exoPlayer
    val ui by vm.ui.collectAsStateWithLifecycle()
    val tracks by vm.tracks.collectAsStateWithLifecycle()

    var controlsVisible by remember { mutableStateOf(true) }
    var showInfo by remember { mutableStateOf(false) }
    var showTracks by remember { mutableStateOf(false) }
    var isPlaying by remember { mutableStateOf(exo.isPlaying) }
    var buffering by remember { mutableStateOf(true) }
    var position by remember { mutableLongStateOf(0L) }
    var duration by remember { mutableLongStateOf(0L) }
    var lastInteraction by remember { mutableLongStateOf(System.currentTimeMillis()) }

    DisposableEffect(exo) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
            }

            override fun onPlaybackStateChanged(state: Int) {
                buffering = state == Player.STATE_BUFFERING || state == Player.STATE_IDLE
            }
        }
        exo.addListener(listener)
        onDispose { exo.removeListener(listener) }
    }
    LaunchedEffect(exo) {
        while (true) {
            position = exo.currentPosition
            duration = exo.duration.takeIf { it != C.TIME_UNSET } ?: 0L
            vm.player.diagnostics.refresh(exo.videoDecoderCounters?.droppedBufferCount)
            delay(500)
        }
    }
    // Auto-hide controls while playing.
    LaunchedEffect(controlsVisible, isPlaying, lastInteraction, showTracks) {
        if (controlsVisible && isPlaying && !showTracks) {
            delay(4_000)
            controlsVisible = false
        }
    }
    fun touch() {
        lastInteraction = System.currentTimeMillis()
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = {
                        controlsVisible = !controlsVisible
                        touch()
                    },
                    onDoubleTap = { offset ->
                        if (offset.x < size.width / 2) exo.seekBack() else exo.seekForward()
                        touch()
                    },
                )
            },
    ) {
        AndroidView(
            factory = { context ->
                PlayerView(context).apply {
                    useController = false
                    setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
                    resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                    keepScreenOn = true
                    player = exo
                }
            },
            update = { view ->
                view.subtitleView?.setBottomPaddingFraction(
                    if (controlsVisible) 0.16f else androidx.media3.ui.SubtitleView.DEFAULT_BOTTOM_PADDING_FRACTION,
                )
            },
            onRelease = { it.player = null },
            modifier = Modifier.fillMaxSize(),
        )

        if (buffering && ui.error == null) {
            CircularProgressIndicator(Modifier.align(Alignment.Center).size(56.dp), color = Color.White)
        }

        AnimatedVisibility(controlsVisible || ui.error != null, enter = fadeIn(), exit = fadeOut()) {
            Controls(
                title = ui.title,
                subtitle = ui.subtitle,
                isPlaying = isPlaying,
                showCenterButtons = !buffering,
                position = position,
                duration = duration,
                onBack = onBack,
                onPlayPause = {
                    if (exo.isPlaying) exo.pause() else exo.play()
                    touch()
                },
                onSeekBack = {
                    exo.seekBack()
                    touch()
                },
                onSeekForward = {
                    exo.seekForward()
                    touch()
                },
                onSeek = {
                    exo.seekTo(it)
                    touch()
                },
                onInfo = {
                    showInfo = !showInfo
                    touch()
                },
                onTracks = { showTracks = true },
            )
        }

        AnimatedVisibility(showTracks, enter = fadeIn(), exit = fadeOut()) {
            TrackPanel(
                menu = tracks,
                onSelect = { option, type ->
                    vm.select(option, type)
                    showTracks = false
                },
                onDismiss = { showTracks = false },
            )
        }

        if (showInfo) {
            val diagnostics by vm.player.diagnostics.snapshot.collectAsStateWithLifecycle()
            InfoOverlay(diagnostics, bufferedMs = exo.totalBufferedDuration, Modifier.align(Alignment.TopEnd))
        }

        ui.error?.let { message ->
            Surface(
                color = Color.Black.copy(alpha = 0.85f),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.align(Alignment.Center).widthIn(max = 480.dp).padding(24.dp),
            ) {
                Column(Modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Can't play this video", style = MaterialTheme.typography.titleLarge, color = Color.White)
                    Spacer(Modifier.size(8.dp))
                    Text(message, style = MaterialTheme.typography.bodyMedium, color = Color.White.copy(alpha = 0.8f))
                    Spacer(Modifier.size(16.dp))
                    Button(onClick = onBack) { Text("Close") }
                }
            }
        }
    }

}

@Composable
private fun Controls(
    title: String,
    subtitle: String?,
    isPlaying: Boolean,
    showCenterButtons: Boolean,
    position: Long,
    duration: Long,
    onBack: () -> Unit,
    onPlayPause: () -> Unit,
    onSeekBack: () -> Unit,
    onSeekForward: () -> Unit,
    onSeek: (Long) -> Unit,
    onInfo: () -> Unit,
    onTracks: () -> Unit,
) {
    Box(
        Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(0f to Color.Black.copy(alpha = 0.7f), 0.3f to Color.Transparent, 0.7f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.8f)))
            .windowInsetsPadding(WindowInsets.safeDrawing),
    ) {
        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Color.White) }
            Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                subtitle?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.75f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            IconButton(onClick = onTracks) { Icon(Icons.Default.Subtitles, "Audio and subtitles", tint = Color.White) }
            IconButton(onClick = onInfo) { Icon(Icons.Default.Info, "Playback info", tint = Color.White) }
        }

        if (showCenterButtons) {
            Row(Modifier.align(Alignment.Center), horizontalArrangement = Arrangement.spacedBy(40.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onSeekBack, modifier = Modifier.size(56.dp)) {
                    Icon(Icons.Default.Replay10, "Back 10 seconds", tint = Color.White, modifier = Modifier.size(36.dp))
                }
                IconButton(
                    onClick = onPlayPause,
                    modifier = Modifier.size(80.dp),
                    colors = IconButtonDefaults.iconButtonColors(containerColor = Color.White.copy(alpha = 0.15f)),
                ) {
                    Icon(if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow, if (isPlaying) "Pause" else "Play", tint = Color.White, modifier = Modifier.size(48.dp))
                }
                IconButton(onClick = onSeekForward, modifier = Modifier.size(56.dp)) {
                    Icon(Icons.Default.Forward10, "Forward 10 seconds", tint = Color.White, modifier = Modifier.size(36.dp))
                }
            }
        }

        SeekBar(position, duration, onSeek, Modifier.align(Alignment.BottomCenter).padding(horizontal = 16.dp, vertical = 8.dp))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SeekBar(position: Long, duration: Long, onSeek: (Long) -> Unit, modifier: Modifier = Modifier) {
    var dragging by remember { mutableStateOf(false) }
    var dragValue by remember { mutableFloatStateOf(0f) }
    val fraction = if (duration > 0) position.toFloat() / duration else 0f
    val shownPosition = if (dragging) (dragValue * duration).toLong() else position
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(MediaInfo.timestamp(shownPosition), color = Color.White, style = MaterialTheme.typography.labelMedium, fontFamily = FontFamily.Monospace)
        Slider(
            value = if (dragging) dragValue else fraction,
            onValueChange = {
                dragging = true
                dragValue = it
            },
            onValueChangeFinished = {
                onSeek((dragValue * duration).toLong())
                dragging = false
            },
            colors = SliderDefaults.colors(inactiveTrackColor = Color.White.copy(alpha = 0.3f)),
            modifier = Modifier.weight(1f).padding(horizontal = 12.dp),
        )
        Text(
            "-" + MediaInfo.timestamp((duration - shownPosition).coerceAtLeast(0)),
            color = Color.White,
            style = MaterialTheme.typography.labelMedium,
            fontFamily = FontFamily.Monospace,
        )
    }
}

@Composable
private fun InfoOverlay(d: dev.forcetower.candela.player.DiagnosticsSnapshot, bufferedMs: Long, modifier: Modifier = Modifier) {
    val video = d.videoFormat
    val audio = d.audioFormat
    val dv = d.dolbyVision
    val hdr = when (dv.state) {
        DolbyVisionSession.State.CONVERTED_HDR10_PLUS ->
            if ((dv.stats?.nativeHdr10PlusUnits?.get() ?: 0L) > 0L) {
                "Dolby Vision P${dv.profile} → HDR10 base + studio HDR10+"
            } else {
                "Dolby Vision P${dv.profile} → HDR10+ (${dv.stats?.hdr10PlusInjected ?: 0} frames)"
            }
        DolbyVisionSession.State.CONVERTED_HDR10 -> "Dolby Vision P${dv.profile} → HDR10"
        DolbyVisionSession.State.NATIVE -> "Dolby Vision (native)"
        DolbyVisionSession.State.UNSUPPORTED -> "Dolby Vision P${dv.profile} (unsupported)"
        DolbyVisionSession.State.NONE -> when (video?.colorInfo?.colorTransfer) {
            C.COLOR_TRANSFER_ST2084 -> "HDR10 / HDR10+"
            C.COLOR_TRANSFER_HLG -> "HLG"
            else -> "SDR"
        }
    }
    val lines = listOfNotNull(
        "Video" to listOfNotNull(video?.let { "${it.width}x${it.height}" }, video?.codecs ?: video?.sampleMimeType, video?.frameRate?.takeIf { it > 0 }?.let { "%.3f fps".format(it) }).joinToString(" · "),
        "Decoder" to (d.videoDecoder ?: "—"),
        "HDR" to hdr,
        dv.stats?.lastLevel1?.let { "Shot" to "L1 min ${it.minPq} max ${it.maxPq} avg ${it.avgPq}" },
        "Audio" to listOfNotNull(audio?.sampleMimeType?.substringAfter('/'), audio?.channelCount?.let { MediaInfo.channelLayout(it) }).joinToString(" "),
        "Decoder" to (d.audioDecoder ?: "—"),
        "Output" to (d.audioOutputDescription ?: "—"),
        "Buffer" to "%.1f s".format(bufferedMs / 1000.0),
        "Dropped" to d.droppedFrames.toString(),
    )
    Surface(
        color = Color.Black.copy(alpha = 0.75f),
        contentColor = Color.White,
        shape = RoundedCornerShape(12.dp),
        modifier = modifier.windowInsetsPadding(WindowInsets.safeDrawing).padding(top = 64.dp, end = 16.dp).widthIn(max = 420.dp),
    ) {
        Column(Modifier.padding(12.dp)) {
            lines.forEach { (label, value) ->
                Row {
                    Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.width(64.dp))
                    Text(value, style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace)
                }
            }
        }
    }
}

/** Two-column audio / subtitle picker, sized for landscape. */
@Composable
private fun TrackPanel(menu: TrackMenu, onSelect: (TrackOption, Int) -> Unit, onDismiss: () -> Unit) {
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.55f))
            .pointerInput(Unit) { detectTapGestures { onDismiss() } },
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainer,
            shape = RoundedCornerShape(24.dp),
            modifier = Modifier
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(24.dp)
                .widthIn(max = 980.dp)
                .fillMaxHeight(0.85f)
                .pointerInput(Unit) { detectTapGestures { } },
        ) {
            Row(Modifier.padding(vertical = 8.dp)) {
                TrackColumn("Audio", menu.audio, Modifier.weight(1f)) { onSelect(it, C.TRACK_TYPE_AUDIO) }
                TrackColumn("Subtitles", menu.subtitles, Modifier.weight(1f)) { onSelect(it, C.TRACK_TYPE_TEXT) }
            }
        }
    }
}

@Composable
private fun TrackColumn(title: String, options: List<TrackOption>, modifier: Modifier, onSelect: (TrackOption) -> Unit) {
    LazyColumn(modifier) {
        item { SheetHeader(title) }
        items(options) { option -> TrackRow(option) { onSelect(option) } }
    }
}

@Composable
private fun SheetHeader(title: String) {
    Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(start = 24.dp, top = 16.dp, bottom = 4.dp))
}

@Composable
private fun TrackRow(option: TrackOption, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(option.label) },
        supportingContent = option.detail?.takeIf { it.isNotEmpty() }?.let { { Text(it) } },
        trailingContent = if (option.selected) {
            { Icon(Icons.Default.Check, "Selected", tint = MaterialTheme.colorScheme.primary) }
        } else {
            null
        },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier.clickable(onClick = onClick),
    )
}
