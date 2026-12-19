package com.backup.mobile.ui

import androidx.activity.compose.BackHandler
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
import androidx.compose.runtime.key
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.paging.LoadState
import androidx.paging.compose.LazyPagingItems
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.backup.mobile.data.GalleryAccessLevel
import com.backup.mobile.data.GalleryItem
import com.backup.mobile.data.QueueItemEntity
import com.backup.mobile.domain.Phase
import com.backup.mobile.ui.icons.GalleryIcons
import com.backup.mobile.ui.theme.LocalBackupColors
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GalleryHomeScreen(
    state: GalleryUiState,
    totalSpeedFlow: Flow<Long> = flowOf(0L),
    getCachedThumbnail: (String) -> ImageBitmap? = { null },
    pagedItems: LazyPagingItems<GalleryGridEntry>? = null,
    queueByMediaId: Map<String, QueueItemEntity> = emptyMap(),
    loadThumbnail: suspend (GalleryItem) -> ImageBitmap?,
    onRequestPermissions: () -> Unit,
    onLoadSampleGallery: () -> Unit,
    onRefreshGallery: () -> Unit,
    onOpenCloudSheet: () -> Unit,
    onOpenQueueTab: () -> Unit,
    onOpenSettings: () -> Unit,
    onSelectFilter: (GalleryFilter) -> Unit,
    onTileClick: (GalleryTileState) -> Unit,
    onTileLongPress: (GalleryTileState) -> Unit,
    onSelectAllVisible: () -> Unit,
    onClearSelection: () -> Unit,
    onBackUpSelected: () -> Unit,
    onDeleteSelected: () -> Unit = {},
    onBackUpAll: () -> Unit,
    onBackUpSection: (GalleryDateSection) -> Unit,
    onBackUpDay: (String) -> Unit,
    onPauseAll: () -> Unit,
    onResumeAll: () -> Unit,
    onRetryFailed: () -> Unit,
) {
    BackHandler(enabled = state.isSelectionMode, onBack = onClearSelection)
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
                    onDelete = onDeleteSelected,
                )
            } else {
                GalleryTopBar(
                    summary = state.cloudSummary,
                    onOpenCloudSheet = onOpenCloudSheet,
                )
            }

            if (state.accessLevel == GalleryAccessLevel.LIMITED && !state.usingSampleGallery && !state.isSelectionMode) {
                LimitedAccessBanner(
                    onManage = onRequestPermissions,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }

            val pagedRefreshing = pagedItems?.loadState?.refresh is LoadState.Loading
            val hasPagedItems = (pagedItems?.itemCount ?: 0) > 0
            when {
                state.accessLevel == GalleryAccessLevel.NOT_GRANTED && !state.usingSampleGallery -> {
                    PermissionEmptyState(
                        onAllowAccess = onRequestPermissions,
                        onLoadSampleGallery = onLoadSampleGallery,
                    )
                }
                (state.isLoadingGallery || pagedRefreshing) && state.allTiles.isEmpty() && !hasPagedItems -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            CircularProgressIndicator()
                            Spacer(Modifier.height(12.dp))
                            Text("Loading your gallery…", style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
                pagedItems?.loadState?.refresh is LoadState.Error && !state.usingSampleGallery && !hasPagedItems -> {
                    Column(
                        modifier = Modifier.fillMaxSize(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Text("Couldn’t load your gallery.")
                        TextButton(onClick = { pagedItems.retry() }) { Text("Retry") }
                    }
                }
                state.selectedFilter == GalleryFilter.All && state.allTiles.isEmpty() && !hasPagedItems -> {
                    EmptyGalleryState(
                        onRefresh = onRefreshGallery,
                        onLoadSampleGallery = onLoadSampleGallery,
                    )
                }
                else -> {
                    key(state.selectedFilter) {
                        GalleryContentGrid(
                            state = state,
                            totalSpeedFlow = totalSpeedFlow,
                            getCachedThumbnail = getCachedThumbnail,
                            pagedItems = pagedItems,
                            queueByMediaId = queueByMediaId,
                            loadThumbnail = loadThumbnail,
                            onOpenCloudSheet = onOpenCloudSheet,
                            onOpenQueueTab = onOpenQueueTab,
                            onOpenSettings = onOpenSettings,
                            onSelectFilter = onSelectFilter,
                            onTileClick = onTileClick,
                            onTileLongPress = onTileLongPress,
                            onBackUpAll = onBackUpAll,
                            onBackUpSection = onBackUpSection,
                            onBackUpDay = onBackUpDay,
                            onPauseAll = onPauseAll,
                            onResumeAll = onResumeAll,
                            onRetryFailed = onRetryFailed,
                        )
                    }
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
                    Icon(
                        imageVector = pillIcon,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    if (!compact) {
                        Text(
                            if (summary.state == CloudBannerState.ALL_BACKED_UP) "Backed up" else "Backup details",
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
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
    onDelete: () -> Unit,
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
            IconButton(onClick = onDelete, modifier = Modifier.size(48.dp)) {
                Icon(GalleryIcons.Delete, contentDescription = "Delete selected")
            }
            if (compact) {
                IconButton(onClick = onSelectAll, modifier = Modifier.size(48.dp)) {
                    Icon(GalleryIcons.CheckCircle, contentDescription = "Select loaded items")
                }
                FilledTonalButton(
                    onClick = onBackup,
                    contentPadding = PaddingValues(12.dp),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Icon(GalleryIcons.CloudUpload, contentDescription = "Back up to $destination")
                }
            } else {
                TextButton(onClick = onSelectAll, modifier = Modifier.heightIn(min = 48.dp)) { Text("Select loaded") }
                Button(onClick = onBackup, modifier = Modifier.heightIn(min = 48.dp)) { Text("Back up") }
            }
        }
    }
}

@Composable
private fun GalleryContentGrid(
    state: GalleryUiState,
    totalSpeedFlow: Flow<Long>,
    getCachedThumbnail: (String) -> ImageBitmap?,
    pagedItems: LazyPagingItems<GalleryGridEntry>?,
    queueByMediaId: Map<String, QueueItemEntity>,
    loadThumbnail: suspend (GalleryItem) -> ImageBitmap?,
    onOpenCloudSheet: () -> Unit,
    onOpenQueueTab: () -> Unit,
    onOpenSettings: () -> Unit,
    onSelectFilter: (GalleryFilter) -> Unit,
    onTileClick: (GalleryTileState) -> Unit,
    onTileLongPress: (GalleryTileState) -> Unit,
    onBackUpAll: () -> Unit,
    onBackUpSection: (GalleryDateSection) -> Unit,
    onBackUpDay: (String) -> Unit,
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
            item(span = { GridItemSpan(maxLineSpan) }, key = "selection-target", contentType = "selection") {
                Text(
                    "Upload to ${state.settings.destinationLabel}",
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        } else if (state.cloudSummary.state != CloudBannerState.ALL_BACKED_UP && !state.usingSampleGallery) {
            item(span = { GridItemSpan(maxLineSpan) }, key = "cloud-status-card", contentType = "banner") {
                CloudSyncBannerCard(
                    summary = state.cloudSummary,
                    needsPairing = state.pairedPc == null,
                    totalSpeedFlow = totalSpeedFlow,
                    onOpenCloudSheet = onOpenCloudSheet,
                    onOpenQueueTab = onOpenQueueTab,
                    onOpenSettings = onOpenSettings,
                    onBackUpAll = onBackUpAll,
                    onPauseAll = onPauseAll,
                    onResumeAll = onResumeAll,
                    onRetryFailed = onRetryFailed,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }
        }

        // Album / cloud status filter chips
        item(span = { GridItemSpan(maxLineSpan) }, key = "filter-chips", contentType = "filters") {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(state.filters, key = {
                    if (it is GalleryFilter.Album) "album:${it.bucketName}" else "filter:${it.label}"
                }) { filter ->
                    val count = state.filterCounts[filter]
                    FilterChip(
                        selected = state.selectedFilter == filter,
                        onClick = { onSelectFilter(filter) },
                        enabled = !state.isSelectionMode,
                        label = {
                            Text(
                                text = if (count == null) filter.label else "${filter.label} ($count)",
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

        val usePaging = pagedItems != null && !state.usingSampleGallery &&
            pagedItems.itemCount > 0

        if (usePaging) {
            if (pagedItems.loadState.refresh is LoadState.Error) {
                item(span = { GridItemSpan(maxLineSpan) }, key = "refresh-retry") {
                    TextButton(onClick = { pagedItems.retry() }, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text("Retry refreshing photos and videos")
                    }
                }
            }
            items(
                count = pagedItems.itemCount,
                span = { idx ->
                    if (pagedItems.peek(idx) is GalleryGridEntry.DateHeader) GridItemSpan(maxLineSpan) else GridItemSpan(1)
                },
                key = { idx ->
                    when (val entry = pagedItems.peek(idx)) {
                        is GalleryGridEntry.DateHeader -> "pheader-${entry.key}"
                        is GalleryGridEntry.MediaItem -> entry.item.mediaId
                        null -> "paging-$idx"
                    }
                },
                contentType = { idx ->
                    if (pagedItems.peek(idx) is GalleryGridEntry.DateHeader) "header" else "tile"
                },
            ) { idx ->
                when (val entry = pagedItems[idx]) {
                    is GalleryGridEntry.DateHeader -> {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = entry.title,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.weight(1f),
                            )
                            if (state.selectedFilter == GalleryFilter.NotBackedUp) {
                                TextButton(
                                    onClick = { onBackUpDay(entry.key) },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) { Text("Back up this day") }
                            }
                        }
                    }
                    is GalleryGridEntry.MediaItem -> {
                        val item = entry.item
                        val row = queueByMediaId[item.mediaId]?.takeIf { it.sourceVersion == item.sourceVersion }
                        val tile = remember(item, row) { GalleryStateMapper.mapTile(item, row) }
                        GalleryGridTile(
                            tile = tile,
                            selected = item.mediaId in state.selectedMediaIds,
                            selectionMode = state.isSelectionMode,
                            getCachedThumbnail = getCachedThumbnail,
                            loadThumbnail = loadThumbnail,
                            onClick = { onTileClick(tile) },
                            onLongPress = { onTileLongPress(tile) },
                        )
                    }
                    null -> Unit
                }
            }
            if (pagedItems.loadState.append is LoadState.Error) {
                item(span = { GridItemSpan(maxLineSpan) }, key = "paging-retry") {
                    TextButton(onClick = { pagedItems.retry() }) { Text("Retry loading photos and videos") }
                }
            }
        } else if (state.sections.isEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }, key = "filter-empty", contentType = "empty") {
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
                item(span = { GridItemSpan(maxLineSpan) }, key = "header-${section.key}", contentType = "header") {
                    DateSectionHeader(
                        section = section,
                        onBackUpSection = { onBackUpSection(section) },
                    )
                }
                items(
                    items = section.items,
                    key = { it.item.mediaId },
                    contentType = { "tile" },
                ) { tile ->
                    GalleryGridTile(
                        tile = tile,
                        selected = tile.item.mediaId in state.selectedMediaIds,
                        selectionMode = state.isSelectionMode,
                        getCachedThumbnail = getCachedThumbnail,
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
    needsPairing: Boolean,
    totalSpeedFlow: Flow<Long>,
    onOpenCloudSheet: () -> Unit,
    onOpenQueueTab: () -> Unit,
    onOpenSettings: () -> Unit,
    onBackUpAll: () -> Unit,
    onPauseAll: () -> Unit,
    onResumeAll: () -> Unit,
    onRetryFailed: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val semantic = LocalBackupColors.current
    val (containerColor, contentColor) = when (summary.tone) {
        SemanticTone.VERIFIED -> semantic.verifiedContainer to semantic.onVerifiedContainer
        SemanticTone.TRANSFERRING -> semantic.transferringContainer to semantic.onTransferringContainer
        SemanticTone.WAITING -> semantic.waitingContainer to semantic.onWaitingContainer
        SemanticTone.FAILED -> semantic.failedContainer to semantic.onFailedContainer
        SemanticTone.NEUTRAL -> MaterialTheme.colorScheme.surfaceVariant to MaterialTheme.colorScheme.onSurfaceVariant
    }
    val (actionLabel, onAction) = when (summary.state) {
        CloudBannerState.UPLOADING -> "Open queue" to onOpenQueueTab
        CloudBannerState.VERIFYING, CloudBannerState.COMMITTING -> "View progress" to onOpenQueueTab
        CloudBannerState.PAUSED -> "Resume" to onResumeAll
        CloudBannerState.NEEDS_ATTENTION -> "Retry failed" to onRetryFailed
        CloudBannerState.PENDING_BACKUP -> "Back up all" to onBackUpAll
        CloudBannerState.OFFLINE -> "Connection details" to onOpenCloudSheet
        CloudBannerState.EMPTY, CloudBannerState.ALL_BACKED_UP ->
            (if (needsPairing) "Pair PC" else "Open settings") to onOpenSettings
    }

    Surface(
        color = containerColor,
        contentColor = contentColor,
        shape = RoundedCornerShape(16.dp),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 4.dp)) {
            Text(summary.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            val progress = summary.progress
            val uploading = summary.state == CloudBannerState.UPLOADING
            val speed = if (uploading && progress != null && progress < 1f) {
                totalSpeedFlow.collectAsStateWithLifecycle(initialValue = 0L).value
            } else 0L
            Text(
                text = if (speed > 0L) "${summary.subtitle} · ${GalleryStateMapper.formatSpeed(speed)}" else summary.subtitle,
                style = MaterialTheme.typography.bodySmall,
            )
            if (uploading && progress != null) {
                LinearProgressIndicator(
                    progress = { progress },
                    color = contentColor,
                    trackColor = contentColor.copy(alpha = 0.16f),
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                )
            }
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            ) {
                if (uploading) {
                    TextButton(onClick = onPauseAll, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text("Pause all", color = contentColor)
                    }
                }
                TextButton(
                    onClick = onAction,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(actionLabel, color = contentColor)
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
    getCachedThumbnail: (String) -> ImageBitmap?,
    loadThumbnail: suspend (GalleryItem) -> ImageBitmap?,
    onClick: () -> Unit,
    onLongPress: () -> Unit,
) {
    var bitmap by remember(tile.item.mediaId) {
        mutableStateOf(if (tile.item.isSample) null else getCachedThumbnail(tile.item.mediaId))
    }
    LaunchedEffect(tile.item.mediaId) {
        if (bitmap == null && !tile.item.isSample) {
            bitmap = loadThumbnail(tile.item)
        }
    }
    val tileDescription = buildString {
        append(if (tile.item.isVideo) "Video " else "Photo ")
        append(tile.item.displayName)
        append(", ")
        append(tile.statusLabel)
    }

    val innerPadding = if (selected) 5.dp else 0.dp
    Box(
        modifier = Modifier
            .aspectRatio(1f)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .semantics {
                contentDescription = tileDescription
                if (selectionMode) this.selected = selected
            }
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongPress,
                onLongClickLabel = "Select item",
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
                        contentDescription = null,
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
                color = semantic.transferringContainer,
                contentColor = semantic.onTransferringContainer,
                modifier = modifier.size(26.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(GalleryIcons.SyncQueue, contentDescription = null, modifier = Modifier.size(14.dp))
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
                        contentDescription = null,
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
                        contentDescription = null,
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
                        contentDescription = null,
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
                    text = "Access your photo library",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "Choose which photos and videos you want to view and back up to your PC.",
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
