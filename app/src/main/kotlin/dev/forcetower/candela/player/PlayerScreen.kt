package dev.forcetower.candela.player

import androidx.compose.foundation.border
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.filled.BrightnessMedium
import androidx.compose.foundation.layout.height
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.gestures.awaitTouchSlopOrCancellation
import kotlin.math.abs
import androidx.compose.material.icons.filled.KeyboardDoubleArrowRight
import androidx.compose.material.icons.filled.KeyboardDoubleArrowLeft
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.Image
import android.graphics.Bitmap
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.BorderStroke
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.aspectRatio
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
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.SkipNext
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
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.TextButton
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.C
import androidx.media3.common.Player
import coil3.compose.AsyncImage
import dev.forcetower.candela.data.VideoZoom
import dev.forcetower.candela.player.dovi.DolbyVisionSession
import dev.forcetower.candela.ui.MediaInfo
import kotlinx.coroutines.delay

@Composable
fun PlayerScreen(
    vm: PlayerViewModel,
    inPictureInPicture: Boolean,
    onVideoBounds: (android.graphics.Rect) -> Unit,
    onBack: () -> Unit,
) {
    val exo = vm.player.exoPlayer
    val ui by vm.ui.collectAsStateWithLifecycle()
    val tracks by vm.tracks.collectAsStateWithLifecycle()
    val prompts by vm.prompts.collectAsStateWithLifecycle()
    val preferences by vm.preferences.collectAsStateWithLifecycle()
    val closeRequested by vm.closeRequested.collectAsStateWithLifecycle()
    val zoom by vm.zoom.collectAsStateWithLifecycle()
    LaunchedEffect(closeRequested) { if (closeRequested) onBack() }

    var controlsVisible by remember { mutableStateOf(true) }
    var showInfo by remember { mutableStateOf(false) }
    var showTracks by remember { mutableStateOf(false) }
    var zoomMenuOpen by remember { mutableStateOf(false) }
    var screenSize by remember { mutableStateOf(IntSize.Zero) }
    var isPlaying by remember { mutableStateOf(exo.isPlaying) }
    var buffering by remember { mutableStateOf(true) }
    var position by remember { mutableLongStateOf(0L) }
    var duration by remember { mutableLongStateOf(0L) }
    var lastInteraction by remember { mutableLongStateOf(System.currentTimeMillis()) }
    // Seek preview (horizontal swipe on the video, or dragging the seek bar): where it started,
    // where it would go, and frames of the target from a separate extractor.
    var seekPreview by remember { mutableStateOf<SeekPreview?>(null) }
    var thumbnails by remember { mutableStateOf<SeekThumbnails?>(null) }
    val thumbnail = thumbnails?.thumbnail?.collectAsStateWithLifecycle()?.value
    // Vertical swipes: brightness (left half) and volume (right half).
    val context = LocalContext.current
    val levels = remember { PlayerLevels(context) }
    var adjustment by remember { mutableStateOf<Adjustment?>(null) }
    var adjusting by remember { mutableStateOf(false) }
    LaunchedEffect(adjusting, adjustment) {
        if (!adjusting && adjustment != null) {
            delay(800)
            adjustment = null
        }
    }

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
    LaunchedEffect(controlsVisible, isPlaying, lastInteraction, showTracks, zoomMenuOpen, seekPreview != null) {
        // Not while a panel or menu is open, or mid-seek: hiding the controls would take it away.
        if (controlsVisible && isPlaying && !showTracks && !zoomMenuOpen && seekPreview == null) {
            delay(4_000)
            controlsVisible = false
        }
    }
    fun touch() {
        lastInteraction = System.currentTimeMillis()
    }

    fun previewSeek(targetMs: Long) {
        val start = seekPreview ?: run {
            thumbnails = vm.player.seekThumbnails()?.also { it.clear() }
            controlsVisible = true
            SeekPreview(exo.currentPosition, exo.currentPosition)
        }
        val target = targetMs.coerceIn(0L, duration.takeIf { it > 0 } ?: Long.MAX_VALUE)
        seekPreview = start.copy(targetMs = target)
        thumbnails?.request(target)
    }

    fun endSeekPreview(commit: Boolean) {
        // A swipe that ends where it started doesn't seek (and rebuffer).
        seekPreview?.let { if (commit && abs(it.targetMs - it.fromMs) >= 500) exo.seekTo(it.targetMs) }
        seekPreview = null
        touch()
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .onSizeChanged { screenSize = it }
            .pointerInput(Unit) {
                // One finger: sideways previews a seek; up / down sets brightness (left half) or
                // volume (right half). Two fingers are a pinch (zoom).
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val drag = awaitTouchSlopOrCancellation(down.id) { change, _ -> change.consume() }
                        ?: return@awaitEachGesture
                    if (currentEvent.changes.count { it.pressed } > 1) return@awaitEachGesture
                    // The axis from the whole movement so far (what's past the slop can be ~0).
                    val moved = drag.position - down.position
                    if (abs(moved.x) >= abs(moved.y)) {
                        if (duration <= 0) return@awaitEachGesture
                        // A full-width swipe covers 15% of the runtime, between 1.5 and 10 minutes.
                        val msPerPixel = (duration * 0.15).coerceIn(90_000.0, 600_000.0) / size.width
                        var target = exo.currentPosition + ((drag.position.x - down.position.x) * msPerPixel).toLong()
                        previewSeek(target)
                        val completed = drag(drag.id) { change ->
                            target += (change.positionChange().x * msPerPixel).toLong()
                            previewSeek(target)
                            change.consume()
                        }
                        endSeekPreview(commit = completed)
                    } else {
                        val kind = if (down.position.x < size.width / 2) Adjustment.Kind.BRIGHTNESS else Adjustment.Kind.VOLUME
                        // 80% of the height covers the whole range; up is more.
                        val perPixel = 1f / (size.height * 0.8f)
                        var level = levels.get(kind) - (drag.position.y - down.position.y) * perPixel
                        adjusting = true
                        adjustment = Adjustment(kind, levels.set(kind, level))
                        drag(drag.id) { change ->
                            level = (level - change.positionChange().y * perPixel).coerceIn(0f, 1f)
                            adjustment = Adjustment(kind, levels.set(kind, level))
                            change.consume()
                        }
                        adjusting = false
                    }
                }
            }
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
            }
            .pointerInput(Unit) {
                // Pinch out to fill the screen, in to see the whole picture.
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    var scale = 1f
                    var decided = false
                    do {
                        val event = awaitPointerEvent()
                        if (event.changes.count { it.pressed } >= 2) {
                            scale *= event.calculateZoom()
                            if (!decided && scale > 1.15f) {
                                vm.setZoom(VideoZoom.FILL)
                                decided = true
                            } else if (!decided && scale < 0.87f) {
                                vm.setZoom(VideoZoom.FIT)
                                decided = true
                            }
                            // Keeps the fingers from also counting as a tap.
                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                        }
                    } while (event.changes.any { it.pressed })
                }
            },
    ) {
        VideoSurface(
            vm.player,
            controlsVisible && !inPictureInPicture,
            preferences,
            // The picture-in-picture window has the video's shape: show all of it.
            if (inPictureInPicture) VideoZoom.FIT else zoom,
            Modifier.fillMaxSize(),
            onVideoBounds,
            // Out of the way of the seek preview while it's up.
            showSubtitles = seekPreview == null,
        )
        // Picture-in-picture: only the picture and its subtitles (the system draws the controls).
        if (inPictureInPicture) return@Box

        if (buffering && ui.error == null) {
            CircularProgressIndicator(Modifier.align(Alignment.Center).size(56.dp), color = Color.White)
        }

        AnimatedVisibility(controlsVisible || ui.error != null, enter = fadeIn(), exit = fadeOut()) {
            Controls(
                title = ui.title,
                subtitle = ui.subtitle,
                isPlaying = isPlaying,
                showCenterButtons = !buffering && seekPreview == null,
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
                seekPreview = seekPreview,
                thumbnail = thumbnail,
                hasThumbnails = thumbnails != null,
                onScrub = ::previewSeek,
                onScrubEnd = { endSeekPreview(commit = true) },
                onInfo = {
                    showInfo = !showInfo
                    touch()
                },
                onTracks = { showTracks = true },
                zoom = zoom,
                zoomMenuOpen = zoomMenuOpen,
                onZoomMenuOpen = {
                    zoomMenuOpen = it
                    touch()
                },
                onZoom = { vm.setZoom(it) },
                onNextZoom = {
                    val video = exo.videoSize
                    val aspect = if (video.height > 0) video.width * video.pixelWidthHeightRatio / video.height else 0f
                    vm.setZoom(nextZoom(zoom, aspect, screenSize.width.toFloat(), screenSize.height.toFloat()))
                    touch()
                },
            )
        }

        PromptLayer(
            prompts = prompts,
            controlsVisible = controlsVisible,
            onSkip = {
                vm.skipMarker()
                touch()
            },
            onPlayNext = vm::playNext,
            onCancelUpNext = vm::cancelUpNext,
        )

        var lastAdjustment by remember { mutableStateOf(adjustment) }
        if (adjustment != null) lastAdjustment = adjustment
        AnimatedVisibility(
            adjustment != null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(if (lastAdjustment?.kind == Adjustment.Kind.BRIGHTNESS) Alignment.CenterStart else Alignment.CenterEnd)
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = 40.dp),
        ) {
            lastAdjustment?.let { LevelIndicator(it) }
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
            InfoOverlay(vm, diagnostics, bufferedMs = exo.totalBufferedDuration, Modifier.align(Alignment.TopEnd))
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
    seekPreview: SeekPreview?,
    thumbnail: Bitmap?,
    hasThumbnails: Boolean,
    onScrub: (Long) -> Unit,
    onScrubEnd: () -> Unit,
    onInfo: () -> Unit,
    onTracks: () -> Unit,
    zoom: VideoZoom,
    zoomMenuOpen: Boolean,
    onZoomMenuOpen: (Boolean) -> Unit,
    onZoom: (VideoZoom) -> Unit,
    onNextZoom: () -> Unit,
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
                // While seeking the title moves down to the preview.
                if (seekPreview == null) {
                    Text(title, style = MaterialTheme.typography.titleMedium, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    subtitle?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.75f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            ZoomButton(zoom, zoomMenuOpen, onZoomMenuOpen, onNextZoom, onZoom)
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

        if (seekPreview != null) {
            SeekPreviewPanel(
                preview = seekPreview,
                thumbnail = thumbnail,
                hasThumbnails = hasThumbnails,
                title = title,
                subtitle = subtitle,
                modifier = Modifier.align(Alignment.BottomStart).padding(start = 24.dp, bottom = 64.dp),
            )
        }
        SeekBar(
            position = seekPreview?.targetMs ?: position,
            duration = duration,
            onScrub = onScrub,
            onScrubEnd = onScrubEnd,
            modifier = Modifier.align(Alignment.BottomCenter).padding(horizontal = 16.dp, vertical = 8.dp),
        )
    }
}

/** The progress bar; while seeking it shows the target (left: its time, right: what's left after it). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SeekBar(position: Long, duration: Long, onScrub: (Long) -> Unit, onScrubEnd: () -> Unit, modifier: Modifier = Modifier) {
    val fraction = if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(MediaInfo.timestamp(position), color = Color.White, style = MaterialTheme.typography.labelMedium, fontFamily = FontFamily.Monospace)
        Slider(
            value = fraction,
            onValueChange = { onScrub((it * duration).toLong()) },
            onValueChangeFinished = onScrubEnd,
            colors = SliderDefaults.colors(inactiveTrackColor = Color.White.copy(alpha = 0.3f)),
            modifier = Modifier.weight(1f).padding(horizontal = 12.dp),
        )
        Text(
            "-" + MediaInfo.timestamp((duration - position).coerceAtLeast(0)),
            color = Color.White,
            style = MaterialTheme.typography.labelMedium,
            fontFamily = FontFamily.Monospace,
        )
    }
}

/** Where a seek started and where it would land. */
data class SeekPreview(val fromMs: Long, val targetMs: Long)

/**
 * The seek preview, after Infuse: how far the seek goes (not where to) with its direction, a frame
 * of the target, and what's playing.
 */
@Composable
private fun SeekPreviewPanel(
    preview: SeekPreview,
    thumbnail: Bitmap?,
    hasThumbnails: Boolean,
    title: String,
    subtitle: String?,
    modifier: Modifier = Modifier,
) {
    val offset = preview.targetMs - preview.fromMs
    val shadow = Shadow(Color.Black.copy(alpha = 0.6f), blurRadius = 12f)
    Column(modifier.width(220.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (offset < 0) Icon(Icons.Default.KeyboardDoubleArrowLeft, "Back", tint = Color.White, modifier = Modifier.size(36.dp))
            Text(
                offsetLabel(abs(offset)),
                style = MaterialTheme.typography.displaySmall.copy(fontWeight = FontWeight.Light, shadow = shadow),
                color = Color.White,
            )
            if (offset > 0) Icon(Icons.Default.KeyboardDoubleArrowRight, "Forward", tint = Color.White, modifier = Modifier.size(36.dp))
        }
        if (hasThumbnails) {
            Spacer(Modifier.size(12.dp))
            Box(
                Modifier
                    .fillMaxWidth()
                    .aspectRatio(thumbnail?.let { it.width.toFloat() / it.height } ?: (16f / 9f))
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color.White.copy(alpha = 0.08f)),
            ) {
                thumbnail?.let { Image(it.asImageBitmap(), null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
            }
        }
        Spacer(Modifier.size(12.dp))
        subtitle?.let {
            Text(it, style = MaterialTheme.typography.labelLarge.copy(shadow = shadow), color = Color.White.copy(alpha = 0.9f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Text(title, style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold, shadow = shadow), color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** "01:49", or "1:02:03" past an hour. */
private fun offsetLabel(ms: Long): String {
    val total = ms / 1000
    val hours = total / 3600
    val minutes = (total % 3600) / 60
    val seconds = total % 60
    return if (hours > 0) "%d:%02d:%02d".format(hours, minutes, seconds) else "%02d:%02d".format(minutes, seconds)
}

@Composable
private fun InfoOverlay(vm: PlayerViewModel, d: dev.forcetower.candela.player.DiagnosticsSnapshot, bufferedMs: Long, modifier: Modifier = Modifier) {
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
        DolbyVisionSession.State.RESHAPED -> "Dolby Vision P${dv.profile} → GPU reconstruction (${if (vm.player.videoOutput.renderer?.hdrOutput == true) "HDR10" else "SDR"})"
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
        vm.player.videoOutput.renderer?.let {
            val t = vm.player.videoOutput.timeline
            "RPU" to "own ${t.exactFrames} · nearest ${t.nearestFrames} · none ${t.unmatchedFrames}"
        },
        "Audio" to listOfNotNull(audio?.sampleMimeType?.substringAfter('/'), audio?.channelCount?.let { MediaInfo.channelLayout(it) }).joinToString(" "),
        "Decoder" to (d.audioDecoder ?: "—"),
        "Output" to (d.audioOutputDescription ?: "—"),
        vm.connectionLabel?.let { "Server" to it },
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

private const val SKIP_PEEK_MS = 6_000L

/** Skip intro / credits, up next, and short notices. Shown with or without the controls. */
@Composable
private fun BoxScope.PromptLayer(
    prompts: PlayerPrompts,
    controlsVisible: Boolean,
    onSkip: () -> Unit,
    onPlayNext: () -> Unit,
    onCancelUpNext: () -> Unit,
) {
    // Above the seek bar while the controls are up.
    val bottom by animateDpAsState(if (controlsVisible) 88.dp else 28.dp, label = "prompt-offset")
    Column(
        Modifier
            .align(Alignment.BottomEnd)
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(end = 24.dp, bottom = bottom),
        horizontalAlignment = Alignment.End,
    ) {
        // Keep the last value so exit animations still have content.
        var lastSkip by remember { mutableStateOf(prompts.skip) }
        if (prompts.skip != null) lastSkip = prompts.skip
        // The skip button shows by itself for a few seconds when an intro / credits start, then
        // only with the controls (a tap brings it back).
        var skipPeek by remember { mutableStateOf(false) }
        val skipLabel = prompts.skip?.label
        LaunchedEffect(skipLabel) {
            skipPeek = skipLabel != null
            if (skipLabel != null) {
                delay(SKIP_PEEK_MS)
                skipPeek = false
            }
        }
        AnimatedVisibility(
            prompts.skip != null && prompts.upNext == null && (controlsVisible || skipPeek),
            enter = fadeIn() + slideInHorizontally { it / 2 },
            exit = fadeOut() + slideOutHorizontally { it / 2 },
        ) {
            Button(
                onClick = onSkip,
                colors = ButtonDefaults.buttonColors(containerColor = Color.Black.copy(alpha = 0.7f), contentColor = Color.White),
                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.6f)),
            ) {
                Text(lastSkip?.label.orEmpty())
                Spacer(Modifier.width(8.dp))
                Icon(Icons.Default.SkipNext, null, Modifier.size(18.dp))
            }
        }
        var lastUpNext by remember { mutableStateOf(prompts.upNext) }
        if (prompts.upNext != null) lastUpNext = prompts.upNext
        AnimatedVisibility(
            prompts.upNext != null,
            enter = fadeIn() + slideInHorizontally { it / 2 },
            exit = fadeOut() + slideOutHorizontally { it / 2 },
        ) {
            lastUpNext?.let { UpNextCard(it, onPlayNext, onCancelUpNext) }
        }
    }

    var lastMessage by remember { mutableStateOf(prompts.message) }
    if (prompts.message != null) lastMessage = prompts.message
    AnimatedVisibility(
        prompts.message != null,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = Modifier.align(Alignment.TopCenter).windowInsetsPadding(WindowInsets.safeDrawing).padding(top = 72.dp),
    ) {
        Surface(color = Color.Black.copy(alpha = 0.75f), contentColor = Color.White, shape = RoundedCornerShape(50)) {
            Text(lastMessage.orEmpty(), style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
        }
    }
}

@Composable
private fun UpNextCard(prompt: UpNextPrompt, onPlayNext: () -> Unit, onCancel: () -> Unit) {
    Surface(
        color = Color.Black.copy(alpha = 0.82f),
        contentColor = Color.White,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.12f)),
        modifier = Modifier.width(440.dp),
    ) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            AsyncImage(
                model = prompt.imageUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .width(168.dp)
                    .aspectRatio(16f / 9f)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color.White.copy(alpha = 0.08f)),
            )
            Column(Modifier.padding(start = 14.dp).weight(1f)) {
                Text("Up next", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                Text(prompt.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                prompt.detail?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.7f), maxLines = 1)
                }
                Spacer(Modifier.size(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Button(onClick = onPlayNext) {
                        Icon(Icons.Default.PlayArrow, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(if (prompt.secondsLeft > 0) "Play in ${prompt.secondsLeft}" else "Play")
                    }
                    TextButton(onClick = onCancel, colors = ButtonDefaults.textButtonColors(contentColor = Color.White)) { Text("Cancel") }
                }
            }
        }
    }
}

/** Tap: the next zoom mode. Long press: all of them. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ZoomButton(
    zoom: VideoZoom,
    open: Boolean,
    onOpen: (Boolean) -> Unit,
    onNext: () -> Unit,
    onZoom: (VideoZoom) -> Unit,
) {
    Box {
        Box(
            Modifier
                .size(48.dp)
                .clip(CircleShape)
                .combinedClickable(
                    onClickLabel = "Next zoom mode",
                    onLongClickLabel = "Choose a zoom mode",
                    onLongClick = { onOpen(true) },
                    onClick = onNext,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Default.AspectRatio, "Zoom: ${zoom.label}", tint = Color.White)
        }
        DropdownMenu(expanded = open, onDismissRequest = { onOpen(false) }) {
            VideoZoom.entries.forEach { mode ->
                DropdownMenuItem(
                    text = {
                        Column(Modifier.widthIn(max = 300.dp)) {
                            Text(mode.label, style = MaterialTheme.typography.bodyLarge)
                            Text(mode.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    },
                    trailingIcon = if (mode == zoom) {
                        { Icon(Icons.Default.Check, "Selected", tint = MaterialTheme.colorScheme.primary) }
                    } else {
                        null
                    },
                    onClick = {
                        onOpen(false)
                        onZoom(mode)
                    },
                )
            }
        }
    }
}

/** A brightness or volume change in progress, [level] in 0..1. */
data class Adjustment(val kind: Kind, val level: Float) {
    enum class Kind { BRIGHTNESS, VOLUME }
}

/** A vertical pill filled to the level, with its icon. */
@Composable
private fun LevelIndicator(adjustment: Adjustment) {
    Box(
        Modifier
            .width(44.dp)
            .height(168.dp)
            .clip(RoundedCornerShape(22.dp))
            .background(Color.Black.copy(alpha = 0.55f))
            // Visible over dark scenes too.
            .border(1.dp, Color.White.copy(alpha = 0.35f), RoundedCornerShape(22.dp)),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Box(Modifier.fillMaxWidth().fillMaxHeight(adjustment.level).background(Color.White.copy(alpha = 0.9f)))
        val icon = when (adjustment.kind) {
            Adjustment.Kind.BRIGHTNESS -> Icons.Default.BrightnessMedium
            Adjustment.Kind.VOLUME -> if (adjustment.level <= 0f) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp
        }
        // Dark on the filled part, light above it.
        Icon(icon, null, tint = if (adjustment.level > 0.12f) Color.Black else Color.White, modifier = Modifier.padding(bottom = 10.dp).size(22.dp))
    }
}
