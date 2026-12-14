package com.backup.mobile.ui

import android.net.Uri
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.VideoView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.backup.mobile.data.GalleryItem
import com.backup.mobile.ui.icons.GalleryIcons
import kotlinx.coroutines.delay

@Composable
internal fun VideoPlayButton(onPlay: () -> Unit) {
    IconButton(
        onClick = onPlay,
        modifier = Modifier.size(64.dp).background(Color.Black.copy(alpha = 0.65f), CircleShape)
            .semantics { contentDescription = "Play video" },
    ) {
        Canvas(Modifier.size(28.dp)) {
            drawPath(Path().apply {
                moveTo(size.width * 0.22f, 0f)
                lineTo(size.width, size.height / 2)
                lineTo(size.width * 0.22f, size.height)
                close()
            }, Color.White)
        }
    }
}

/** Reads the local MediaStore URI. Playback never changes backup or receipt state. */
@Composable
internal fun GalleryVideoPlayer(item: GalleryItem, onClose: () -> Unit) {
    BackHandler(onBack = onClose)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var position by rememberSaveable(item.contentUri) { mutableIntStateOf(0) }
    var playWhenReady by rememberSaveable(item.contentUri) { mutableStateOf(true) }
    var finished by rememberSaveable(item.contentUri) { mutableStateOf(false) }
    var controls by remember { mutableStateOf(true) }
    var dragging by remember { mutableStateOf<Float?>(null) }
    var duration by remember { mutableIntStateOf(0) }
    var failed by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    var video by remember { mutableStateOf<VideoView?>(null) }

    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) {
                if (!finished && duration > 0) video?.let { position = it.currentPosition }
                playWhenReady = false
                video?.pause()
                controls = true
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(video, playWhenReady, duration) {
        val player = video ?: return@LaunchedEffect
        if (duration > 0 && playWhenReady) {
            while (playWhenReady) {
                if (player.isPlaying && dragging == null) position = player.currentPosition
                delay(250)
            }
        }
    }
    LaunchedEffect(controls, playWhenReady, dragging, duration) {
        if (controls && playWhenReady && dragging == null && duration > 0) {
            delay(3500)
            controls = false
        }
    }

    Box(
        modifier = Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding(),
        contentAlignment = Alignment.Center,
    ) {
        if (!failed) key(item.contentUri, attempt) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { context ->
                    FrameLayout(context).apply {
                        val player = VideoView(context)
                        video = player
                        // VideoView fits the clip to these bounds while preserving its aspect ratio.
                        addView(player, FrameLayout.LayoutParams(
                            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT, Gravity.CENTER,
                        ))
                        player.setOnErrorListener { _, _, _ ->
                            failed = true
                            playWhenReady = false
                            controls = true
                            true
                        }
                        player.setOnCompletionListener {
                            position = duration
                            finished = true
                            playWhenReady = false
                            controls = true
                        }
                        player.setOnPreparedListener { media ->
                            duration = media.duration.coerceAtLeast(1)
                            if (position > 0) player.seekTo(position.coerceAtMost(duration))
                            if (playWhenReady && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) player.start()
                        }
                        try {
                            player.setVideoURI(Uri.parse(item.contentUri))
                        } catch (_: SecurityException) {
                            failed = true
                        }
                    }
                },
                onRelease = { frame ->
                    val player = frame.getChildAt(0) as VideoView
                    player.setOnCompletionListener(null)
                    player.setOnPreparedListener(null)
                    player.setOnErrorListener(null)
                    player.stopPlayback()
                    if (video === player) video = null
                },
            )
            Box(Modifier.fillMaxSize().semantics {
                contentDescription = if (controls) "Hide video controls" else "Show video controls"
            }.clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClickLabel = if (controls) "Hide controls" else "Show controls",
            ) { controls = !controls })
            if (duration == 0) CircularProgressIndicator(color = Color.White)
        }

        if (failed) {
            Column(
                Modifier.padding(horizontal = 24.dp, vertical = 52.dp)
                    .verticalScroll(androidx.compose.foundation.rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text("Can't play this video. Check media access and whether this device supports the format.", color = Color.White)
                Button(onClick = {
                    duration = 0
                    attempt++
                    failed = false
                    playWhenReady = true
                }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Try again") }
            }
        }
        if (controls || failed) {
            Row(
                Modifier.align(Alignment.TopCenter).fillMaxWidth().background(Color.Black.copy(alpha = 0.65f))
                    .padding(end = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onClose, modifier = Modifier.size(48.dp)) {
                    Icon(GalleryIcons.ChevronLeft, "Close video", tint = Color.White)
                }
                Text(item.displayName, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (!failed && duration > 0) {
                Row(
                    Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Color.Black.copy(alpha = 0.75f))
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        onClick = {
                            val player = video ?: return@TextButton
                            if (playWhenReady) {
                                player.pause()
                                position = player.currentPosition
                                playWhenReady = false
                            } else {
                                if (finished) {
                                    position = 0
                                    player.seekTo(0)
                                    finished = false
                                }
                                player.start()
                                playWhenReady = true
                            }
                        },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(if (finished) "Replay" else if (playWhenReady) "Pause" else "Play", color = Color.White)
                    }
                    Slider(
                        value = (dragging ?: position.toFloat()).coerceIn(0f, duration.toFloat()),
                        valueRange = 0f..duration.toFloat(),
                        onValueChange = { dragging = it },
                        onValueChangeFinished = {
                            dragging?.let {
                                position = it.toInt()
                                video?.seekTo(position)
                                finished = false
                            }
                            dragging = null
                        },
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                            .semantics { contentDescription = "Seek video" },
                    )
                    Column(Modifier.padding(start = 8.dp), horizontalAlignment = Alignment.End) {
                        Text(GalleryStateMapper.formatDuration(dragging?.toLong() ?: position.toLong()),
                            style = MaterialTheme.typography.labelMedium, color = Color.White)
                        Text(GalleryStateMapper.formatDuration(duration.toLong()),
                            style = MaterialTheme.typography.labelSmall, color = Color.LightGray)
                    }
                }
            }
        }
    }
}
