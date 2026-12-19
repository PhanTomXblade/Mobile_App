package com.backup.mobile.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.backup.mobile.data.GalleryItem
import com.backup.mobile.domain.Phase
import com.backup.mobile.ui.icons.GalleryIcons
import com.backup.mobile.ui.theme.LocalBackupColors
import java.text.DateFormat
import java.util.Date

/** Full-screen mobile gallery photo/video lightbox with live cloud backup controls. */
@Composable
fun PhotoViewerOverlay(
    tiles: List<GalleryTileState>,
    currentMediaId: String,
    destinationLabel: String,
    loadPreview: suspend (GalleryItem) -> ImageBitmap?,
    onSelectMedia: (String) -> Unit,
    onDismiss: () -> Unit,
    onBackUpSingle: (GalleryItem) -> Unit,
    onPauseItem: (Long) -> Unit,
    onResumeItem: (Long) -> Unit,
    onCancelItem: (Long) -> Unit,
    onDeleteSingle: (GalleryItem) -> Unit = {},
) {
    val index = tiles.indexOfFirst { it.item.mediaId == currentMediaId }
    if (index < 0) return
    val tile = tiles[index]
    val hasPrev = index > 0
    val hasNext = index < tiles.lastIndex

    BackHandler(onBack = onDismiss)
    val view = LocalView.current
    DisposableEffect(view) {
        val window = (view.context as? android.app.Activity)?.window
        val bars = window?.let { WindowCompat.getInsetsController(it, view) }
        val previous = bars?.isAppearanceLightStatusBars
        bars?.isAppearanceLightStatusBars = false
        onDispose {
            if (bars != null && previous != null) bars.isAppearanceLightStatusBars = previous
        }
    }

    var playingVideo by rememberSaveable(tile.item.mediaId) { mutableStateOf(false) }
    if (playingVideo && tile.item.isVideo && !tile.item.isSample) {
        GalleryVideoPlayer(tile.item, onClose = { playingVideo = false })
        return
    }

    var preview by remember(tile.item.mediaId) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(tile.item.mediaId) {
        preview = loadPreview(tile.item)
    }

    val semantic = LocalBackupColors.current
    val badgeColor = when (tile.tone) {
        SemanticTone.VERIFIED -> semantic.verified
        SemanticTone.TRANSFERRING -> semantic.transferring
        SemanticTone.WAITING -> semantic.waiting
        SemanticTone.FAILED -> semantic.failed
        SemanticTone.NEUTRAL -> Color.White.copy(alpha = 0.7f)
    }

    // Rendered inside the edge-to-edge activity window so system bar and cutout insets stay exact.
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0A0C10))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {},
            ),
    ) {
        val availableHeight = maxHeight
        val compactHeight = availableHeight < 500.dp
        val isLandscapeSplit = maxWidth >= 480.dp && (compactHeight || (maxWidth >= 840.dp && maxWidth > maxHeight))

        val canDelete = !tile.item.isSample &&
            tile.phase != Phase.CHECKING_SAVED_FILE &&
            tile.phase != Phase.COMMITTING

        if (isLandscapeSplit) {
            val panelWidth = (maxWidth * 0.46f).coerceAtMost(380.dp)
            Column(Modifier.fillMaxSize()) {
                ViewerTopBar(
                    tile = tile,
                    compact = true,
                    canDelete = canDelete,
                    onDismiss = onDismiss,
                    onDelete = { onDeleteSingle(tile.item) },
                )
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .windowInsetsPadding(
                            WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal),
                        ),
                    verticalAlignment = Alignment.Bottom,
                ) {
                    ViewerMediaStage(
                        tile = tile,
                        preview = preview,
                        hasPrev = hasPrev,
                        hasNext = hasNext,
                        compactHeight = true,
                        applyHorizontalInsets = false,
                        onPlay = { playingVideo = true },
                        onPrev = { onSelectMedia(tiles[index - 1].item.mediaId) },
                        onNext = { onSelectMedia(tiles[index + 1].item.mediaId) },
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                    )
                    ViewerControlSheet(
                        tile = tile,
                        destinationLabel = destinationLabel,
                        badgeColor = badgeColor,
                        compactHeight = true,
                        applyBottomAndHorizontalInsets = false,
                        shape = RoundedCornerShape(topStart = 20.dp),
                        onBackUpSingle = onBackUpSingle,
                        onPauseItem = onPauseItem,
                        onResumeItem = onResumeItem,
                        onCancelItem = onCancelItem,
                        modifier = Modifier
                            .width(panelWidth)
                            .heightIn(max = (availableHeight * 0.78f).coerceAtLeast(160.dp)),
                    )
                }
            }
        } else {
            Column(
                modifier = Modifier.fillMaxSize(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                ViewerTopBar(
                    tile = tile,
                    compact = compactHeight,
                    canDelete = canDelete,
                    onDismiss = onDismiss,
                    onDelete = { onDeleteSingle(tile.item) },
                )
                ViewerMediaStage(
                    tile = tile,
                    preview = preview,
                    hasPrev = hasPrev,
                    hasNext = hasNext,
                    compactHeight = compactHeight,
                    applyHorizontalInsets = true,
                    onPlay = { playingVideo = true },
                    onPrev = { onSelectMedia(tiles[index - 1].item.mediaId) },
                    onNext = { onSelectMedia(tiles[index + 1].item.mediaId) },
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                )
                ViewerControlSheet(
                    tile = tile,
                    destinationLabel = destinationLabel,
                    badgeColor = badgeColor,
                    compactHeight = compactHeight,
                    applyBottomAndHorizontalInsets = true,
                    shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
                    onBackUpSingle = onBackUpSingle,
                    onPauseItem = onPauseItem,
                    onResumeItem = onResumeItem,
                    onCancelItem = onCancelItem,
                    modifier = Modifier
                        .widthIn(max = 600.dp)
                        .fillMaxWidth()
                        .heightIn(max = availableHeight * 0.44f),
                )
            }
        }
    }
}

@Composable
private fun ViewerTopBar(
    tile: GalleryTileState,
    compact: Boolean,
    canDelete: Boolean,
    onDismiss: () -> Unit,
    onDelete: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color.Black.copy(alpha = 0.72f))
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
            .padding(horizontal = 8.dp, vertical = if (compact) 4.dp else 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(
            onClick = onDismiss,
            modifier = Modifier.size(48.dp),
        ) {
            Icon(
                imageVector = GalleryIcons.ChevronLeft,
                contentDescription = "Close viewer",
                tint = Color.White,
            )
        }
        Column(Modifier.weight(1f)) {
            Text(
                text = tile.item.displayName,
                style = MaterialTheme.typography.titleSmall,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val formattedDate = remember(tile.item.dateTakenMillis) {
                DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
                    .format(Date(tile.item.dateTakenMillis))
            }
            Text(
                text = "$formattedDate • ${tile.item.bucketName} • ${GalleryStateMapper.formatFileSize(tile.item.sizeBytes)}",
                style = MaterialTheme.typography.bodySmall,
                color = Color.White.copy(alpha = 0.72f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        IconButton(
            onClick = onDelete,
            enabled = canDelete,
            modifier = Modifier.size(48.dp),
        ) {
            Icon(
                imageVector = GalleryIcons.Delete,
                contentDescription = "Delete from phone",
                tint = if (canDelete) Color.White else Color.White.copy(alpha = 0.35f),
            )
        }
    }
}

@Composable
private fun ViewerMediaStage(
    tile: GalleryTileState,
    preview: ImageBitmap?,
    hasPrev: Boolean,
    hasNext: Boolean,
    compactHeight: Boolean,
    applyHorizontalInsets: Boolean,
    onPlay: () -> Unit,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .let {
                if (applyHorizontalInsets) {
                    it.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                } else {
                    it
                }
            }
            .padding(horizontal = 8.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (preview != null) {
            Image(
                bitmap = preview,
                contentDescription = tile.item.displayName,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            SampleOrPlaceholderTile(
                item = tile.item,
                modifier = Modifier
                    .widthIn(max = 520.dp)
                    .fillMaxWidth(0.86f)
                    .fillMaxHeight(if (compactHeight) 0.85f else 0.65f)
                    .heightIn(min = 140.dp, max = 360.dp)
                    .clip(RoundedCornerShape(16.dp)),
            )
        }

        if (tile.item.isVideo && !tile.item.isSample) {
            VideoPlayButton(onPlay)
        }
        if (hasPrev) {
            IconButton(
                onClick = onPrev,
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .padding(4.dp)
                    .size(48.dp)
                    .background(Color.Black.copy(alpha = 0.55f), CircleShape),
            ) {
                Icon(
                    imageVector = GalleryIcons.ChevronLeft,
                    contentDescription = "Previous item",
                    tint = Color.White,
                )
            }
        }
        if (hasNext) {
            IconButton(
                onClick = onNext,
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .padding(4.dp)
                    .size(48.dp)
                    .background(Color.Black.copy(alpha = 0.55f), CircleShape),
            ) {
                Icon(
                    imageVector = GalleryIcons.ChevronRight,
                    contentDescription = "Next item",
                    tint = Color.White,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ViewerControlSheet(
    tile: GalleryTileState,
    destinationLabel: String,
    badgeColor: Color,
    compactHeight: Boolean,
    applyBottomAndHorizontalInsets: Boolean,
    shape: Shape,
    onBackUpSingle: (GalleryItem) -> Unit,
    onPauseItem: (Long) -> Unit,
    onResumeItem: (Long) -> Unit,
    onCancelItem: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val semantic = LocalBackupColors.current
    Surface(
        color = Color(0xFF161A22),
        contentColor = Color.White,
        shape = shape,
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .let {
                    if (applyBottomAndHorizontalInsets) {
                        it.windowInsetsPadding(
                            WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal),
                        )
                    } else {
                        it
                    }
                }
                .padding(horizontal = 16.dp, vertical = if (compactHeight) 12.dp else 16.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(
                    imageVector = when {
                        tile.isBackedUp -> GalleryIcons.CloudDone
                        tile.isActive || tile.phase == Phase.QUEUED -> GalleryIcons.CloudUpload
                        tile.phase == Phase.PAUSED -> GalleryIcons.Pause
                        else -> GalleryIcons.CloudOff
                    },
                    contentDescription = null,
                    tint = badgeColor,
                    modifier = Modifier.size(22.dp),
                )
                Column(Modifier.weight(1f)) {
                    Text(
                        text = tile.statusLabel,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                    )
                    Text(
                        text = if (tile.isBackedUp) {
                            "Verified receipt saved on $destinationLabel"
                        } else {
                            "Destination: $destinationLabel"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White.copy(alpha = 0.72f),
                    )
                }
            }

            if (tile.phase == Phase.UPLOADING ||
                tile.phase == Phase.CHECKING_SAVED_FILE ||
                tile.phase == Phase.COMMITTING
            ) {
                Spacer(Modifier.height(10.dp))
                if (tile.phase == Phase.UPLOADING) {
                    LinearProgressIndicator(
                        progress = { tile.uploadFraction },
                        color = semantic.transferring,
                        trackColor = Color.White.copy(alpha = 0.16f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(5.dp)
                            .clip(RoundedCornerShape(3.dp)),
                    )
                } else {
                    LinearProgressIndicator(
                        color = semantic.transferring,
                        trackColor = Color.White.copy(alpha = 0.16f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(5.dp)
                            .clip(RoundedCornerShape(3.dp)),
                    )
                }
            }

            Spacer(Modifier.height(if (compactHeight) 10.dp else 12.dp))

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                val row = tile.queueRow
                when (tile.phase) {
                    null, Phase.CANCELLED -> {
                        Button(
                            onClick = { onBackUpSingle(tile.item) },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp),
                        ) {
                            Icon(GalleryIcons.CloudUpload, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Back up now")
                        }
                    }
                    Phase.QUEUED, Phase.UPLOADING -> {
                        if (row != null) {
                            FilledTonalButton(
                                onClick = { onPauseItem(row.id) },
                                modifier = Modifier
                                    .heightIn(min = 48.dp),
                            ) {
                                Text("Pause")
                            }
                            OutlinedButton(
                                onClick = { onCancelItem(row.id) },
                                modifier = Modifier
                                    .heightIn(min = 48.dp),
                            ) {
                                Text("Cancel", color = Color.White)
                            }
                        }
                    }
                    Phase.PAUSED, Phase.WAITING_FOR_PC -> {
                        if (row != null) {
                            Button(
                                onClick = { onResumeItem(row.id) },
                                modifier = Modifier
                                    .heightIn(min = 48.dp),
                            ) {
                                Text("Resume")
                            }
                            OutlinedButton(
                                onClick = { onCancelItem(row.id) },
                                modifier = Modifier
                                    .heightIn(min = 48.dp),
                            ) {
                                Text("Cancel", color = Color.White)
                            }
                        }
                    }
                    Phase.CHECKING_SAVED_FILE, Phase.COMMITTING -> {
                        TextButton(
                            onClick = { row?.let { onCancelItem(it.id) } },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text("Checking final result…", color = Color.White.copy(alpha = 0.85f))
                        }
                    }
                    Phase.FAILED -> {
                        if (row != null) {
                            Button(
                                onClick = { onResumeItem(row.id) },
                                modifier = Modifier
                                    .heightIn(min = 48.dp),
                            ) {
                                Text("Retry backup")
                            }
                            OutlinedButton(
                                onClick = { onCancelItem(row.id) },
                                modifier = Modifier
                                    .heightIn(min = 48.dp),
                            ) {
                                Text("Dismiss", color = Color.White)
                            }
                        }
                    }
                    Phase.SAVED, Phase.ALREADY_BACKED_UP -> {
                        Text(
                            text = "Safe on ${destinationLabel}. Deleting local copies never affects the PC copy.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.White.copy(alpha = 0.7f),
                        )
                    }
                }
            }
        }
    }
}
