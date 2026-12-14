package com.backup.mobile.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.backup.mobile.data.GalleryAccessLevel
import com.backup.mobile.data.GalleryItem
import com.backup.mobile.domain.Phase
import com.backup.mobile.ui.icons.GalleryIcons
import com.backup.mobile.ui.theme.LocalBackupColors

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GalleryHomeScreen(
    state: GalleryUiState,
    loadThumbnail: suspend (GalleryItem) -> ImageBitmap?,
    onRequestPermissions: () -> Unit,
    onLoadSampleGallery: () -> Unit,
    onRefreshGallery: () -> Unit,
    onOpenCloudSheet: () -> Unit,
    onOpenQueueTab: () -> Unit,
    onSelectFilter: (GalleryFilter) -> Unit,
    onTileClick: (GalleryTileState) -> Unit,
    onTileLongPress: (GalleryTileState) -> Unit,
    onSelectAllVisible: () -> Unit,
    onClearSelection: () -> Unit,
    onBackUpSelected: () -> Unit,
    onBackUpAll: () -> Unit,
    onBackUpSection: (GalleryDateSection) -> Unit,
    onPauseAll: () -> Unit,
    onResumeAll: () -> Unit,
    onRetryFailed: () -> Unit,
) {
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            // Top bar: either multi-select contextual header or gallery header + cloud status pill.
            if (state.isSelectionMode) {
                SelectionTopBar(
                    selectedCount = state.selectedMediaIds.size,
                    onClear = onClearSelection,
                    onSelectAll = onSelectAllVisible,
                    destination = state.settings.destinationLabel,
                    onBackup = onBackUpSelected,
                )
            } else {
                GalleryTopBar(
                    summary = state.cloudSummary,
                    onOpenCloudSheet = onOpenCloudSheet,
                )
            }

            when {
                state.accessLevel == GalleryAccessLevel.NOT_GRANTED && !state.usingSampleGallery -> {
                    PermissionEmptyState(
                        onAllowAccess = onRequestPermissions,
                        onLoadSampleGallery = onLoadSampleGallery,
                    )
                }
                state.isLoadingGallery && state.allTiles.isEmpty() -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            CircularProgressIndicator()
                            Spacer(Modifier.height(12.dp))
                            Text("Loading your gallery…", style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
                state.allTiles.isEmpty() -> {
                    EmptyGalleryState(
                        onRefresh = onRefreshGallery,
                        onLoadSampleGallery = onLoadSampleGallery,
                    )
                }
                else -> {
                    GalleryContentGrid(
                        state = state,
                        loadThumbnail = loadThumbnail,
                        onRequestPermissions = onRequestPermissions,
                        onOpenCloudSheet = onOpenCloudSheet,
                        onOpenQueueTab = onOpenQueueTab,
                        onSelectFilter = onSelectFilter,
                        onTileClick = onTileClick,
                        onTileLongPress = onTileLongPress,
                        onBackUpAll = onBackUpAll,
                        onBackUpSection = onBackUpSection,
                        onPauseAll = onPauseAll,
                        onResumeAll = onResumeAll,
                        onRetryFailed = onRetryFailed,
                    )
                }
            }
        }

    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GalleryTopBar(
    summary: CloudSummary,
    onOpenCloudSheet: () -> Unit,
) {
    val semantic = LocalBackupColors.current
    val pillContainer = when (summary.tone) {
        SemanticTone.VERIFIED -> semantic.verifiedContainer
        SemanticTone.TRANSFERRING -> semantic.transferringContainer
        SemanticTone.WAITING -> semantic.waitingContainer
        SemanticTone.FAILED -> semantic.failedContainer
        SemanticTone.NEUTRAL -> MaterialTheme.colorScheme.surfaceVariant
    }
    val pillContent = when (summary.tone) {
        SemanticTone.VERIFIED -> semantic.onVerifiedContainer
        SemanticTone.TRANSFERRING -> semantic.onTransferringContainer
        SemanticTone.WAITING -> semantic.onWaitingContainer
        SemanticTone.FAILED -> semantic.onFailedContainer
        SemanticTone.NEUTRAL -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val pillIcon = when (summary.state) {
        CloudBannerState.ALL_BACKED_UP -> GalleryIcons.CloudDone
        CloudBannerState.UPLOADING, CloudBannerState.VERIFYING, CloudBannerState.COMMITTING -> GalleryIcons.CloudUpload
        CloudBannerState.PAUSED -> GalleryIcons.Pause
        CloudBannerState.OFFLINE, CloudBannerState.NEEDS_ATTENTION -> GalleryIcons.CloudOff
        CloudBannerState.PENDING_BACKUP, CloudBannerState.EMPTY -> GalleryIcons.CloudUpload
    }
    val shortStatus = when (summary.state) {
        CloudBannerState.ALL_BACKED_UP -> "Synced"
        CloudBannerState.UPLOADING -> if (summary.speedBytesPerSec > 0L) {
            GalleryStateMapper.formatSpeed(summary.speedBytesPerSec)
        } else {
            "Uploading"
        }
        CloudBannerState.VERIFYING -> "Verifying"
        CloudBannerState.COMMITTING -> "Saving"
        CloudBannerState.PAUSED -> "Paused"
        CloudBannerState.OFFLINE -> "Offline"
        CloudBannerState.NEEDS_ATTENTION -> "${summary.failedCount} error"
        CloudBannerState.PENDING_BACKUP -> "${summary.remainingCount} left"
        CloudBannerState.EMPTY -> "Cloud"
    }

    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val compact = maxWidth < 300.dp * LocalDensity.current.fontScale
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Photos",
                style = if (compact) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            Surface(
                onClick = onOpenCloudSheet,
                shape = RoundedCornerShape(24.dp),
                color = pillContainer,
                contentColor = pillContent,
                modifier = Modifier
                    .padding(end = 12.dp)
                    .widthIn(min = 48.dp)
                    .heightIn(min = 48.dp)
                    .semantics {
                        contentDescription = "Cloud backup status: ${summary.title}. Open details."
                    },
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                ) {
                    if (summary.state == CloudBannerState.UPLOADING ||
                        summary.state == CloudBannerState.VERIFYING ||
                        summary.state == CloudBannerState.COMMITTING
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = pillContent,
                        )
                    } else {
                        Icon(
                            imageVector = pillIcon,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    if (!compact) Text(shortStatus, style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}

@Composable
private fun SelectionTopBar(
    selectedCount: Int,
    onClear: () -> Unit,
    onSelectAll: () -> Unit,
    destination: String,
    onBackup: () -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val compact = maxWidth < 410.dp * LocalDensity.current.fontScale
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onClear, modifier = Modifier.size(48.dp)) {
                Icon(GalleryIcons.ChevronLeft, contentDescription = "Cancel selection")
            }
            Text(
                text = if (compact) "$selectedCount" else "$selectedCount selected",
                modifier = Modifier.weight(1f).semantics { contentDescription = "$selectedCount selected" },
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (compact) {
                IconButton(onClick = onSelectAll, modifier = Modifier.size(48.dp)) {
                    Icon(GalleryIcons.CheckCircle, contentDescription = "Select all")
                }
                FilledTonalButton(
                    onClick = onBackup,
                    contentPadding = PaddingValues(12.dp),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Icon(GalleryIcons.CloudUpload, contentDescription = "Back up to $destination")
                }
            } else {
                TextButton(onClick = onSelectAll, modifier = Modifier.heightIn(min = 48.dp)) { Text("Select all") }
                Button(onClick = onBackup, modifier = Modifier.heightIn(min = 48.dp)) { Text("Back up") }
            }
        }
    }
}

@Composable
private fun GalleryContentGrid(
    state: GalleryUiState,
    loadThumbnail: suspend (GalleryItem) -> ImageBitmap?,
    onRequestPermissions: () -> Unit,
    onOpenCloudSheet: () -> Unit,
    onOpenQueueTab: () -> Unit,
    onSelectFilter: (GalleryFilter) -> Unit,
    onTileClick: (GalleryTileState) -> Unit,
    onTileLongPress: (GalleryTileState) -> Unit,
    onBackUpAll: () -> Unit,
    onBackUpSection: (GalleryDateSection) -> Unit,
    onPauseAll: () -> Unit,
    onResumeAll: () -> Unit,
    onRetryFailed: () -> Unit,
) {
    val cellSize = (104.dp * LocalDensity.current.fontScale).coerceIn(96.dp, 148.dp)

    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = cellSize),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
        contentPadding = PaddingValues(bottom = 16.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        if (state.isSelectionMode) {
            item(span = { GridItemSpan(maxLineSpan) }, key = "selection-target") {
                Text(
                    "Upload to ${state.settings.destinationLabel}",
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        // Cloud sync status banner (full width)
        item(span = { GridItemSpan(maxLineSpan) }, key = "cloud-status-card") {
            CloudSyncBannerCard(
                summary = state.cloudSummary,
                autoBackupEnabled = state.settings.autoBackupEnabled,
                onOpenCloudSheet = onOpenCloudSheet,
                onOpenQueueTab = onOpenQueueTab,
                onBackUpAll = onBackUpAll,
                onPauseAll = onPauseAll,
                onResumeAll = onResumeAll,
                onRetryFailed = onRetryFailed,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            )
        }

        // Limited photo access banner (Android 14+ partial access)
        if (state.accessLevel == GalleryAccessLevel.LIMITED) {
            item(span = { GridItemSpan(maxLineSpan) }, key = "limited-access-banner") {
                LimitedAccessBanner(
                    onManage = onRequestPermissions,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                )
            }
        }

        // Album / cloud status filter chips
        item(span = { GridItemSpan(maxLineSpan) }, key = "filter-chips") {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(state.filters, key = { it.label }) { filter ->
                    val count = GalleryStateMapper.applyFilter(state.allTiles, filter).size
                    FilterChip(
                        selected = state.selectedFilter == filter,
                        onClick = { onSelectFilter(filter) },
                        label = {
                            Text(
                                text = "${filter.label} ($count)",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        leadingIcon = if (filter is GalleryFilter.Album) {
                            {
                                Icon(
                                    imageVector = GalleryIcons.Folder,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        } else null,
                        modifier = Modifier.heightIn(min = 48.dp),
                    )
                }
            }
        }

        if (state.sections.isEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }, key = "filter-empty") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(32.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "No items match \"${state.selectedFilter.label}\".",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        } else {
            state.sections.forEach { section ->
                item(span = { GridItemSpan(maxLineSpan) }, key = "header-${section.key}") {
                    DateSectionHeader(
                        section = section,
                        onBackUpSection = { onBackUpSection(section) },
                    )
                }
                items(
                    items = section.items,
                    key = { it.item.mediaId },
                ) { tile ->
                    GalleryGridTile(
                        tile = tile,
                        selected = tile.item.mediaId in state.selectedMediaIds,
                        selectionMode = state.isSelectionMode,
                        loadThumbnail = loadThumbnail,
                        onClick = { onTileClick(tile) },
                        onLongPress = { onTileLongPress(tile) },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CloudSyncBannerCard(
    summary: CloudSummary,
    autoBackupEnabled: Boolean,
    onOpenCloudSheet: () -> Unit,
    onOpenQueueTab: () -> Unit,
    onBackUpAll: () -> Unit,
    onPauseAll: () -> Unit,
    onResumeAll: () -> Unit,
    onRetryFailed: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val semantic = LocalBackupColors.current
    val containerColor = when (summary.tone) {
        SemanticTone.VERIFIED -> semantic.verifiedContainer
        SemanticTone.TRANSFERRING -> semantic.transferringContainer
        SemanticTone.WAITING -> semantic.waitingContainer
        SemanticTone.FAILED -> semantic.failedContainer
        SemanticTone.NEUTRAL -> MaterialTheme.colorScheme.surfaceVariant
    }
    val contentColor = when (summary.tone) {
        SemanticTone.VERIFIED -> semantic.onVerifiedContainer
        SemanticTone.TRANSFERRING -> semantic.onTransferringContainer
        SemanticTone.WAITING -> semantic.onWaitingContainer
        SemanticTone.FAILED -> semantic.onFailedContainer
        SemanticTone.NEUTRAL -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val accentColor = when (summary.tone) {
        SemanticTone.VERIFIED -> semantic.verified
        SemanticTone.TRANSFERRING -> semantic.transferring
        SemanticTone.WAITING -> semantic.waiting
        SemanticTone.FAILED -> semantic.failed
        SemanticTone.NEUTRAL -> MaterialTheme.colorScheme.primary
    }
    val icon = when (summary.state) {
        CloudBannerState.ALL_BACKED_UP -> GalleryIcons.CloudDone
        CloudBannerState.UPLOADING, CloudBannerState.VERIFYING, CloudBannerState.COMMITTING -> GalleryIcons.CloudUpload
        CloudBannerState.PAUSED -> GalleryIcons.Pause
        CloudBannerState.OFFLINE, CloudBannerState.NEEDS_ATTENTION -> GalleryIcons.CloudOff
        CloudBannerState.PENDING_BACKUP, CloudBannerState.EMPTY -> GalleryIcons.CloudUpload
    }

    Card(
        onClick = onOpenCloudSheet,
        colors = CardDefaults.cardColors(containerColor = containerColor, contentColor = contentColor),
        shape = RoundedCornerShape(16.dp),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(14.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Surface(
                    shape = CircleShape,
                    color = contentColor.copy(alpha = 0.12f),
                    modifier = Modifier.size(40.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            tint = accentColor,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        text = summary.title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = summary.subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = contentColor.copy(alpha = 0.85f),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            // Live upload or verification progress bar
            if (summary.state == CloudBannerState.UPLOADING ||
                summary.state == CloudBannerState.VERIFYING ||
                summary.state == CloudBannerState.COMMITTING
            ) {
                Spacer(Modifier.height(10.dp))
                if (summary.progress != null && summary.state == CloudBannerState.UPLOADING) {
                    LinearProgressIndicator(
                        progress = { summary.progress },
                        color = accentColor,
                        trackColor = contentColor.copy(alpha = 0.15f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(3.dp)),
                    )
                } else {
                    LinearProgressIndicator(
                        color = accentColor,
                        trackColor = contentColor.copy(alpha = 0.15f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(3.dp)),
                    )
                }
            }

            // Inline cloud actions row
            Spacer(Modifier.height(8.dp))
            FlowRow(
                verticalArrangement = Arrangement.Center,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = if (autoBackupEnabled) "Auto-backup: On" else "Auto-backup: Off",
                    style = MaterialTheme.typography.labelMedium,
                    color = contentColor.copy(alpha = 0.85f),
                    modifier = Modifier.align(Alignment.CenterVertically).padding(end = 8.dp),
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    when (summary.state) {
                        CloudBannerState.UPLOADING -> {
                            TextButton(onClick = onOpenQueueTab, modifier = Modifier.heightIn(min = 48.dp)) {
                                Text("Queue", color = contentColor)
                            }
                            FilledTonalButton(onClick = onPauseAll, modifier = Modifier.heightIn(min = 48.dp)) {
                                Text("Pause")
                            }
                        }
                        CloudBannerState.VERIFYING, CloudBannerState.COMMITTING -> {
                            TextButton(onClick = onOpenQueueTab, modifier = Modifier.heightIn(min = 48.dp)) {
                                Text("View progress", color = contentColor)
                            }
                        }
                        CloudBannerState.PAUSED -> {
                            FilledTonalButton(onClick = onResumeAll, modifier = Modifier.heightIn(min = 48.dp)) {
                                Text("Resume")
                            }
                        }
                        CloudBannerState.NEEDS_ATTENTION -> {
                            FilledTonalButton(onClick = onRetryFailed, modifier = Modifier.heightIn(min = 48.dp)) {
                                Text("Retry failed")
                            }
                        }
                        CloudBannerState.PENDING_BACKUP -> {
                            FilledTonalButton(onClick = onBackUpAll, modifier = Modifier.heightIn(min = 48.dp)) {
                                Text("Back up all")
                            }
                        }
                        CloudBannerState.OFFLINE -> {
                            TextButton(onClick = onOpenCloudSheet, modifier = Modifier.heightIn(min = 48.dp)) {
                                Text("Details", color = contentColor)
                            }
                        }
                        CloudBannerState.ALL_BACKED_UP, CloudBannerState.EMPTY -> {
                            TextButton(onClick = onOpenCloudSheet, modifier = Modifier.heightIn(min = 48.dp)) {
                                Text("Cloud settings", color = contentColor)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LimitedAccessBanner(
    onManage: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val semantic = LocalBackupColors.current
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = semantic.waitingContainer,
        contentColor = semantic.onWaitingContainer,
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "Limited access: showing only selected photos",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onManage, modifier = Modifier.heightIn(min = 48.dp)) {
                Text("Manage", color = semantic.onWaitingContainer)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DateSectionHeader(
    section: GalleryDateSection,
    onBackUpSection: () -> Unit,
) {
    FlowRow(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 14.dp, end = 8.dp, top = 12.dp, bottom = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(Modifier.align(Alignment.CenterVertically)) {
            Text(
                text = section.title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = "${section.items.size} ${if (section.items.size == 1) "item" else "items"}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (section.unbackedCount > 0) {
            TextButton(
                onClick = onBackUpSection,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Icon(
                    imageVector = GalleryIcons.CloudUpload,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(4.dp))
                Text("Back up (${section.unbackedCount})")
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun GalleryGridTile(
    tile: GalleryTileState,
    selected: Boolean,
    selectionMode: Boolean,
    loadThumbnail: suspend (GalleryItem) -> ImageBitmap?,
    onClick: () -> Unit,
    onLongPress: () -> Unit,
) {
    var bitmap by remember(tile.item.mediaId) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(tile.item.mediaId) {
        bitmap = loadThumbnail(tile.item)
    }

    val tileDescription = buildString {
        append(if (tile.item.isVideo) "Video " else "Photo ")
        append(tile.item.displayName)
        append(", ")
        append(tile.statusLabel)
        if (selected) append(", selected")
    }

    val innerPadding = if (selected) 5.dp else 0.dp
    Box(
        modifier = Modifier
            .aspectRatio(1f)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .semantics { contentDescription = tileDescription }
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongPress,
            ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .clip(RoundedCornerShape(if (selected) 8.dp else 0.dp))
                .then(
                    if (selected) Modifier.border(
                        width = 2.dp,
                        color = MaterialTheme.colorScheme.primary,
                        shape = RoundedCornerShape(8.dp),
                    ) else Modifier,
                ),
        ) {
            val loaded = bitmap
            if (loaded != null) {
                Image(
                    bitmap = loaded,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                SampleOrPlaceholderTile(item = tile.item)
            }

            // Subtle bottom gradient scrim so cloud status badges stay readable over bright photos.
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .heightIn(min = 34.dp)
                    .background(
                        Brush.verticalGradient(
                            listOf(Color.Transparent, Color.Black.copy(alpha = 0.45f)),
                        ),
                    ),
            )

            // Video duration badge (top-end)
            if (tile.item.isVideo) {
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = Color.Black.copy(alpha = 0.65f),
                    contentColor = Color.White,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(5.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Icon(
                            imageVector = GalleryIcons.Videocam,
                            contentDescription = null,
                            modifier = Modifier.size(12.dp),
                        )
                        if (tile.item.durationMillis > 0L) {
                            Text(
                                text = GalleryStateMapper.formatDuration(tile.item.durationMillis),
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                    }
                }
            }

            // Selection checkmark (top-start)
            if (selectionMode) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(6.dp)
                        .size(22.dp)
                        .clip(CircleShape)
                        .background(
                            if (selected) MaterialTheme.colorScheme.primary
                            else Color.Black.copy(alpha = 0.4f),
                        )
                        .border(1.5.dp, Color.White, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    if (selected) {
                        Icon(
                            imageVector = GalleryIcons.CheckCircle,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }

            // Per-item cloud sync badge (bottom-end)
            CloudTileBadge(
                tile = tile,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(6.dp),
            )
        }
    }
}

@Composable
private fun CloudTileBadge(
    tile: GalleryTileState,
    modifier: Modifier = Modifier,
) {
    val semantic = LocalBackupColors.current
    when (tile.phase) {
        Phase.SAVED, Phase.ALREADY_BACKED_UP -> {
            Surface(
                shape = CircleShape,
                color = semantic.verified.copy(alpha = 0.92f),
                contentColor = Color.White,
                modifier = modifier.size(24.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = GalleryIcons.CloudDone,
                        contentDescription = "Backed up",
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
        }
        Phase.UPLOADING -> {
            Surface(
                shape = CircleShape,
                color = Color.Black.copy(alpha = 0.72f),
                modifier = modifier.size(26.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(
                        progress = { tile.uploadFraction.coerceAtLeast(0.08f) },
                        color = semantic.transferringContainer,
                        trackColor = Color.White.copy(alpha = 0.25f),
                        strokeWidth = 2.5.dp,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
        Phase.CHECKING_SAVED_FILE, Phase.COMMITTING -> {
            Surface(
                shape = CircleShape,
                color = semantic.transferring.copy(alpha = 0.92f),
                modifier = modifier.size(26.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(
                        color = Color.White,
                        strokeWidth = 2.5.dp,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
        Phase.QUEUED, Phase.PAUSED, Phase.WAITING_FOR_PC -> {
            Surface(
                shape = CircleShape,
                color = semantic.waiting.copy(alpha = 0.92f),
                contentColor = Color.White,
                modifier = modifier.size(24.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = if (tile.phase == Phase.PAUSED) GalleryIcons.Pause else GalleryIcons.SyncQueue,
                        contentDescription = tile.statusLabel,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
        }
        Phase.FAILED -> {
            Surface(
                shape = CircleShape,
                color = semantic.failed.copy(alpha = 0.95f),
                contentColor = Color.White,
                modifier = modifier.size(24.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = GalleryIcons.CloudOff,
                        contentDescription = "Needs attention",
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
        }
        null, Phase.CANCELLED -> {
            Surface(
                shape = CircleShape,
                color = Color.Black.copy(alpha = 0.55f),
                contentColor = Color.White.copy(alpha = 0.85f),
                modifier = modifier.size(24.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = GalleryIcons.CloudOff,
                        contentDescription = "Not backed up",
                        modifier = Modifier.size(13.dp),
                    )
                }
            }
        }
    }
}

@Composable
internal fun SampleOrPlaceholderTile(
    item: GalleryItem,
    modifier: Modifier = Modifier,
) {
    val palette = remember(item.mediaId) {
        val hash = item.mediaId.hashCode().let { if (it < 0) -it else it }
        val presets = listOf(
            listOf(Color(0xFF1E3A5F), Color(0xFF3E7CB1)),
            listOf(Color(0xFF2D4739), Color(0xFF5C8D73)),
            listOf(Color(0xFF5B3758), Color(0xFFA05C7B)),
            listOf(Color(0xFF4A3F35), Color(0xFF9C7A54)),
            listOf(Color(0xFF2B3A67), Color(0xFF66999B)),
            listOf(Color(0xFF3B2C35), Color(0xFF7D5A68)),
        )
        presets[hash % presets.size]
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Brush.linearGradient(palette)),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(8.dp),
        ) {
            Icon(
                imageVector = if (item.isVideo) GalleryIcons.Videocam else GalleryIcons.PhotoLibrary,
                contentDescription = null,
                tint = Color.White.copy(alpha = 0.72f),
                modifier = Modifier.size(26.dp),
            )
            if (item.isSample) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = item.displayName.substringBeforeLast('.'),
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White.copy(alpha = 0.85f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun PermissionEmptyState(
    onAllowAccess: () -> Unit,
    onLoadSampleGallery: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Card(
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            modifier = Modifier.widthIn(max = 480.dp).fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.size(64.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = GalleryIcons.PhotoLibrary,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(32.dp),
                        )
                    }
                }
                Spacer(Modifier.height(16.dp))
                Text(
                    text = "Your Gallery & Cloud Backup",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "Allow access to photos and videos to browse your gallery by date and automatically back up to your PC with verified receipts.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(20.dp))
                Button(
                    onClick = onAllowAccess,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                ) {
                    Text("Allow photo & video access")
                }
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = onLoadSampleGallery,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                ) {
                    Text("Preview with sample gallery")
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EmptyGalleryState(
    onRefresh: () -> Unit,
    onLoadSampleGallery: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.widthIn(max = 460.dp),
        ) {
            Icon(
                imageVector = GalleryIcons.PhotoLibrary,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(48.dp),
            )
            Spacer(Modifier.height(12.dp))
            Text(
                text = "No photos or videos found",
                style = MaterialTheme.typography.titleMedium,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "Take a photo or add media to this device, then refresh.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(16.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(onClick = onRefresh, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text("Refresh")
                }
                OutlinedButton(onClick = onLoadSampleGallery, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text("Load samples")
                }
            }
        }
    }
}
