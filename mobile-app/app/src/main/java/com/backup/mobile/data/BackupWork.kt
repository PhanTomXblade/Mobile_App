package com.backup.mobile.data

import android.app.Notification
import android.os.PowerManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.provider.MediaStore
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.backup.mobile.pairing.PairingClient
import com.backup.mobile.pairing.PairingRepository
import com.backup.mobile.pairing.PcDiscovery
import com.backup.mobile.pairing.TokenVault
import com.backup.mobile.ui.BackupScope
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Preferences used by both the UI and work resumed after process death. */
class BackupWork(private val context: Context) {
    val prefs = context.getSharedPreferences("backup_cloud_prefs", Context.MODE_PRIVATE)
    private val manager = WorkManager.getInstance(context)
    private val constraints get() = Constraints.Builder()
        .setRequiredNetworkType(
            if (prefs.getBoolean("wifi_only", true)) NetworkType.UNMETERED else NetworkType.CONNECTED,
        )
        .setRequiresCharging(prefs.getBoolean("charging_only", false))
        .build()

    var uploadMode: UploadMode
        get() = UploadMode.stored(prefs.getString("upload_mode", null))
        set(value) { prefs.edit().putString("upload_mode", value.name).apply() }

    fun uploadLimit(): Int {
        uploadMode.slots?.let { return it }
        val power = context.getSystemService(PowerManager::class.java)
        val battery = context.getSystemService(BatteryManager::class.java)
        val network = context.getSystemService(ConnectivityManager::class.java)
        val caps = network.getNetworkCapabilities(network.activeNetwork)
        val low = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) in 0..20
        val hot = Build.VERSION.SDK_INT >= 29 && power.currentThermalStatus >= PowerManager.THERMAL_STATUS_MODERATE
        return adaptiveSlots(
            constrained = power.isPowerSaveMode || low || hot,
            charging = battery.isCharging,
            unmeteredWifi = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED),
        )
    }

    fun snapshotGenerations(target: String? = null) {
        val prefix = if (target == null) "generation:" else "baseline:$target:"
        val editor = prefs.edit()
        prefs.all.keys.filter { it.startsWith(prefix) }.forEach { editor.remove(it) }
        if (Build.VERSION.SDK_INT >= 30) {
            for (volume in MediaStore.getExternalVolumeNames(context)) {
                runCatching {
                    val epoch = MediaStore.getVersion(context, volume)
                    editor.putLong("${prefix}$volume:$epoch", MediaStore.getGeneration(context, volume))
                }
            }
        }
        editor.apply()
    }

    fun autoEnabled(target: String) =
        prefs.getBoolean("auto:$target", prefs.getString("auto_target", null) == target)

    fun setAuto(target: String, enabled: Boolean) {
        if (enabled) snapshotGenerations(target)
        prefs.edit().putBoolean("auto:$target", enabled)
            .putLong("cutoff:$target", System.currentTimeMillis()).apply()
    }

    suspend fun anyAuto() = AppDatabase.open(context).pairedPcDao().all().any { autoEnabled(it.targetId) }

    fun request(userInitiated: Boolean = false, scan: Boolean = false, replace: Boolean = false) {
        val work = OneTimeWorkRequestBuilder<BackupWorker>()
            .setConstraints(constraints)
            .setInputData(workDataOf("scan" to scan, "manual" to userInitiated))
        if (userInitiated && Build.VERSION.SDK_INT >= 31 && !prefs.getBoolean("charging_only", false)) {
            work.setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
        }
        // Preserve a wakeup enqueued between the last Room query and worker completion.
        val policy = if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.APPEND_OR_REPLACE
        manager.enqueueUniqueWork("backup-queue", policy, work.build())
    }

    // Retry on a separate WorkManager chain. An unavailable PC must not keep
    // newly requested work behind exponential backoff for another destination.
    fun scheduleRetry(scan: Boolean) {
        val retry = OneTimeWorkRequestBuilder<BackupWorker>()
            .setConstraints(constraints)
            .setInitialDelay(30, TimeUnit.SECONDS)
            .setInputData(workDataOf("scan" to scan, "retry" to true))
            .build()
        manager.enqueueUniqueWork(if (scan) "backup-retry-scan" else "backup-retry", ExistingWorkPolicy.KEEP, retry)
    }

    fun scheduleAuto(enabled: Boolean) {
        if (!enabled) {
            manager.cancelUniqueWork("backup-scan")
            return
        }
        val periodic = PeriodicWorkRequestBuilder<BackupWorker>(15L, TimeUnit.MINUTES)
            .setConstraints(constraints)
            .setInputData(workDataOf("scan" to true))
            .build()
        manager.enqueueUniquePeriodicWork("backup-scan", ExistingPeriodicWorkPolicy.UPDATE, periodic)
    }

    fun checkPolicy() {
        if (prefs.getBoolean("wifi_only", true)) {
            val manager = context.getSystemService(ConnectivityManager::class.java)
            val network = manager.getNetworkCapabilities(manager.activeNetwork)
            if (network?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) != true) {
                throw PcOfflineException("Waiting for Wi-Fi")
            }
        }
        if (prefs.getBoolean("charging_only", false) && !context.getSystemService(BatteryManager::class.java).isCharging) {
            throw PcOfflineException("Waiting for power")
        }
    }

    suspend fun scan(source: MediaStoreGallerySource, repo: BackupRepository, target: String) {
        val cutoff = if (prefs.getString("scope", null) == BackupScope.NEW_ONLY.name) {
            prefs.getLong("cutoff:$target", prefs.getLong("new_only_cutoff_ms", Long.MAX_VALUE)) / 1000
        } else 0
        val baselines = mutableMapOf<String, Long>()
        if (cutoff > 0 && Build.VERSION.SDK_INT >= 30) {
            for (volume in MediaStore.getExternalVolumeNames(context)) {
                val epoch = runCatching { MediaStore.getVersion(context, volume) }.getOrNull() ?: continue
                val prefix = if (prefs.contains("cutoff:$target")) "baseline:$target:" else "generation:"
                val baseline = prefs.getLong("${prefix}$volume:$epoch", -1L)
                if (baseline >= 0) baselines[volume] = baseline
            }
        }
        source.forEachPage { page ->
            if (!autoEnabled(target)) return@forEachPage
            val selected = page.filter { item ->
                val setting = if (item.isVideo) "auto_videos" else "auto_photos"
                if (!prefs.getBoolean(setting, true)) return@filter false
                val generation = item.generationAdded
                val baseline = baselines[item.volume]
                if (generation != null && baseline != null) generation > baseline
                else cutoff == 0L || item.addedSeconds > cutoff
            }
            repo.enqueue(target, selected, automatic = true)
        }
    }
}

class BackupWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    private val work = BackupWork(context)
    private val db = AppDatabase.open(context)
    private val repo = BackupRepository(db)
    private val source = MediaStoreGallerySource(context)

    // The periodic scan and an immediate request share one process. A lost process drops the lease.
    private companion object {
        val lease = Mutex()
    }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        val channel = "backup-transfer"
        val notifications = applicationContext.getSystemService(NotificationManager::class.java)
        notifications.createNotificationChannel(NotificationChannel(channel, "Backup", NotificationManager.IMPORTANCE_LOW))
        val notification = Notification.Builder(applicationContext, channel)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle("Backing up to your PC")
            .setOngoing(true)
            .build()
        return if (Build.VERSION.SDK_INT >= 29) {
            ForegroundInfo(1, notification, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else ForegroundInfo(1, notification)
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        try {
            withTimeoutOrNull(8 * 60_000L) {
                lease.withLock {
                    try {
                        setForeground(getForegroundInfo())
                    } catch (_: IllegalStateException) {
                        // Android deferred foreground promotion. Continue within the bounded worker slice.
                    }
                    drain()
                }
            } ?: Result.retry()
        } catch (e: CancellationException) {
            throw e
        } catch (_: PcOfflineException) {
            Result.retry()
        } catch (_: TransferFailure) {
            Result.failure()
        } catch (_: SecurityException) {
            Result.failure()
        }
    }

    private suspend fun drain(): Result = coroutineScope {
        val pcs = db.pairedPcDao().all()
        if (pcs.isEmpty()) return@coroutineScope Result.success()
        val vault = TokenVault(applicationContext)
        val dao = db.queueDao()
        val retry = ConcurrentHashMap.newKeySet<String>()
        val offline = ConcurrentHashMap.newKeySet<String>()
        // Initialize independently so a rejected token never cancels a sibling's work.
        val clients = pcs.map { pc ->
            async {
                val target = pc.targetId
                try {
                    if (inputData.getBoolean("scan", false) && work.autoEnabled(target)) {
                        work.scan(source, repo, target)
                    }
                    if (!work.autoEnabled(target)) dao.pauseAutomatic(target)
                    val cancelled = dao.cancelled(target)
                    val importKey = "imported_$target"
                    val needsImport = work.prefs.getLong(importKey, -1) != pc.pairedAt
                    if (!needsImport && cancelled.isEmpty() && dao.nextQueued(target, 1).isEmpty()) return@async null
                    val token = vault.load(pc.deviceId) ?: throw TransferFailure("Pair again")
                    val client = ConnectorClient(pc, token) {
                        work.checkPolicy()
                        val current = db.pairedPcDao().find(pc.deviceId)
                        if (current?.targetId != target || current.pairedAt != pc.pairedAt) throw PcOfflineException()
                    }
                    client.health()
                    if (needsImport) {
                        repo.importReceipts(client)
                        work.prefs.edit().putLong(importKey, pc.pairedAt).apply()
                    }
                    for (row in cancelled) {
                        try {
                            val id = requireNotNull(row.uploadId)
                            client.cancel(id)
                            dao.clearCancelledUpload(row.id, id)
                        } catch (_: TransferFailure) {
                            retry.add(target)
                        }
                    }
                    target to client
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (e is PcOfflineException) {
                        offline.add(target)
                        retry.add(target)
                    }
                    null
                }
            }
        }.awaitAll().filterNotNull().toMap()

        val failed = drainDestinations(
            targets = clients.keys.toList(),
            limit = work::uploadLimit,
            next = dao::nextQueued,
            process = { row -> repo.process(row, clients.getValue(row.targetId), source) },
        )
        offline.addAll(failed)
        retry.addAll(failed)
        if (offline.isNotEmpty()) {
            work.checkPolicy()
            val pairing = PairingRepository(db, vault, PairingClient(), PcDiscovery(applicationContext))
            pcs.filter { it.targetId in offline }.forEach { pairing.checkConnection(it) }
        }
        when {
            retry.isEmpty() -> Result.success()
            pcs.size == 1 || inputData.getBoolean("retry", false) -> Result.retry()
            else -> {
                work.scheduleRetry(inputData.getBoolean("scan", false))
                Result.success()
            }
        }
    }

}
