package com.backup.mobile.ui

import android.app.Application
import androidx.compose.ui.graphics.ImageBitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.backup.mobile.data.AppDatabase
import com.backup.mobile.data.BackupRepository
import com.backup.mobile.data.CancelResult
import com.backup.mobile.data.UploadMode
import com.backup.mobile.data.BackupWork
import com.backup.mobile.data.ConnectorClient
import com.backup.mobile.data.HistoryEntity
import com.backup.mobile.data.TransferSpeedSnapshot
import com.backup.mobile.data.TransferSpeedTracker
import com.backup.mobile.pairing.PcDiscovery
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.backup.mobile.data.GalleryAccessLevel
import com.backup.mobile.data.GalleryItem
import com.backup.mobile.data.MediaStoreGallerySource
import com.backup.mobile.data.QueueItemEntity
import com.backup.mobile.domain.Phase
import com.backup.mobile.pairing.PairingException
import com.backup.mobile.pairing.PairingClient
import com.backup.mobile.pairing.PairingQrParser
import com.backup.mobile.pairing.PairingRepository
import com.backup.mobile.pairing.QrParse
import com.backup.mobile.pairing.Reachability
import com.backup.mobile.pairing.TokenVault
import com.backup.mobile.data.PairedPcEntity
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Persisted cloud backup preferences (survives app restarts). */
data class BackupSettings(
    val autoBackupEnabled: Boolean = false,
    val wifiOnly: Boolean = true,
    val includePhotos: Boolean = true,
    val includeVideos: Boolean = true,
    val chargingOnly: Boolean = false,
    val scope: BackupScope = BackupScope.FULL_GALLERY,
    val destinationLabel: String = "your PC",
    val uploadMode: UploadMode = UploadMode.BALANCED,
    val autoChoices: Map<String, Boolean> = emptyMap(),
)

/** Progress of a pairing attempt, shown in Settings. */
sealed interface PairingUiState {
    data object Idle : PairingUiState
    data object Connecting : PairingUiState
    data class WaitingForApproval(val deviceName: String, val expiresAt: String) : PairingUiState
    data class Failed(val message: String) : PairingUiState
}

/** Last result of a connection check against the paired PC. */
enum class ConnectionStatus { UNKNOWN, CHECKING, REACHABLE, UNREACHABLE, CERT_CHANGED, REVOKED_BY_PC }

/** Full immutable UI snapshot for the gallery + cloud backup screens. */
data class GalleryUiState(
    val pairedPc: PairedPcEntity? = null,
    val pairing: PairingUiState = PairingUiState.Idle,
    val connection: ConnectionStatus = ConnectionStatus.UNKNOWN,
    val accessLevel: GalleryAccessLevel = GalleryAccessLevel.NOT_GRANTED,
    val isLoadingGallery: Boolean = true,
    val usingSampleGallery: Boolean = false,
    val allTiles: List<GalleryTileState> = emptyList(),
    val filteredTiles: List<GalleryTileState> = emptyList(),
    val sections: List<GalleryDateSection> = emptyList(),
    val filters: List<GalleryFilter> = listOf(GalleryFilter.All),
    val selectedFilter: GalleryFilter = GalleryFilter.All,
    val selectedMediaIds: Set<String> = emptySet(),
    val cloudSummary: CloudSummary = GalleryStateMapper.summarizeCloud(
        tiles = emptyList(),
        queue = emptyList(),
        history = emptyList(),
        pcOnline = true,
        autoBackupEnabled = false,
    ),
    val settings: BackupSettings = BackupSettings(),
    val itemSpeeds: Map<Long, Long> = emptyMap(),
    val viewerMediaId: String? = null,
    val snackbarMessage: String? = null,
) {
    val isSelectionMode: Boolean get() = selectedMediaIds.isNotEmpty()
    val viewerTile: GalleryTileState? get() = viewerMediaId?.let { id -> allTiles.firstOrNull { it.item.mediaId == id } }
}

/** UI reads Room-backed Flows and submits intents; it never owns durable backup state. */
class MainViewModel(app: Application) : AndroidViewModel(app) {
    companion object {
        private const val SELECTED_PC = "selected_pc"
        private const val KEY_WIFI_ONLY = "wifi_only"
        private const val KEY_CHARGING_ONLY = "charging_only"
        private const val KEY_SCOPE = "scope"
        private const val KEY_NEW_ONLY_CUTOFF = "new_only_cutoff_ms"
    }

    private val work = BackupWork(app)
    private val prefs = work.prefs
    private val db = AppDatabase.open(app)
    private val repo = BackupRepository(db)
    private val vault = TokenVault(app)
    private val pairingRepo = PairingRepository(db, vault, PairingClient(), PcDiscovery(app))
    private val clientVersion = runCatching {
        app.packageManager.getPackageInfo(app.packageName, 0).versionName
    }.getOrNull() ?: "0.2.0"
    private var pairingJob: Job? = null
    private val _pairingState = MutableStateFlow<PairingUiState>(PairingUiState.Idle)
    private val connections = MutableStateFlow<Map<String, ConnectionStatus>>(emptyMap())
    private val selectedTarget = MutableStateFlow(prefs.getString(SELECTED_PC, null))
    val computers = db.pairedPcDao().observeAll().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val pairedPc = combine(computers, selectedTarget) { pcs, selected ->
        pcs.firstOrNull { it.targetId == selected } ?: pcs.firstOrNull()
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    fun selectPc(target: String) {
        prefs.edit().putString(SELECTED_PC, target).apply()
        selectedTarget.value = target
    }

    data class ManualRequest(val items: List<GalleryItem>, val pcs: List<PairedPcEntity>, val selected: String)
    val manualRequest = MutableStateFlow<ManualRequest?>(null)
    val mediaSource = MediaStoreGallerySource(app)

    val queue = repo.queue.combine(pairedPc) { rows, pc -> rows.filter { it.targetId == pc?.targetId } }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val history = repo.history.combine(pairedPc) { rows, pc -> rows.filter { it.targetId == pc?.targetId } }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _accessLevel = MutableStateFlow(mediaSource.checkAccessLevel())
    private val _isLoadingGallery = MutableStateFlow(true)
    private val _usingSampleGallery = MutableStateFlow(false)
    private val _galleryItems = MutableStateFlow<List<GalleryItem>>(emptyList())
    private val _selectedFilter = MutableStateFlow<GalleryFilter>(GalleryFilter.All)
    private val _selectedMediaIds = MutableStateFlow<Set<String>>(emptySet())
    private val _viewerMediaId = MutableStateFlow<String?>(null)
    private val _snackbarMessage = MutableStateFlow<String?>(null)
    private val _settings = MutableStateFlow(loadSettings())

    private var refreshJob: Job? = null

    private data class GalleryMeta(
        val accessLevel: GalleryAccessLevel,
        val isLoading: Boolean,
        val usingSamples: Boolean,
        val items: List<GalleryItem>,
        val filter: GalleryFilter,
    )

    private data class UiMeta(
        val selectedIds: Set<String>,
        val settings: BackupSettings,
        val viewerMediaId: String?,
        val snackbar: String?,
    )

    private val galleryMetaFlow = combine(
        _accessLevel,
        _isLoadingGallery,
        _usingSampleGallery,
        _galleryItems,
        _selectedFilter,
    ) { access, loading, samples, items, filter ->
        GalleryMeta(access, loading, samples, items, filter)
    }

    private val uiMetaFlow = combine(
        _selectedMediaIds,
        _settings,
        _viewerMediaId,
        _snackbarMessage,
    ) { selected, settings, viewer, snackbar ->
        UiMeta(selected, settings, viewer, snackbar)
    }

    private data class PairingSnapshot(
        val pc: PairedPcEntity?,
        val pairing: PairingUiState,
        val connection: ConnectionStatus,
        val speed: TransferSpeedSnapshot,
    )

    private val pairingMetaFlow = combine(
        pairedPc,
        _pairingState,
        connections,
        TransferSpeedTracker.snapshot,
    ) { pc, pairing, conn, speed ->
        PairingSnapshot(pc, pairing, conn[pc?.targetId] ?: ConnectionStatus.UNKNOWN, speed)
    }

    val uiState: StateFlow<GalleryUiState> = combine(
        galleryMetaFlow,
        uiMetaFlow,
        queue,
        history,
        pairingMetaFlow,
    ) { g, u, queueRows, historyRows, pairingMeta ->
        val (paired, pairing, connection, speed) = pairingMeta
        val settings = u.settings.copy(
            destinationLabel = paired?.pcName ?: u.settings.destinationLabel,
            autoBackupEnabled = paired != null && (u.settings.autoChoices[paired.targetId] ?: work.autoEnabled(paired.targetId)),
        )
        val target = paired?.targetId
        val scopedQueue = queueRows.filter { it.targetId == target }
        val allTiles = GalleryStateMapper.mapTiles(g.items, scopedQueue, speed.byItemBytesPerSec)
        val filters = GalleryStateMapper.buildFilters(allTiles)
        val effectiveFilter = if (g.filter in filters) g.filter else GalleryFilter.All
        val filtered = GalleryStateMapper.applyFilter(allTiles, effectiveFilter)
        val sections = GalleryStateMapper.groupByDate(filtered)
        val summary = GalleryStateMapper.summarizeCloud(
            tiles = allTiles,
            queue = scopedQueue,
            history = historyRows.filter { target != null && it.targetId == target },
            pcOnline = connection != ConnectionStatus.UNREACHABLE,
            autoBackupEnabled = settings.autoBackupEnabled,
            destinationLabel = settings.destinationLabel,
            speedBytesPerSec = scopedQueue.sumOf { speed.byItemBytesPerSec[it.id] ?: 0L },
        )
        GalleryUiState(
            pairedPc = paired,
            pairing = pairing,
            connection = connection,
            accessLevel = g.accessLevel,
            isLoadingGallery = g.isLoading,
            usingSampleGallery = g.usingSamples,
            allTiles = allTiles,
            filteredTiles = filtered,
            sections = sections,
            filters = filters,
            selectedFilter = effectiveFilter,
            selectedMediaIds = u.selectedIds,
            cloudSummary = when {
                g.usingSamples -> summary.copy(
                    state = CloudBannerState.EMPTY,
                    title = "Sample gallery",
                    subtitle = "Allow media access to back up your own files.",
                )
                paired == null -> summary.copy(
                    state = CloudBannerState.EMPTY,
                    title = "Pair your PC",
                    subtitle = "Open Settings and scan the code on your PC to start backing up.",
                )
                else -> summary
            },
            settings = settings,
            itemSpeeds = speed.byItemBytesPerSec,
            viewerMediaId = u.viewerMediaId,
            snackbarMessage = u.snackbar,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), GalleryUiState())

    val activeQueueBadgeCount: StateFlow<Int> = queue.combine(_settings) { rows, _ ->
        rows.count { row ->
            val phase = runCatching { Phase.valueOf(row.phase) }.getOrNull()
            phase != null && !phase.isBackedUp && phase != Phase.CANCELLED
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    init {
        refreshGallery()
        viewModelScope.launch {
            db.pairedPcDao().current()?.let { pc ->
                work.scheduleAuto(work.anyAuto())
                work.request()
            }
        }
        observeMediaChanges()
    }

    @OptIn(kotlinx.coroutines.FlowPreview::class)
    private fun observeMediaChanges() {
        viewModelScope.launch {
            mediaSource.observeChanges()
                .debounce(600L)
                .collect {
                    if (_accessLevel.value != GalleryAccessLevel.NOT_GRANTED) {
                        refreshGallery()
                    }
                }
        }
    }

    fun onPermissionsResult() {
        _accessLevel.value = mediaSource.checkAccessLevel()
        if (_accessLevel.value != GalleryAccessLevel.NOT_GRANTED) {
            _usingSampleGallery.value = false
        }
        refreshGallery()
    }

    fun refreshGallery() {
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            val access = mediaSource.checkAccessLevel()
            _accessLevel.value = access
            if (access == GalleryAccessLevel.NOT_GRANTED) {
                if (!_usingSampleGallery.value) {
                    _galleryItems.value = emptyList()
                }
                _isLoadingGallery.value = false
                return@launch
            }
            _isLoadingGallery.value = true
            val items = mediaSource.loadGalleryItems()
            _usingSampleGallery.value = false
            _galleryItems.value = items
            _isLoadingGallery.value = false
            if (work.anyAuto()) work.request(scan = true)
        }
    }

    /** Loads deterministic sample gallery photos/videos so the gallery + cloud flow can be tried on empty emulators. */
    fun loadSampleGallery() {
        val now = System.currentTimeMillis()
        val hour = 3_600_000L
        val day = 24 * hour
        val samples = listOf(
            sampleItem("sample-1", "IMG_20261212_1405.jpg", false, 4_250_000L, now - 1 * hour, 0L, "Camera"),
            sampleItem("sample-2", "IMG_20261212_1210.jpg", false, 3_680_000L, now - 3 * hour, 0L, "Camera"),
            sampleItem("sample-3", "VID_20261212_1045.mp4", true, 48_900_000L, now - 4 * hour, 28_000L, "Camera"),
            sampleItem("sample-4", "Screenshot_20261212.png", false, 1_120_000L, now - 5 * hour, 0L, "Screenshots"),
            sampleItem("sample-5", "IMG_20261211_1840.jpg", false, 5_100_000L, now - day - 2 * hour, 0L, "Camera"),
            sampleItem("sample-6", "IMG_20261211_1622.jpg", false, 3_910_000L, now - day - 4 * hour, 0L, "Camera"),
            sampleItem("sample-7", "VID_20261211_1100.mp4", true, 84_200_000L, now - day - 6 * hour, 74_000L, "Camera"),
            sampleItem("sample-8", "Receipt_Scan.jpg", false, 2_040_000L, now - 3 * day, 0L, "Downloads"),
            sampleItem("sample-9", "IMG_20261209_0915.jpg", false, 4_720_000L, now - 3 * day - 2 * hour, 0L, "Camera"),
        )
        _usingSampleGallery.value = true
        _galleryItems.value = samples
        _isLoadingGallery.value = false
    }

    private fun sampleItem(
        id: String,
        name: String,
        isVideo: Boolean,
        sizeBytes: Long,
        dateTakenMillis: Long,
        durationMillis: Long,
        bucket: String,
    ) = GalleryItem(
        mediaId = id,
        contentUri = "sample://gallery/$id",
        displayName = name,
        mimeType = if (isVideo) "video/mp4" else "image/jpeg",
        isVideo = isVideo,
        sizeBytes = sizeBytes,
        dateTakenMillis = dateTakenMillis,
        dateModifiedSeconds = dateTakenMillis / 1000L,
        durationMillis = durationMillis,
        bucketName = bucket,
    )

    // ---- Pairing (Step 4) ----

    /** [raw] is the text of a scanned QR code or a pasted pairing link. */
    fun startPairing(raw: String?) {
        if (pairingJob?.isActive == true) return
        val qr = when (val parsed = PairingQrParser.parse(raw)) {
            is QrParse.Ok -> parsed.qr
            is QrParse.Bad -> {
                _pairingState.value = PairingUiState.Failed(parsed.reason)
                return
            }
        }
        val deviceName = (android.os.Build.MODEL ?: "Android phone").take(64)
        _pairingState.value = PairingUiState.Connecting
        pairingJob = viewModelScope.launch {
            try {
                val pc = pairingRepo.pair(qr, deviceName, clientVersion) { pending ->
                    _pairingState.value = PairingUiState.WaitingForApproval(deviceName, pending.expiresAt)
                }
                _pairingState.value = PairingUiState.Idle
                selectPc(pc.targetId)
                connections.value += pc.targetId to ConnectionStatus.REACHABLE
                _snackbarMessage.value = "Paired with ${pc.pcName}."
                work.scheduleAuto(work.anyAuto())
                work.request(scan = true, replace = db.pairedPcDao().all().size == 1)
            } catch (e: PairingException) {
                _pairingState.value = PairingUiState.Failed(e.message ?: "Pairing failed.")
            } catch (e: kotlinx.coroutines.CancellationException) {
                _pairingState.value = PairingUiState.Idle
                throw e
            } catch (e: Exception) {
                _pairingState.value = PairingUiState.Failed("Pairing failed. Please try again.")
            }
        }
    }

    fun reportPairingError(message: String) {
        _pairingState.value = PairingUiState.Failed(message)
    }

    fun cancelPairing() {
        pairingJob?.cancel()
        _pairingState.value = PairingUiState.Idle
    }

    fun dismissPairingError() {
        if (_pairingState.value is PairingUiState.Failed) _pairingState.value = PairingUiState.Idle
    }

    fun unpair() {
        val pc = pairedPc.value ?: return
        viewModelScope.launch {
            db.queueDao().pauseAutomatic(pc.targetId)
            pairingRepo.unpair(pc)
            work.setAuto(pc.targetId, false)
            _settings.value = _settings.value.copy(autoChoices = _settings.value.autoChoices - pc.targetId)
            work.scheduleAuto(work.anyAuto())
            connections.value -= pc.targetId
            _snackbarMessage.value = "Forgot ${pc.pcName}. Other PCs are unchanged."
        }
    }

    fun checkConnection() {
        val pc = pairedPc.value ?: return
        if (connections.value[pc.targetId] == ConnectionStatus.CHECKING) return
        connections.value += pc.targetId to ConnectionStatus.CHECKING
        viewModelScope.launch {
            val status = when (pairingRepo.checkConnection(pc)) {
                Reachability.REACHABLE -> {
                    work.request()
                    ConnectionStatus.REACHABLE
                }
                Reachability.UNREACHABLE -> ConnectionStatus.UNREACHABLE
                Reachability.CERT_CHANGED -> ConnectionStatus.CERT_CHANGED
                Reachability.REVOKED_BY_PC -> ConnectionStatus.REVOKED_BY_PC
            }
            connections.value += pc.targetId to status
        }
    }

    fun selectFilter(filter: GalleryFilter) {
        _selectedFilter.value = filter
    }

    fun toggleSelection(mediaId: String) {
        val current = _selectedMediaIds.value
        _selectedMediaIds.value = if (mediaId in current) current - mediaId else current + mediaId
    }

    fun selectAllVisible() {
        val visibleIds = uiState.value.filteredTiles.map { it.item.mediaId }.toSet()
        _selectedMediaIds.value = visibleIds
    }

    fun clearSelection() {
        _selectedMediaIds.value = emptySet()
    }

    fun openViewer(mediaId: String) {
        _viewerMediaId.value = mediaId
    }

    fun closeViewer() {
        _viewerMediaId.value = null
    }

    fun dismissSnackbar() {
        _snackbarMessage.value = null
    }

    suspend fun loadThumbnail(item: GalleryItem): ImageBitmap? {
        if (item.isSample) return null
        return mediaSource.loadThumbnail(item)
    }

    suspend fun loadPreview(item: GalleryItem): ImageBitmap? {
        if (item.isSample) return null
        return mediaSource.loadPreviewBitmap(item)
    }

    fun backUpAllPending() {
        viewModelScope.launch {
            val candidates = uiState.value.allTiles.filter { it.canBackUp }.map { it.item }
            if (candidates.isEmpty()) {
                _snackbarMessage.value = "No new files to queue."
                return@launch
            }
            enqueueItems(candidates)
        }
    }

    fun backUpSelected() {
        val ids = _selectedMediaIds.value
        if (ids.isEmpty()) return
        val items = uiState.value.allTiles.filter { it.item.mediaId in ids }.map { it.item }
        _selectedMediaIds.value = emptySet()
        viewModelScope.launch { enqueueItems(items) }
    }

    fun backUpSection(section: GalleryDateSection) {
        val items = section.items.filter { it.canBackUp }.map { it.item }
        if (items.isEmpty()) return
        viewModelScope.launch { enqueueItems(items) }
    }

    fun backUpSingle(item: GalleryItem) {
        viewModelScope.launch { enqueueItems(listOf(item)) }
    }

    private suspend fun enqueueItems(items: List<GalleryItem>) {
        val pc = pairedPc.value
        if (pc == null) {
            _snackbarMessage.value = "Pair a PC in Settings to start backing up."
            return
        }
        if (items.any { it.isSample }) {
            _snackbarMessage.value = "These are preview items. Select files from your phone."
            return
        }
        val request = ManualRequest(items, computers.value, pc.targetId)
        if (request.pcs.size > 1) manualRequest.value = request
        else submitManual(request, setOf(pc.targetId))
    }

    fun submitManual(request: ManualRequest, targets: Set<String>) {
        manualRequest.value = null
        val chosen = request.pcs.filter { it.targetId in targets }
        if (chosen.isEmpty()) return
        viewModelScope.launch {
            for (pc in chosen) repo.enqueue(pc.targetId, request.items, automatic = false)
            work.request(userInitiated = true)
        }
    }

    fun verifyHistory(entry: HistoryEntity) {
        val pc = pairedPc.value ?: return
        viewModelScope.launch {
            _snackbarMessage.value = "Checking the PC copy…"
            try {
                val verified = withContext(Dispatchers.IO) {
                    val token = vault.load(pc.deviceId) ?: error("Missing token")
                    val client = ConnectorClient(pc, token) {
                        work.checkPolicy()
                        check(db.pairedPcDao().find(pc.deviceId)?.targetId == pc.targetId)
                    }
                    repo.verifyHistory(client, entry)
                }
                _snackbarMessage.value = if (verified) "PC copy verified." else "PC copy changed or missing. Back it up again."
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _snackbarMessage.value = "Could not verify the copy. Check the PC connection."
            }
        }
    }

    fun pauseAll() {
        val target = pairedPc.value?.targetId ?: return
        viewModelScope.launch { repo.pauseAll(target) }
    }

    fun resumeAll() {
        val target = pairedPc.value?.targetId ?: return
        viewModelScope.launch {
            repo.resumeAll(target)
            work.request(userInitiated = true, replace = true)
        }
    }

    fun retryAllFailed() {
        val target = pairedPc.value?.targetId ?: return
        viewModelScope.launch {
            repo.retryAllFailed(target)
            work.request(userInitiated = true, replace = true)
        }
    }

    fun pauseItem(id: Long) {
        viewModelScope.launch {
            if (!repo.pause(id)) _snackbarMessage.value = "Checking final result. Saving is already in progress."
        }
    }

    fun resumeItem(id: Long) {
        viewModelScope.launch {
            if (repo.resume(id)) work.request(userInitiated = true, replace = true)
        }
    }

    fun cancelItem(id: Long) {
        viewModelScope.launch {
            when (repo.cancel(id)) {
                CancelResult.CANCELLED -> work.request()
                CancelResult.CHECKING_FINAL_RESULT -> {
                    _snackbarMessage.value = "Checking final result — file already sent to PC and will not be deleted."
                }
                CancelResult.NOT_FOUND_OR_TERMINAL -> Unit
            }
        }
    }

    fun setAutoBackup(enabled: Boolean) {
        val target = pairedPc.value?.targetId
        if (target == null) {
            _snackbarMessage.value = "Pair a PC first."
            return
        }
        work.setAuto(target, enabled)
        _settings.value = _settings.value.copy(autoChoices = _settings.value.autoChoices + (target to enabled))
        viewModelScope.launch {
            work.scheduleAuto(work.anyAuto())
            if (enabled) work.request(scan = true, replace = computers.value.size == 1)
            else db.queueDao().pauseAutomatic(target)
        }
    }

    fun setMediaTypes(photos: Boolean, videos: Boolean) {
        if (!photos && !videos) {
            _snackbarMessage.value = "Keep one media type selected or turn off automatic backup."
            return
        }
        prefs.edit().putBoolean("auto_photos", photos).putBoolean("auto_videos", videos).apply()
        _settings.value = _settings.value.copy(includePhotos = photos, includeVideos = videos)
        viewModelScope.launch {
            db.pairedPcDao().all().forEach { db.queueDao().pauseAutomatic(it.targetId) }
            work.request(scan = true, replace = true)
        }
    }

    fun setUploadMode(mode: UploadMode) {
        work.uploadMode = mode
        _settings.value = _settings.value.copy(uploadMode = mode)
    }

    fun setWifiOnly(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_WIFI_ONLY, enabled).apply()
        _settings.value = _settings.value.copy(wifiOnly = enabled)
        work.request(replace = true)
    }

    fun setChargingOnly(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_CHARGING_ONLY, enabled).apply()
        _settings.value = _settings.value.copy(chargingOnly = enabled)
        viewModelScope.launch { work.scheduleAuto(work.anyAuto()) }
        work.request(replace = true)
    }

    fun setBackupScope(scope: BackupScope) {
        if (_settings.value.scope == scope) return
        if (scope == BackupScope.NEW_ONLY) work.snapshotGenerations()
        prefs.edit().putString(KEY_SCOPE, scope.name)
            .putLong(KEY_NEW_ONLY_CUTOFF, System.currentTimeMillis()).apply()
        _settings.value = _settings.value.copy(scope = scope)
        viewModelScope.launch {
            if (scope == BackupScope.NEW_ONLY) db.pairedPcDao().all().forEach {
                if (work.autoEnabled(it.targetId)) work.setAuto(it.targetId, true)
                db.queueDao().pauseAutomatic(it.targetId)
            }
            work.request(scan = true, replace = true)
        }
    }

    private fun loadSettings(): BackupSettings {
        val scopeName = prefs.getString(KEY_SCOPE, BackupScope.FULL_GALLERY.name)
        val scope = runCatching { BackupScope.valueOf(scopeName ?: "") }.getOrDefault(BackupScope.FULL_GALLERY)
        return BackupSettings(
            wifiOnly = prefs.getBoolean(KEY_WIFI_ONLY, true),
            includePhotos = prefs.getBoolean("auto_photos", true),
            includeVideos = prefs.getBoolean("auto_videos", true),
            uploadMode = work.uploadMode,
            chargingOnly = prefs.getBoolean(KEY_CHARGING_ONLY, false),
            scope = scope,
        )
    }
}
