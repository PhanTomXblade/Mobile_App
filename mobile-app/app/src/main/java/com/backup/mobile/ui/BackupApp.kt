package com.backup.mobile.ui

import android.app.Activity
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.compose.collectAsLazyPagingItems
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import com.backup.mobile.data.GalleryItem
import com.backup.mobile.data.HistoryEntity
import com.backup.mobile.data.QueueItemEntity
import com.backup.mobile.domain.Phase
import com.backup.mobile.data.UploadMode
import com.backup.mobile.ui.icons.GalleryIcons
import com.backup.mobile.ui.theme.LocalBackupColors
import kotlinx.coroutines.flow.Flow
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackupApp(vm: MainViewModel) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var showCloudSheet by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current

    val uiState by vm.uiState.collectAsStateWithLifecycle()
    val pagedItems = if (tab == 0) vm.pagedGallery.collectAsLazyPagingItems() else null
    val queueByMediaId = if (tab == 0) vm.queueByMediaId.collectAsStateWithLifecycle().value else emptyMap()
    val manual by vm.manualRequest.collectAsStateWithLifecycle()
    val queueBadgeCount by vm.activeQueueBadgeCount.collectAsStateWithLifecycle()
    val screenState = rememberSaveableStateHolder()

    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(uiState.snackbarMessage) {
        val msg = uiState.snackbarMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        vm.dismissSnackbar()
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        vm.onPermissionsResult()
    }

    val deleteConsentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        vm.onDeleteConsentResult(result.resultCode == Activity.RESULT_OK)
    }

    val pendingDeleteConsent by vm.pendingDeleteConsent.collectAsStateWithLifecycle()
    LaunchedEffect(pendingDeleteConsent) {
        val req = pendingDeleteConsent ?: return@LaunchedEffect
        deleteConsentLauncher.launch(IntentSenderRequest.Builder(req.intentSender).build())
    }

    var pendingLegacyDeleteItems by remember { mutableStateOf<List<GalleryItem>?>(null) }
    fun triggerDelete(items: List<GalleryItem>) {
        if (items.isEmpty()) return
        if (Build.VERSION.SDK_INT >= 30) {
            vm.deleteItems(items)
        } else {
            pendingLegacyDeleteItems = items
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME &&
                vm.mediaSource.checkAccessLevel() != vm.uiState.value.accessLevel
            ) {
                vm.onPermissionsResult()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Box(Modifier.fillMaxSize()) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val scale = LocalDensity.current.fontScale
        val useRail = maxWidth >= 600.dp || (maxWidth >= 440.dp && maxHeight < 420.dp)
        val iconsOnly = if (useRail) maxHeight < 360.dp || scale > 1.25f else maxWidth < 252.dp * scale || maxHeight < 300.dp

        @Composable
        fun queueBadgeIcon() {
            BadgedBox(
                badge = {
                    if (queueBadgeCount > 0) {
                        Badge { Text(if (queueBadgeCount > 99) "99+" else queueBadgeCount.toString()) }
                    }
                },
            ) {
                Icon(GalleryIcons.CloudUpload, contentDescription = if (iconsOnly) "Backups" else null)
            }
        }

        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            contentWindowInsets = WindowInsets.safeDrawing,
            snackbarHost = { SnackbarHost(snackbarHostState) },
            bottomBar = {
                if (!useRail) {
                    NavigationBar(
                        containerColor = MaterialTheme.colorScheme.surface,
                    ) {
                        NavigationBarItem(
                            selected = tab == 0,
                            onClick = { tab = 0 },
                            icon = { Icon(GalleryIcons.PhotoLibrary, contentDescription = if (iconsOnly) "Photos" else null) },
                            label = if (iconsOnly) null else ({ Text("Photos") }),
                            modifier = Modifier.heightIn(min = 48.dp),
                        )
                        NavigationBarItem(
                            selected = tab == 1,
                            onClick = { tab = 1 },
                            icon = { queueBadgeIcon() },
                            label = if (iconsOnly) null else ({ Text("Backups") }),
                            modifier = Modifier.heightIn(min = 48.dp),
                        )
                        NavigationBarItem(
                            selected = tab == 2,
                            onClick = { tab = 2 },
                            icon = { Icon(GalleryIcons.SyncQueue, contentDescription = if (iconsOnly) "Settings" else null) },
                            label = if (iconsOnly) null else ({ Text("Settings") }),
                            modifier = Modifier.heightIn(min = 48.dp),
                        )
                    }
                }
            },
        ) { pad ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(pad)
                    .consumeWindowInsets(pad),
            ) {
                if (useRail) {
                    NavigationRail(
                        containerColor = MaterialTheme.colorScheme.surface,
                        modifier = Modifier
                            .fillMaxHeight()
                            .verticalScroll(rememberScrollState()),
                    ) {
                        Spacer(Modifier.height(12.dp))
                        NavigationRailItem(
                            selected = tab == 0,
                            onClick = { tab = 0 },
                            icon = { Icon(GalleryIcons.PhotoLibrary, contentDescription = if (iconsOnly) "Photos" else null) },
                            label = if (iconsOnly) null else ({ Text("Photos") }),
                        )
                        NavigationRailItem(
                            selected = tab == 1,
                            onClick = { tab = 1 },
                            icon = { queueBadgeIcon() },
                            label = if (iconsOnly) null else ({ Text("Backups") }),
                        )
                        NavigationRailItem(
                            selected = tab == 2,
                            onClick = { tab = 2 },
                            icon = { Icon(GalleryIcons.SyncQueue, contentDescription = if (iconsOnly) "Settings" else null) },
                            label = if (iconsOnly) null else ({ Text("Settings") }),
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                ) {
                    screenState.SaveableStateProvider(tab) {
                        when (tab) {
                            0 -> GalleryHomeScreen(
                                state = uiState,
                                totalSpeedFlow = vm.totalUploadSpeed,
                                getCachedThumbnail = vm::getCachedThumbnail,
                                pagedItems = pagedItems,
                                queueByMediaId = queueByMediaId,
                                loadThumbnail = vm::loadThumbnail,
                                onRequestPermissions = {
                                    permissionLauncher.launch(vm.mediaSource.requiredPermissions())
                                },
                                onLoadSampleGallery = vm::loadSampleGallery,
                                onRefreshGallery = vm::refreshGallery,
                                onOpenCloudSheet = { showCloudSheet = true },
                                onOpenQueueTab = { tab = 1 },
                                onOpenSettings = { tab = 2 },
                                onSelectFilter = vm::selectFilter,
                                onTileClick = { tile ->
                                    if (uiState.isSelectionMode) {
                                        vm.toggleSelection(tile.item.mediaId)
                                    } else {
                                        vm.openViewer(tile.item.mediaId)
                                    }
                                },
                                onTileLongPress = { tile -> vm.toggleSelection(tile.item.mediaId) },
                                onSelectAllVisible = {
                                    val presented = pagedItems?.itemSnapshotList?.items.orEmpty()
                                    vm.selectAllVisible(presented.filterIsInstance<GalleryGridEntry.MediaItem>().map { it.item })
                                },
                                onClearSelection = vm::clearSelection,
                                onBackUpSelected = vm::backUpSelected,
                                onDeleteSelected = {
                                    if (Build.VERSION.SDK_INT >= 30) {
                                        vm.deleteSelected()
                                    } else {
                                        val selected = vm.resolveItems(uiState.selectedMediaIds)
                                        if (selected.isNotEmpty()) pendingLegacyDeleteItems = selected
                                    }
                                },
                                onBackUpAll = vm::backUpAllPending,
                                onBackUpSection = vm::backUpSection,
                                onBackUpDay = vm::backUpDay,
                                onPauseAll = vm::pauseAll,
                                onResumeAll = vm::resumeAll,
                                onRetryFailed = vm::retryAllFailed,
                            )
                            1 -> {
                                val queue by vm.queue.collectAsStateWithLifecycle()
                                val history by vm.history.collectAsStateWithLifecycle()
                                val computers by vm.computers.collectAsStateWithLifecycle()
                                UploadHistoryScreen(
                                    destination = uiState.pairedPc?.takeIf { computers.size > 1 }?.let { "${it.pcName} · ${it.host}" },
                                    queue = queue,
                                    history = history,
                                    observeItemSpeed = vm::observeItemSpeed,
                                    onVerify = vm::verifyHistory,
                                    onBackUpAll = vm::backUpAllPending,
                                    onPauseAll = vm::pauseAll,
                                    onResumeAll = vm::resumeAll,
                                    onRetryFailed = vm::retryAllFailed,
                                    onCancelAll = vm::cancelAll,
                                    onPauseItem = vm::pauseItem,
                                    onResumeItem = vm::resumeItem,
                                    onCancelItem = vm::cancelItem,
                                )
                            }
                            else -> {
                                val computers by vm.computers.collectAsStateWithLifecycle()
                                CloudSettingsScreen(
                                    settings = uiState.settings,
                                    onToggleAutoBackup = vm::setAutoBackup,
                                    onToggleWifiOnly = vm::setWifiOnly,
                                    onToggleChargingOnly = vm::setChargingOnly,
                                    onSelectScope = vm::setBackupScope,
                                    onMediaTypes = vm::setMediaTypes,
                                    onUploadMode = vm::setUploadMode,
                                    computers = computers,
                                    onSelectPc = vm::selectPc,
                                    paired = uiState.pairedPc,
                                    pairing = uiState.pairing,
                                    connection = uiState.connection,
                                    onScanQr = {
                                        val options = GmsBarcodeScannerOptions.Builder()
                                            .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
                                            .build()
                                        GmsBarcodeScanning.getClient(context, options).startScan()
                                            .addOnSuccessListener { vm.startPairing(it.rawValue) }
                                            .addOnFailureListener {
                                                vm.reportPairingError("The scanner isn't available. Use \"Enter pairing link instead\".")
                                            }
                                    },
                                    onSubmitLink = vm::startPairing,
                                    onCancelPairing = vm::cancelPairing,
                                    onDismissPairingError = vm::dismissPairingError,
                                    onCheckConnection = vm::checkConnection,
                                    onUnpair = vm::unpair,
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // Full-screen photo/video lightbox viewer
    val viewerId = uiState.viewerMediaId
    if (viewerId != null && tab == 0) {
        val viewerList = when {
            uiState.filteredTiles.any { it.item.mediaId == viewerId } -> uiState.filteredTiles
            uiState.allTiles.any { it.item.mediaId == viewerId } -> uiState.allTiles
            else -> pagedItems?.itemSnapshotList?.items.orEmpty()
                .filterIsInstance<GalleryGridEntry.MediaItem>()
                .map { entry ->
                    val row = queueByMediaId[entry.item.mediaId]?.takeIf { it.sourceVersion == entry.item.sourceVersion }
                    GalleryStateMapper.mapTile(entry.item, row)
                }
        }
        PhotoViewerOverlay(
            tiles = viewerList,
            currentMediaId = viewerId,
            destinationLabel = uiState.settings.destinationLabel,
            loadPreview = vm::loadPreview,
            onSelectMedia = vm::openViewer,
            onDismiss = vm::closeViewer,
            onBackUpSingle = vm::backUpSingle,
            onPauseItem = vm::pauseItem,
            onResumeItem = vm::resumeItem,
            onCancelItem = vm::cancelItem,
            onDeleteSingle = { item -> triggerDelete(listOf(item)) },
        )
    }

    pendingLegacyDeleteItems?.let { itemsToDelete ->
        val count = itemsToDelete.size
        PairingDialog(
            onDismissRequest = { pendingLegacyDeleteItems = null },
            title = "Delete from this phone?",
            text = {
                Text(
                    "Remove $count ${if (count == 1) "item" else "items"} from your phone? " +
                        "Backed-up copies on your PC will not be deleted.",
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        pendingLegacyDeleteItems = null
                        vm.deleteItems(itemsToDelete)
                    },
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingLegacyDeleteItems = null }) {
                    Text("Cancel")
                }
            },
        )
    }

    manual?.let { request ->
        var chosen by rememberSaveable(request) { mutableStateOf(arrayListOf(request.selected)) }
        PairingDialog(
            onDismissRequest = { vm.manualRequest.value = null },
            title = "Choose backup PCs",
            text = {
                Column {
                    val count = request.items.size
                    Text("Send $count ${if (count == 1) "file" else "files"} to each checked PC.")
                    for (pc in request.pcs) {
                        val checked = pc.targetId in chosen
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            androidx.compose.material3.Checkbox(
                                checked = checked,
                                onCheckedChange = {
                                    chosen = ArrayList(if (it) chosen + pc.targetId else chosen - pc.targetId)
                                },
                            )
                            Text("${pc.pcName} · ${pc.host} · ${pc.certSha256.take(8)}")
                        }
                    }
                }
            },
            confirmButton = {
                Button(enabled = chosen.isNotEmpty(), onClick = { vm.submitManual(request, chosen.toSet()) }) {
                    Text("Back up")
                }
            },
            dismissButton = { TextButton(onClick = { vm.manualRequest.value = null }) { Text("Cancel") } },
        )
    }

    // Cloud status bottom sheet
    if (showCloudSheet) {
        CloudStatusSheet(
            state = uiState,
            onDismiss = { showCloudSheet = false },
            onToggleAutoBackup = vm::setAutoBackup,
            onBackUpAll = vm::backUpAllPending,
            onPauseAll = vm::pauseAll,
            onResumeAll = vm::resumeAll,
            onRetryFailed = vm::retryAllFailed,
            onOpenQueue = { tab = 1 },
            onOpenSettings = { tab = 2 },
        )
    }
    }
}

@Composable
private fun ScreenHeading(title: String, short: String = title) {
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        val compact = maxWidth < 220.dp * LocalDensity.current.fontScale || maxHeight < 380.dp
        Text(
            if (compact) short else title,
            style = if (compact) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun UploadHistoryScreen(
    destination: String?,
    queue: List<QueueItemEntity>,
    history: List<HistoryEntity>,
    observeItemSpeed: (Long) -> Flow<Long>,
    onVerify: (HistoryEntity) -> Unit,
    onBackUpAll: () -> Unit,
    onPauseAll: () -> Unit,
    onResumeAll: () -> Unit,
    onRetryFailed: () -> Unit,
    onCancelAll: () -> Unit,
    onPauseItem: (Long) -> Unit,
    onResumeItem: (Long) -> Unit,
    onCancelItem: (Long) -> Unit,
) {
    val activeOrPending = remember(queue) {
        GalleryStateMapper.sortActiveQueue(queue)
    }
    val hasPausable = remember(activeOrPending) {
        activeOrPending.any {
            it.phase == Phase.QUEUED.name || it.phase == Phase.UPLOADING.name || it.phase == Phase.WAITING_FOR_PC.name
        }
    }
    val hasResumable = remember(activeOrPending) {
        activeOrPending.any {
            it.phase == Phase.PAUSED.name || it.phase == Phase.WAITING_FOR_PC.name
        }
    }
    val hasFailed = remember(activeOrPending) {
        activeOrPending.any { it.phase == Phase.FAILED.name }
    }

    Column(Modifier.fillMaxSize()) {
        ScreenHeading("Backups")
        if (destination != null) Text(destination, modifier = Modifier.padding(horizontal = 16.dp),
            style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        val actions: @Composable () -> Unit = {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (hasPausable) {
                    TextButton(onClick = onPauseAll, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text("Pause all")
                    }
                }
                if (hasResumable) {
                    TextButton(onClick = onResumeAll, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text("Resume all")
                    }
                }
                if (hasFailed) {
                    TextButton(onClick = onRetryFailed, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text("Retry failed")
                    }
                }
                if (activeOrPending.isNotEmpty()) {
                    TextButton(onClick = onCancelAll, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text("Cancel all")
                    }
                }
            }
        }

        if (activeOrPending.isEmpty() && history.isEmpty()) {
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
                        imageVector = GalleryIcons.CloudDone,
                        contentDescription = null,
                        tint = LocalBackupColors.current.verified,
                        modifier = Modifier.size(48.dp),
                    )
                    Spacer(Modifier.height(12.dp))
                    Text("Upload queue is clear", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "Select photos in the gallery or tap Back up all to start syncing to your PC.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(16.dp))
                    Button(onClick = onBackUpAll, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text("Back up all unbacked items")
                    }
                }
            }
        } else {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                LazyColumn(
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.widthIn(max = 720.dp).fillMaxSize(),
                ) {
                item(key = "queue-actions") { actions() }
                if (activeOrPending.isNotEmpty()) {
                    item(key = "section-pending") {
                        Text(
                            text = "In progress & queued (${activeOrPending.size})",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    items(activeOrPending, key = { it.id }) { item ->
                        val speed = if (item.phase == Phase.UPLOADING.name) {
                            remember(item.id, observeItemSpeed) { observeItemSpeed(item.id) }
                                .collectAsStateWithLifecycle(initialValue = 0L).value
                        } else 0L
                        QueueItemCard(
                            item = item,
                            speedBytesPerSec = speed,
                            onPause = { onPauseItem(item.id) },
                            onResume = { onResumeItem(item.id) },
                            onCancel = { onCancelItem(item.id) },
                        )
                    }
                }

                if (history.isNotEmpty()) {
                    item(key = "section-verified") {
                        Text(
                            text = "Backup history (${history.size})",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 8.dp),
                        )
                    }
                    items(history, key = { "h-${it.id}" }) { h -> HistoryRowCard(h) { onVerify(h) } }
                }
            }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun QueueItemCard(
    item: QueueItemEntity,
    speedBytesPerSec: Long,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onCancel: () -> Unit,
) {
    val phase = runCatching { Phase.valueOf(item.phase) }.getOrDefault(Phase.QUEUED)
    val frac = GalleryStateMapper.uploadFraction(item)
    val pct = (frac * 100f).toInt()
    val statusText = GalleryStateMapper.qualifiedStatusLabel(phase, pct, item.blockReason, speedBytesPerSec)
    val tone = GalleryStateMapper.semanticToneFor(phase)
    val semantic = LocalBackupColors.current

    val chipBg = when (tone) {
        SemanticTone.VERIFIED -> semantic.verifiedContainer
        SemanticTone.TRANSFERRING -> semantic.transferringContainer
        SemanticTone.WAITING -> semantic.waitingContainer
        SemanticTone.FAILED -> semantic.failedContainer
        SemanticTone.NEUTRAL -> MaterialTheme.colorScheme.surfaceVariant
    }
    val chipFg = when (tone) {
        SemanticTone.VERIFIED -> semantic.onVerifiedContainer
        SemanticTone.TRANSFERRING -> semantic.onTransferringContainer
        SemanticTone.WAITING -> semantic.onWaitingContainer
        SemanticTone.FAILED -> semantic.onFailedContainer
        SemanticTone.NEUTRAL -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val progressColor = when (tone) {
        SemanticTone.VERIFIED -> semantic.verified
        SemanticTone.TRANSFERRING -> semantic.transferring
        SemanticTone.WAITING -> semantic.waiting
        SemanticTone.FAILED -> semantic.failed
        SemanticTone.NEUTRAL -> MaterialTheme.colorScheme.primary
    }

    Card(
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Column {
                    Text(
                        text = item.displayName,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = GalleryStateMapper.formatFileSize(item.sizeBytes),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = chipBg,
                    contentColor = chipFg,
                ) {
                    Text(
                        text = phase.label,
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
            }

            // Progress bar (qualified upload progress — never shown as backed up until receipt arrives)
            if (phase == Phase.UPLOADING || phase == Phase.PAUSED) {
                LinearProgressIndicator(
                    progress = { frac },
                    color = progressColor,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(RoundedCornerShape(3.dp)),
                )
            } else if (phase == Phase.CHECKING_SAVED_FILE || phase == Phase.COMMITTING) {
                LinearProgressIndicator(
                    color = progressColor,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(RoundedCornerShape(3.dp)),
                )
            }

            Text(
                text = statusText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            // Action row respecting backup-screen-review cancel/commit rules
            if (!phase.terminal) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    when (phase) {
                        Phase.QUEUED, Phase.UPLOADING -> {
                            FilledTonalButton(onClick = onPause, modifier = Modifier.heightIn(min = 48.dp)) {
                                Text("Pause")
                            }
                            TextButton(onClick = onCancel, modifier = Modifier.heightIn(min = 48.dp)) {
                                Text("Cancel")
                            }
                        }
                        Phase.PAUSED, Phase.WAITING_FOR_PC -> {
                            FilledTonalButton(onClick = onResume, modifier = Modifier.heightIn(min = 48.dp)) {
                                Text("Resume")
                            }
                            TextButton(onClick = onCancel, modifier = Modifier.heightIn(min = 48.dp)) {
                                Text("Cancel")
                            }
                        }
                        Phase.CHECKING_SAVED_FILE, Phase.COMMITTING -> {
                            TextButton(onClick = onCancel, modifier = Modifier.heightIn(min = 48.dp)) {
                                Text("Checking final result…")
                            }
                        }
                        else -> Unit
                    }
                }
            } else if (phase == Phase.FAILED) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(onClick = onResume, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text("Retry")
                    }
                    TextButton(onClick = onCancel, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text("Dismiss")
                    }
                }
            }
        }
    }
}

@Composable
private fun HistoryRowCard(h: HistoryEntity, onVerify: () -> Unit) {
    val semantic = LocalBackupColors.current
    val timeLabel = remember(h.completedAt) {
        DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(h.completedAt))
    }
    Card(shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                imageVector = GalleryIcons.CloudDone,
                contentDescription = if (h.outcome == "RETIRED") "Previous backup" else "Verified backup",
                tint = if (h.outcome == "RETIRED") semantic.failed else semantic.verified,
                modifier = Modifier.size(24.dp),
            )
            Column(Modifier.weight(1f)) {
                Text(
                    text = h.displayName,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = if (h.outcome == "RETIRED") "PC copy changed or missing" else "Verified on ${h.destinationLabel} • ${GalleryStateMapper.formatFileSize(h.sizeBytes)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = timeLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (h.outcome != "RETIRED") TextButton(onClick = onVerify, modifier = Modifier.heightIn(min = 48.dp)) { Text("Verify") }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun CloudSettingsScreen(
    settings: BackupSettings,
    onToggleAutoBackup: (Boolean) -> Unit,
    onToggleWifiOnly: (Boolean) -> Unit,
    onToggleChargingOnly: (Boolean) -> Unit,
    onSelectScope: (BackupScope) -> Unit,
    onMediaTypes: (Boolean, Boolean) -> Unit,
    onUploadMode: (UploadMode) -> Unit,
    computers: List<com.backup.mobile.data.PairedPcEntity>,
    onSelectPc: (String) -> Unit,
    paired: com.backup.mobile.data.PairedPcEntity?,
    pairing: PairingUiState,
    connection: ConnectionStatus,
    onScanQr: () -> Unit,
    onSubmitLink: (String) -> Unit,
    onCancelPairing: () -> Unit,
    onDismissPairingError: () -> Unit,
    onCheckConnection: () -> Unit,
    onUnpair: () -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        ScreenHeading("Backup Settings", "Settings")
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            modifier = Modifier
                .widthIn(max = 720.dp)
                    .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            PairedPcCard(
                paired = paired,
                pairing = pairing,
                connection = connection,
                onScanQr = onScanQr,
                onSubmitLink = onSubmitLink,
                onCancelPairing = onCancelPairing,
                onDismissError = onDismissPairingError,
                onCheckConnection = onCheckConnection,
                onUnpair = onUnpair,
            )

            Card(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (computers.size > 1) {
                        Text("Viewing backups for", style = MaterialTheme.typography.titleMedium)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            computers.forEach { pc ->
                                FilterChip(
                                    selected = paired?.targetId == pc.targetId,
                                    onClick = { onSelectPc(pc.targetId) },
                                    label = { Text("${pc.pcName} · ${pc.host} · ${pc.certSha256.take(8)}") },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                )
                            }
                        }
                        Text(
                            "Photos, history and queue controls show the selected PC. Other backups keep running.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        HorizontalDivider()
                    }
                    Text(
                        text = "Backup preferences",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    SettingsToggleRow(
                        title = "Auto-backup",
                        subtitle = "Automatically back up to ${paired?.pcName ?: "your PC"}. Enable separately for each PC.",
                        checked = settings.autoBackupEnabled,
                        onCheckedChange = onToggleAutoBackup,
                    )
                    HorizontalDivider()
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Backup scope and transfer settings apply to all PCs", style = MaterialTheme.typography.titleSmall)
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            BackupScope.entries.forEach { scope ->
                                FilterChip(
                                    selected = settings.scope == scope,
                                    onClick = { onSelectScope(scope) },
                                    label = { Text(scope.label) },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                )
                            }
                        }
                    }
                    HorizontalDivider()
                    SettingsToggleRow(
                        title = "Photos", subtitle = "Include photos in automatic backup",
                        checked = settings.includePhotos,
                        onCheckedChange = { onMediaTypes(it, settings.includeVideos) },
                    )
                    SettingsToggleRow(
                        title = "Videos", subtitle = "Include videos in automatic backup",
                        checked = settings.includeVideos,
                        onCheckedChange = { onMediaTypes(settings.includePhotos, it) },
                    )
                    HorizontalDivider()
                    Text("Simultaneous uploads", style = MaterialTheme.typography.titleSmall)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        UploadMode.entries.forEach { mode ->
                            FilterChip(
                                selected = settings.uploadMode == mode,
                                onClick = { onUploadMode(mode) },
                                label = { Text("${mode.label} (${mode.slots?.toString() ?: "1–6"})") },
                                modifier = Modifier.heightIn(min = 48.dp),
                            )
                        }
                    }
                    Text(
                        when (settings.uploadMode) {
                            UploadMode.ADAPTIVE -> "Uses 1 file when battery is low, power saving is on or the phone is hot. Otherwise uses 4 on unmetered Wi-Fi, 6 while charging on that Wi-Fi, or 2 on other networks."
                            UploadMode.BATTERY_SAVER -> "Uploads one file at a time to reduce battery use."
                            else -> "Up to ${settings.uploadMode.slots} files at once. Higher limits can use more power and memory."
                        } + " Active files finish when you lower the limit.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    HorizontalDivider()
                    SettingsToggleRow(
                        title = "Wi-Fi only",
                        subtitle = "Upload only over local Wi-Fi network",
                        checked = settings.wifiOnly,
                        onCheckedChange = onToggleWifiOnly,
                    )
                    SettingsToggleRow(
                        title = "Charging required",
                        subtitle = "Wait until device is plugged in before syncing",
                        checked = settings.chargingOnly,
                        onCheckedChange = onToggleChargingOnly,
                    )
                }
            }
        }
        }
    }
}

@Composable
private fun SettingsToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
