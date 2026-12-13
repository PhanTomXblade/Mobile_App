package com.backup.mobile.ui

import android.app.Application
import android.content.Context
import androidx.compose.ui.graphics.ImageBitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import com.backup.mobile.data.AppDatabase
import com.backup.mobile.data.BackupRepository
import com.backup.mobile.data.CancelResult
import com.backup.mobile.data.FakeReceiverAdapter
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
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** Persisted cloud backup preferences (survives app restarts). */
data class BackupSettings(
    val autoBackupEnabled: Boolean = false,
    val wifiOnly: Boolean = true,
    val chargingOnly: Boolean = false,
    val scope: BackupScope = BackupScope.FULL_GALLERY,
    val pcOnline: Boolean = true,
    val destinationLabel: String = "Home PC",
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
    val viewerMediaId: String? = null,
    val snackbarMessage: String? = null,
) {
    val isSelectionMode: Boolean get() = selectedMediaIds.isNotEmpty()
    val viewerTile: GalleryTileState? get() = viewerMediaId?.let { id -> allTiles.firstOrNull { it.item.mediaId == id } }
}

/** UI reads Room-backed Flows and submits intents; it never owns durable backup state. */
class MainViewModel(app: Application) : AndroidViewModel(app) {
    companion object {
        private const val PREFS_NAME = "backup_cloud_prefs"
        private const val KEY_AUTO_BACKUP = "auto_backup"
        private const val KEY_WIFI_ONLY = "wifi_only"
        private const val KEY_CHARGING_ONLY = "charging_only"
        private const val KEY_SCOPE = "scope"
        private const val KEY_NEW_ONLY_CUTOFF = "new_only_cutoff_ms"
        private const val KEY_PC_ONLINE = "pc_online"
        private const val TARGET_ID = "pc-1"
        private const val MAX_CONCURRENT_TRANSFERS = 2
    }

    private val prefs = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val db = Room.databaseBuilder(app, AppDatabase::class.java, "backup.db")
        .addMigrations(AppDatabase.MIGRATION_1_2)
        .build()
    private val receiver = FakeReceiverAdapter(stepDelayMs = 260L)
    private val repo = BackupRepository(db, receiver)
    private val pairingRepo = PairingRepository(db, TokenVault(app), PairingClient())
    private val clientVersion = runCatching {
        app.packageManager.getPackageInfo(app.packageName, 0).versionName
    }.getOrNull() ?: "0.1.0"
    private var pairingJob: Job? = null
    private val _pairingState = MutableStateFlow<PairingUiState>(PairingUiState.Idle)
    private val _connection = MutableStateFlow(ConnectionStatus.UNKNOWN)
    val pairedPc: StateFlow<PairedPcEntity?> =
        pairingRepo.pairedPc.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val mediaSource = MediaStoreGallerySource(app)

    val queue = repo.queue.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val history = repo.history.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _accessLevel = MutableStateFlow(mediaSource.checkAccessLevel())
    private val _isLoadingGallery = MutableStateFlow(true)
    private val _usingSampleGallery = MutableStateFlow(false)
    private val _galleryItems = MutableStateFlow<List<GalleryItem>>(emptyList())
    private val _selectedFilter = MutableStateFlow<GalleryFilter>(GalleryFilter.All)
    private val _selectedMediaIds = MutableStateFlow<Set<String>>(emptySet())
    private val _viewerMediaId = MutableStateFlow<String?>(null)
    private val _snackbarMessage = MutableStateFlow<String?>(null)
    private val _settings = MutableStateFlow(loadSettings())

    private val transferSemaphore = Semaphore(MAX_CONCURRENT_TRANSFERS)
    private val activeJobs = ConcurrentHashMap<Long, Job>()
    private var pumpJob: Job? = null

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

    private val pairingMetaFlow = combine(pairedPc, _pairingState, _connection) { pc, pairing, conn ->
        Triple(pc, pairing, conn)
    }

    val uiState: StateFlow<GalleryUiState> = combine(
        galleryMetaFlow,
        uiMetaFlow,
        queue,
        history,
        pairingMetaFlow,
    ) { g, u, queueRows, historyRows, pairingMeta ->
        val (paired, pairing, connection) = pairingMeta
        val settings = u.settings.copy(destinationLabel = paired?.pcName ?: u.settings.destinationLabel)
        val allTiles = GalleryStateMapper.mapTiles(g.items, queueRows)
        val filters = GalleryStateMapper.buildFilters(allTiles)
        val effectiveFilter = if (g.filter in filters) g.filter else GalleryFilter.All
        val filtered = GalleryStateMapper.applyFilter(allTiles, effectiveFilter)
        val sections = GalleryStateMapper.groupByDate(filtered)
        val summary = GalleryStateMapper.summarizeCloud(
            tiles = allTiles,
            queue = queueRows,
            history = historyRows,
            pcOnline = settings.pcOnline,
            autoBackupEnabled = settings.autoBackupEnabled,
            destinationLabel = settings.destinationLabel,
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
            cloudSummary = summary,
            settings = settings,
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
        receiver.offline = !_settings.value.pcOnline
        viewModelScope.launch {
            repo.recoverAfterRestart()
            refreshGallery()
            pumpQueue()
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
        viewModelScope.launch {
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
            if (_settings.value.autoBackupEnabled && _settings.value.pcOnline) {
                enqueueAutoBackupCandidates(items)
            }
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
        if (_settings.value.autoBackupEnabled && _settings.value.pcOnline) {
            viewModelScope.launch { enqueueAutoBackupCandidates(samples) }
        }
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
                pairingRepo.pair(qr, deviceName, clientVersion) { pending ->
                    _pairingState.value = PairingUiState.WaitingForApproval(deviceName, pending.expiresAt)
                }
                _pairingState.value = PairingUiState.Idle
                _connection.value = ConnectionStatus.REACHABLE
                _snackbarMessage.value = "Paired with your PC."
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
        viewModelScope.launch {
            pairingRepo.unpair()
            _connection.value = ConnectionStatus.UNKNOWN
            _snackbarMessage.value = "This phone no longer trusts that PC."
        }
    }

    fun checkConnection() {
        if (pairedPc.value == null || _connection.value == ConnectionStatus.CHECKING) return
        _connection.value = ConnectionStatus.CHECKING
        viewModelScope.launch {
            _connection.value = when (pairingRepo.checkConnection()) {
                Reachability.REACHABLE -> ConnectionStatus.REACHABLE
                Reachability.UNREACHABLE -> ConnectionStatus.UNREACHABLE
                Reachability.CERT_CHANGED -> ConnectionStatus.CERT_CHANGED
                Reachability.REVOKED_BY_PC -> ConnectionStatus.REVOKED_BY_PC
            }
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
                val resumed = repo.resumeAll() + repo.retryAllFailed()
                if (resumed > 0) {
                    pumpQueue()
                } else {
                    _snackbarMessage.value = "All gallery items are already backed up."
                }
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

    private suspend fun enqueueAutoBackupCandidates(items: List<GalleryItem>) {
        val scope = _settings.value.scope
        val cutoff = prefs.getLong(KEY_NEW_ONLY_CUTOFF, 0L)
        val filtered = if (scope == BackupScope.NEW_ONLY && cutoff > 0L) {
            items.filter { it.dateTakenMillis >= cutoff }
        } else {
            items
        }
        val existingByKey = queue.value.associateBy { "${it.mediaId}|${it.sourceVersion}" }
        val toEnqueue = filtered.filter { item ->
            val row = existingByKey["${item.mediaId}|${item.sourceVersion}"]
            row == null
        }
        if (toEnqueue.isNotEmpty()) {
            enqueueItems(toEnqueue)
        }
    }

    private suspend fun enqueueItems(items: List<GalleryItem>) {
        var added = 0
        for (item in items) {
            val existing = queue.value.firstOrNull {
                it.mediaId == item.mediaId && it.sourceVersion == item.sourceVersion
            }
            if (existing != null) {
                val phase = runCatching { Phase.valueOf(existing.phase) }.getOrNull()
                if (phase == Phase.FAILED || phase == Phase.PAUSED || phase == Phase.WAITING_FOR_PC) {
                    repo.resume(existing.id)
                    added++
                }
                continue
            }

            val sha = if (item.isSample) {
                deterministicSampleSha(item.mediaId, item.sourceVersion)
            } else {
                mediaSource.computeSha256(item.contentUri)
                    ?: deterministicSampleSha(item.mediaId, item.sourceVersion)
            }
            val keyUuid = UUID.randomUUID().toString()
            val rowId = repo.enqueue(
                QueueItemEntity(
                    targetId = TARGET_ID,
                    mediaId = item.mediaId,
                    sourceVersion = item.sourceVersion,
                    displayName = item.displayName,
                    sizeBytes = item.sizeBytes,
                    phase = Phase.QUEUED.name,
                    sourceSha256 = sha,
                    createKey = "create-$keyUuid",
                    commitKey = "commit-$keyUuid",
                    updatedAt = System.currentTimeMillis(),
                ),
            )
            if (rowId != -1L) added++
        }
        if (added > 0) {
            pumpQueue()
        }
    }

    private fun deterministicSampleSha(mediaId: String, version: String): String {
        val hex = (mediaId + version).toByteArray().joinToString("") { "%02x".format(it) }
        return (hex + "a1b2c3d4".repeat(16)).take(64)
    }

    /** Pumps the Room queue while respecting the fixed 2-concurrent-files transfer cap. */
    private fun pumpQueue() {
        if (pumpJob?.isActive == true) return
        pumpJob = viewModelScope.launch {
            while (true) {
                val queued = repo.nextQueued(limit = 8)
                val ready = queued.filter { !activeJobs.containsKey(it.id) }
                if (ready.isEmpty()) break
                for (row in ready) {
                    val job = viewModelScope.launch {
                        try {
                            transferSemaphore.withPermit {
                                repo.process(row.id)
                            }
                        } finally {
                            activeJobs.remove(row.id)
                            pumpQueue()
                        }
                    }
                    activeJobs[row.id] = job
                }
                break
            }
        }
    }

    fun pauseAll() {
        viewModelScope.launch {
            repo.pauseAll()
            // Cancel in-flight upload coroutines cleanly (verifying/committing rows are untouched in DB).
            val currentRows = queue.value.associateBy { it.id }
            activeJobs.forEach { (id, job) ->
                val phase = currentRows[id]?.let { runCatching { Phase.valueOf(it.phase) }.getOrNull() }
                if (phase == null || phase == Phase.UPLOADING || phase == Phase.QUEUED || phase == Phase.PAUSED) {
                    job.cancel()
                }
            }
        }
    }

    fun resumeAll() {
        viewModelScope.launch {
            val count = repo.resumeAll()
            if (count > 0) pumpQueue()
        }
    }

    fun retryAllFailed() {
        viewModelScope.launch {
            val count = repo.retryAllFailed()
            if (count > 0) pumpQueue()
        }
    }

    fun pauseItem(id: Long) {
        viewModelScope.launch {
            val paused = repo.pause(id)
            if (paused) {
                activeJobs[id]?.cancel()
            } else {
                _snackbarMessage.value = "Checking final result — cannot pause while saving."
            }
        }
    }

    fun resumeItem(id: Long) {
        viewModelScope.launch {
            if (repo.resume(id)) pumpQueue()
        }
    }

    fun cancelItem(id: Long) {
        viewModelScope.launch {
            when (repo.cancel(id)) {
                CancelResult.CANCELLED -> {
                    activeJobs[id]?.cancel()
                }
                CancelResult.CHECKING_FINAL_RESULT -> {
                    _snackbarMessage.value = "Checking final result — file already sent to PC and will not be deleted."
                }
                CancelResult.NOT_FOUND_OR_TERMINAL -> Unit
            }
        }
    }

    fun setAutoBackup(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_BACKUP, enabled).apply()
        if (enabled && prefs.getLong(KEY_NEW_ONLY_CUTOFF, 0L) == 0L) {
            prefs.edit().putLong(KEY_NEW_ONLY_CUTOFF, System.currentTimeMillis()).apply()
        }
        _settings.value = _settings.value.copy(autoBackupEnabled = enabled)
        if (enabled && _settings.value.pcOnline) {
            viewModelScope.launch {
                enqueueAutoBackupCandidates(_galleryItems.value)
                repo.resumeAll()
                pumpQueue()
            }
        }
    }

    fun setWifiOnly(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_WIFI_ONLY, enabled).apply()
        _settings.value = _settings.value.copy(wifiOnly = enabled)
    }

    fun setChargingOnly(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_CHARGING_ONLY, enabled).apply()
        _settings.value = _settings.value.copy(chargingOnly = enabled)
    }

    fun setBackupScope(scope: BackupScope) {
        prefs.edit().putString(KEY_SCOPE, scope.name).apply()
        if (scope == BackupScope.NEW_ONLY) {
            prefs.edit().putLong(KEY_NEW_ONLY_CUTOFF, System.currentTimeMillis()).apply()
        }
        _settings.value = _settings.value.copy(scope = scope)
    }

    fun setPcOnline(online: Boolean) {
        prefs.edit().putBoolean(KEY_PC_ONLINE, online).apply()
        receiver.offline = !online
        _settings.value = _settings.value.copy(pcOnline = online)
        if (online) {
            viewModelScope.launch {
                val resumed = repo.resumeAll()
                if (resumed > 0) pumpQueue()
                else if (_settings.value.autoBackupEnabled) enqueueAutoBackupCandidates(_galleryItems.value)
            }
        }
    }

    private fun loadSettings(): BackupSettings {
        val scopeName = prefs.getString(KEY_SCOPE, BackupScope.FULL_GALLERY.name)
        val scope = runCatching { BackupScope.valueOf(scopeName ?: "") }.getOrDefault(BackupScope.FULL_GALLERY)
        return BackupSettings(
            autoBackupEnabled = prefs.getBoolean(KEY_AUTO_BACKUP, false),
            wifiOnly = prefs.getBoolean(KEY_WIFI_ONLY, true),
            chargingOnly = prefs.getBoolean(KEY_CHARGING_ONLY, false),
            scope = scope,
            pcOnline = prefs.getBoolean(KEY_PC_ONLINE, true),
        )
    }
}
