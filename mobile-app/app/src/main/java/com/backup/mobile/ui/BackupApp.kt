package com.backup.mobile.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import com.backup.mobile.data.HistoryEntity
import com.backup.mobile.data.QueueItemEntity
import com.backup.mobile.domain.Phase
import com.backup.mobile.ui.icons.GalleryIcons
import com.backup.mobile.ui.theme.LocalBackupColors
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackupApp(vm: MainViewModel) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var showCloudSheet by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current

    val uiState by vm.uiState.collectAsState()
    val queue by vm.queue.collectAsState()
    val history by vm.history.collectAsState()
    val queueBadgeCount by vm.activeQueueBadgeCount.collectAsState()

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

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = tab == 0,
                    onClick = { tab = 0 },
                    icon = { Icon(GalleryIcons.PhotoLibrary, contentDescription = null) },
                    label = { Text("Photos") },
                    modifier = Modifier.heightIn(min = 48.dp),
                )
                NavigationBarItem(
                    selected = tab == 1,
                    onClick = { tab = 1 },
                    icon = {
                        BadgedBox(
                            badge = {
                                if (queueBadgeCount > 0) {
                                    Badge { Text(if (queueBadgeCount > 99) "99+" else queueBadgeCount.toString()) }
                                }
                            },
                        ) {
                            Icon(GalleryIcons.CloudUpload, contentDescription = null)
                        }
                    },
                    label = { Text("Upload History") },
                    modifier = Modifier.heightIn(min = 48.dp),
                )
                NavigationBarItem(
                    selected = tab == 2,
                    onClick = { tab = 2 },
                    icon = { Icon(GalleryIcons.SyncQueue, contentDescription = null) },
                    label = { Text("Settings") },
                    modifier = Modifier.heightIn(min = 48.dp),
                )
            }
        },
    ) { pad ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(pad),
        ) {
            when (tab) {
                0 -> GalleryHomeScreen(
                    state = uiState,
                    loadThumbnail = vm::loadThumbnail,
                    onRequestPermissions = {
                        permissionLauncher.launch(vm.mediaSource.requiredPermissions())
                    },
                    onLoadSampleGallery = vm::loadSampleGallery,
                    onRefreshGallery = vm::refreshGallery,
                    onOpenCloudSheet = { showCloudSheet = true },
                    onOpenQueueTab = { tab = 1 },
                    onSelectFilter = vm::selectFilter,
                    onTileClick = { tile ->
                        if (uiState.isSelectionMode) {
                            vm.toggleSelection(tile.item.mediaId)
                        } else {
                            vm.openViewer(tile.item.mediaId)
                        }
                    },
                    onTileLongPress = { tile -> vm.toggleSelection(tile.item.mediaId) },
                    onSelectAllVisible = vm::selectAllVisible,
                    onClearSelection = vm::clearSelection,
                    onBackUpSelected = vm::backUpSelected,
                    onBackUpAll = vm::backUpAllPending,
                    onBackUpSection = vm::backUpSection,
                    onPauseAll = vm::pauseAll,
                    onResumeAll = vm::resumeAll,
                    onRetryFailed = vm::retryAllFailed,
                )
                1 -> UploadHistoryScreen(
                    queue = queue,
                    history = history,
                    summary = uiState.cloudSummary,
                    onBackUpAll = vm::backUpAllPending,
                    onPauseAll = vm::pauseAll,
                    onResumeAll = vm::resumeAll,
                    onRetryFailed = vm::retryAllFailed,
                    onPauseItem = vm::pauseItem,
                    onResumeItem = vm::resumeItem,
                    onCancelItem = vm::cancelItem,
                )
                else -> CloudSettingsScreen(
                    settings = uiState.settings,
                    onToggleAutoBackup = vm::setAutoBackup,
                    onToggleWifiOnly = vm::setWifiOnly,
                    onToggleChargingOnly = vm::setChargingOnly,
                    onSelectScope = vm::setBackupScope,
                    onTogglePcOnline = vm::setPcOnline,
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

    // Full-screen photo/video lightbox viewer
    val viewerId = uiState.viewerMediaId
    if (viewerId != null) {
        val viewerList = if (uiState.filteredTiles.any { it.item.mediaId == viewerId }) {
            uiState.filteredTiles
        } else {
            uiState.allTiles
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun UploadHistoryScreen(
    queue: List<QueueItemEntity>,
    history: List<HistoryEntity>,
    summary: CloudSummary,
    onBackUpAll: () -> Unit,
    onPauseAll: () -> Unit,
    onResumeAll: () -> Unit,
    onRetryFailed: () -> Unit,
    onPauseItem: (Long) -> Unit,
    onResumeItem: (Long) -> Unit,
    onCancelItem: (Long) -> Unit,
) {
    val activeOrPending = remember(queue) {
        queue.filter { row ->
            val p = runCatching { Phase.valueOf(row.phase) }.getOrNull()
            p != null && !p.isBackedUp && p != Phase.CANCELLED
        }
    }

    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = {
                Text(
                    text = "Upload History",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold,
                )
            },
            actions = {
                if (summary.activeCount > 0 || summary.remainingCount > 0) {
                    if (summary.pausedCount > 0 && summary.activeCount == 0) {
                        TextButton(onClick = onResumeAll, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text("Resume all")
                        }
                    } else if (summary.activeCount > 0) {
                        TextButton(onClick = onPauseAll, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text("Pause all")
                        }
                    }
                }
                if (summary.failedCount > 0) {
                    TextButton(onClick = onRetryFailed, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text("Retry failed")
                    }
                }
            },
        )

        if (activeOrPending.isEmpty() && history.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(24.dp),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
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
            LazyColumn(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                if (activeOrPending.isNotEmpty()) {
                    item(key = "section-pending") {
                        Text(
                            text = "In progress & queued (${activeOrPending.size})",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    items(activeOrPending, key = { it.id }) { item ->
                        QueueItemCard(
                            item = item,
                            onPause = { onPauseItem(item.id) },
                            onResume = { onResumeItem(item.id) },
                            onCancel = { onCancelItem(item.id) },
                        )
                    }
                }

                if (history.isNotEmpty()) {
                    item(key = "section-verified") {
                        Text(
                            text = "Verified backups (${history.size})",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 8.dp),
                        )
                    }
                    items(history, key = { "h-${it.id}" }) { h -> HistoryRowCard(h) }
                }
            }
        }
    }
}

@Composable
private fun QueueItemCard(
    item: QueueItemEntity,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onCancel: () -> Unit,
) {
    val phase = runCatching { Phase.valueOf(item.phase) }.getOrDefault(Phase.QUEUED)
    val frac = GalleryStateMapper.uploadFraction(item)
    val pct = (frac * 100f).toInt()
    val statusText = GalleryStateMapper.qualifiedStatusLabel(phase, pct, item.blockReason)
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
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.weight(1f).padding(end = 8.dp)) {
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

            // Progress bar (qualified upload progress â€” never shown as backed up until receipt arrives)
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
                Row(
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
                                Text("Checking final resultâ€¦")
                            }
                        }
                        else -> Unit
                    }
                }
            } else if (phase == Phase.FAILED) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
private fun HistoryRowCard(h: HistoryEntity) {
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
                contentDescription = "Verified backup",
                tint = semantic.verified,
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
                    text = "Verified on ${h.destinationLabel} • ${GalleryStateMapper.formatFileSize(h.sizeBytes)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = timeLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CloudSettingsScreen(
    settings: BackupSettings,
    onToggleAutoBackup: (Boolean) -> Unit,
    onToggleWifiOnly: (Boolean) -> Unit,
    onToggleChargingOnly: (Boolean) -> Unit,
    onSelectScope: (BackupScope) -> Unit,
    onTogglePcOnline: (Boolean) -> Unit,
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
        TopAppBar(
            title = {
                Text(
                    text = "Backup Settings",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold,
                )
            },
        )
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Card(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        text = "Cloud Sync Behavior",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    SettingsToggleRow(
                        title = "Auto-backup",
                        subtitle = "Automatically queue and upload gallery items in the background",
                        checked = settings.autoBackupEnabled,
                        onCheckedChange = onToggleAutoBackup,
                    )
                    HorizontalDivider()
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Backup scope", style = MaterialTheme.typography.titleSmall)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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

            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "Transfers & testing",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "Transfer limit: 2 concurrent files (fixed)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = "Uploads still use a simulated connector until the real PC transfer is added.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    HorizontalDivider()
                    SettingsToggleRow(
                        title = "Simulate PC reachable",
                        subtitle = "Turn off to test offline \"Waiting for PC\" and automatic resume",
                        checked = settings.pcOnline,
                        onCheckedChange = onTogglePcOnline,
                    )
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
