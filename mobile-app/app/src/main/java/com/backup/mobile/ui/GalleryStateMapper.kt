package com.backup.mobile.ui

import com.backup.mobile.data.GalleryItem
import com.backup.mobile.data.HistoryEntity
import com.backup.mobile.data.QueueItemEntity
import com.backup.mobile.domain.Phase
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Semantic state role mapped onto [com.backup.mobile.ui.theme.LocalBackupColors]. */
enum class SemanticTone {
    NEUTRAL,
    WAITING,
    TRANSFERRING,
    VERIFIED,
    FAILED,
}

/** High-level cloud sync state shown in the Home gallery top bar & status card. */
enum class CloudBannerState {
    ALL_BACKED_UP,
    UPLOADING,
    VERIFYING,
    COMMITTING,
    PAUSED,
    OFFLINE,
    NEEDS_ATTENTION,
    PENDING_BACKUP,
    EMPTY,
}

/** Gallery filter tabs/chips shown below the cloud header. */
sealed interface GalleryFilter {
    val label: String

    data object All : GalleryFilter {
        override val label = "All"
    }
    data object NotBackedUp : GalleryFilter {
        override val label = "On device"
    }
    data object BackedUp : GalleryFilter {
        override val label = "Backed up"
    }
    data object Videos : GalleryFilter {
        override val label = "Videos"
    }
    data class Album(val bucketName: String) : GalleryFilter {
        override val label: String get() = bucketName
    }
}

/** Paging grid item or date separator for [GalleryHomeScreen]. */
sealed interface GalleryGridEntry {
    data class DateHeader(val key: String, val title: String) : GalleryGridEntry
    data class MediaItem(val item: GalleryItem) : GalleryGridEntry
}

/** One gallery item combined with its authoritative Room-backed cloud status. */
data class GalleryTileState(
    val item: GalleryItem,
    val queueRow: QueueItemEntity?,
    val phase: Phase?,
    val uploadFraction: Float,
    val uploadPercent: Int,
    val speedBytesPerSec: Long = 0L,
    val statusLabel: String,
    val tone: SemanticTone,
) {
    val isBackedUp: Boolean get() = phase?.isBackedUp == true
    val isActive: Boolean get() = phase?.isActive == true
    val isQueuedOrPaused: Boolean get() = phase == Phase.QUEUED || phase == Phase.PAUSED || phase == Phase.WAITING_FOR_PC
    val isFailed: Boolean get() = phase == Phase.FAILED
    val canBackUp: Boolean get() = phase == null || phase == Phase.FAILED || phase == Phase.CANCELLED
}

data class GalleryDateSection(
    val key: String,
    val title: String,
    val items: List<GalleryTileState>,
) {
    val unbackedCount: Int get() = items.count { it.canBackUp }
}

data class CloudSummary(
    val state: CloudBannerState,
    val title: String,
    val subtitle: String,
    val progress: Float?,
    val backedUpCount: Int,
    val totalGalleryCount: Int,
    val remainingCount: Int,
    val activeCount: Int,
    val pausedCount: Int,
    val failedCount: Int,
    val waitingOfflineCount: Int,
    val speedBytesPerSec: Long = 0L,
    val tone: SemanticTone,
)

/** Backup scope matching spec Step 5 & Settings screen. */
enum class BackupScope(val label: String) {
    FULL_GALLERY("Full gallery"),
    NEW_ONLY("New items only"),
}

object GalleryStateMapper {
    fun semanticToneFor(phase: Phase?): SemanticTone = when (phase) {
        null, Phase.CANCELLED -> SemanticTone.NEUTRAL
        Phase.QUEUED, Phase.PAUSED, Phase.WAITING_FOR_PC -> SemanticTone.WAITING
        Phase.UPLOADING, Phase.CHECKING_SAVED_FILE, Phase.COMMITTING -> SemanticTone.TRANSFERRING
        Phase.SAVED, Phase.ALREADY_BACKED_UP -> SemanticTone.VERIFIED
        Phase.FAILED -> SemanticTone.FAILED
    }

    /**
     * Produces user-facing copy that strictly qualifies 100% as upload progress until
     * a durable PC receipt arrives (backup-screen-review rule 2).
     */
    fun qualifiedStatusLabel(
        phase: Phase?,
        uploadPercent: Int,
        blockReason: String?,
        speedBytesPerSec: Long = 0L,
    ): String = when (phase) {
        null -> "Not backed up"
        Phase.QUEUED -> "Queued for backup"
        Phase.UPLOADING -> if (uploadPercent >= 100) {
            "100% uploaded — waiting to verify"
        } else {
            val speed = if (speedBytesPerSec > 0L) " • ${formatSpeed(speedBytesPerSec)}" else ""
            "Uploading • $uploadPercent%$speed"
        }
        Phase.CHECKING_SAVED_FILE -> blockReason ?: "100% uploaded — checking saved file on PC"
        Phase.COMMITTING -> blockReason ?: "Saving & awaiting receipt"
        Phase.SAVED -> "Backed up"
        Phase.ALREADY_BACKED_UP -> "Already backed up"
        Phase.PAUSED -> if (uploadPercent > 0) "Paused at $uploadPercent% uploaded" else "Paused"
        Phase.WAITING_FOR_PC -> blockReason ?: "Waiting for PC"
        Phase.FAILED -> blockReason ?: "Needs attention"
        Phase.CANCELLED -> "Cancelled"
    }

    fun uploadFraction(row: QueueItemEntity?): Float {
        if (row == null) return 0f
        val phase = Phase.valueOf(row.phase)
        return when (phase) {
            Phase.SAVED, Phase.ALREADY_BACKED_UP, Phase.CHECKING_SAVED_FILE, Phase.COMMITTING -> 1f
            Phase.UPLOADING, Phase.PAUSED, Phase.WAITING_FOR_PC -> {
                if (row.sizeBytes <= 0L) 0f
                else (row.offsetHint.toFloat() / row.sizeBytes.toFloat()).coerceIn(0f, 1f)
            }
            else -> 0f
        }
    }

    /**
     * Filters out terminal items and places active and user-paused/in-progress items at the top.
     */
    fun sortActiveQueue(queue: List<QueueItemEntity>): List<QueueItemEntity> =
        queue
            .mapNotNull { row ->
                val phase = runCatching { Phase.valueOf(row.phase) }.getOrNull() ?: return@mapNotNull null
                if (phase.isBackedUp || phase == Phase.CANCELLED) return@mapNotNull null
                row to phase
            }
            .sortedWith(
                compareBy<Pair<QueueItemEntity, Phase>>(
                    { (row, phase) ->
                        when (phase) {
                            Phase.UPLOADING -> 0
                            Phase.COMMITTING -> 1
                            Phase.CHECKING_SAVED_FILE -> 2
                            Phase.PAUSED -> if (row.offsetHint > 0L || row.blockReason == "Paused by user") 3 else 6
                            Phase.QUEUED -> 4
                            Phase.WAITING_FOR_PC -> 5
                            Phase.FAILED -> 7
                            else -> 8
                        }
                    },
                    { (row, phase) ->
                        if (phase == Phase.PAUSED && (row.offsetHint > 0L || row.blockReason == "Paused by user")) {
                            -row.updatedAt
                        } else {
                            0L
                        }
                    },
                    { (row, _) -> row.id },
                ),
            )
            .map { it.first }

    fun mapTile(
        item: GalleryItem,
        row: QueueItemEntity?,
        speedBytesPerSec: Long = 0L,
    ): GalleryTileState {
        val phase = row?.let { runCatching { Phase.valueOf(it.phase) }.getOrNull() }
        val frac = uploadFraction(row)
        val pct = (frac * 100f).toInt().coerceIn(0, 100)
        val speed = if (phase == Phase.UPLOADING && row != null) speedBytesPerSec else 0L
        return GalleryTileState(
            item = item,
            queueRow = row,
            phase = phase,
            uploadFraction = frac,
            uploadPercent = pct,
            speedBytesPerSec = speed,
            statusLabel = qualifiedStatusLabel(phase, pct, row?.blockReason, speed),
            tone = semanticToneFor(phase),
        )
    }

    fun mapTiles(
        gallery: List<GalleryItem>,
        queue: List<QueueItemEntity>,
        itemSpeeds: Map<Long, Long> = emptyMap(),
    ): List<GalleryTileState> {
        // A receipt for an older version must never mark modified media as backed up.
        val byExactKey = queue.associateBy { it.mediaId to it.sourceVersion }
        return gallery.map { item ->
            val row = byExactKey[item.mediaId to item.sourceVersion]
            mapTile(item, row, row?.let { itemSpeeds[it.id] } ?: 0L)
        }
    }

    fun countFilters(tiles: List<GalleryTileState>, filters: List<GalleryFilter>): Map<GalleryFilter, Int> {
        var backedUp = 0
        var notBackedUp = 0
        var videos = 0
        val albumCounts = HashMap<String, Int>()
        for (tile in tiles) {
            if (tile.isBackedUp) backedUp++ else notBackedUp++
            if (tile.item.isVideo) videos++
            albumCounts[tile.item.bucketName] = (albumCounts[tile.item.bucketName] ?: 0) + 1
        }
        return filters.associateWith { filter ->
            when (filter) {
                GalleryFilter.All -> tiles.size
                GalleryFilter.NotBackedUp -> notBackedUp
                GalleryFilter.BackedUp -> backedUp
                GalleryFilter.Videos -> videos
                is GalleryFilter.Album -> albumCounts[filter.bucketName] ?: 0
            }
        }
    }

    fun applyFilter(tiles: List<GalleryTileState>, filter: GalleryFilter): List<GalleryTileState> = when (filter) {
        GalleryFilter.All -> tiles
        GalleryFilter.NotBackedUp -> tiles.filter { !it.isBackedUp }
        GalleryFilter.BackedUp -> tiles.filter { it.isBackedUp }
        GalleryFilter.Videos -> tiles.filter { it.item.isVideo }
        is GalleryFilter.Album -> tiles.filter { it.item.bucketName == filter.bucketName }
    }

    fun buildFilters(tiles: List<GalleryTileState>): List<GalleryFilter> {
        val base = mutableListOf<GalleryFilter>(
            GalleryFilter.All,
            GalleryFilter.NotBackedUp,
            GalleryFilter.BackedUp,
        )
        if (tiles.any { it.item.isVideo }) {
            base += GalleryFilter.Videos
        }
        val albums = tiles
            .groupingBy { it.item.bucketName }
            .eachCount()
            .entries
            .sortedByDescending { it.value }
            .take(5)
            .map { GalleryFilter.Album(it.key) }
        base += albums
        return base
    }

    fun dateHeaderFor(
        dateTakenMillis: Long,
        nowMillis: Long = System.currentTimeMillis(),
        locale: Locale = Locale.getDefault(),
    ): Pair<String, String> {
        val zone = ZoneId.systemDefault()
        val today = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
        val yesterday = today.minusDays(1)
        val date = Instant.ofEpochMilli(dateTakenMillis).atZone(zone).toLocalDate()
        val title = when (date) {
            today -> "Today"
            yesterday -> "Yesterday"
            else -> if (date.year == today.year) {
                date.format(DateTimeFormatter.ofPattern("EEE, MMM d", locale))
            } else {
                date.format(DateTimeFormatter.ofPattern("MMM d, yyyy", locale))
            }
        }
        return date.toString() to title
    }

    fun groupByDate(
        tiles: List<GalleryTileState>,
        nowMillis: Long = System.currentTimeMillis(),
        locale: Locale = Locale.getDefault(),
    ): List<GalleryDateSection> {
        if (tiles.isEmpty()) return emptyList()
        val zone = ZoneId.systemDefault()
        val today = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
        val yesterday = today.minusDays(1)
        val currentYear = today.year
        val sameYearFmt = DateTimeFormatter.ofPattern("EEE, MMM d", locale)
        val otherYearFmt = DateTimeFormatter.ofPattern("MMM d, yyyy", locale)

        val grouped = LinkedHashMap<String, MutableList<GalleryTileState>>()
        val titles = HashMap<String, String>()
        for (tile in tiles) {
            val date: LocalDate = Instant.ofEpochMilli(tile.item.dateTakenMillis).atZone(zone).toLocalDate()
            val key = date.toString()
            grouped.getOrPut(key) { mutableListOf() }.add(tile)
            if (key !in titles) {
                titles[key] = when (date) {
                    today -> "Today"
                    yesterday -> "Yesterday"
                    else -> if (date.year == currentYear) date.format(sameYearFmt) else date.format(otherYearFmt)
                }
            }
        }
        return grouped.map { (k, list) ->
            GalleryDateSection(key = k, title = titles[k] ?: k, items = list)
        }
    }

    fun summarizeCloud(
        tiles: List<GalleryTileState>,
        queue: List<QueueItemEntity>,
        history: List<HistoryEntity>,
        pcOnline: Boolean,
        autoBackupEnabled: Boolean,
        destinationLabel: String = "Home PC",
        speedBytesPerSec: Long = 0L,
        totalGalleryCount: Int = tiles.size,
        backedUpGalleryCount: Int = tiles.count { it.isBackedUp },
    ): CloudSummary {
        val phases = queue.mapNotNull { row ->
            runCatching { Phase.valueOf(row.phase) }.getOrNull()?.let { row to it }
        }
        val activeRows = phases.filter { it.second.isActive }
        val queuedRows = phases.filter { it.second == Phase.QUEUED }
        val pausedRows = phases.filter { it.second == Phase.PAUSED }
        val offlineRows = phases.filter { it.second == Phase.WAITING_FOR_PC }
        val failedRows = phases.filter { it.second == Phase.FAILED }

        val unbackedGalleryCount = totalGalleryCount - backedUpGalleryCount
        val remainingQueueCount = activeRows.size + queuedRows.size + pausedRows.size + offlineRows.size

        if (activeRows.isNotEmpty()) {
            val primary = activeRows.first()
            val primaryPhase = primary.second
            val avgProgress = activeRows
                .map { uploadFraction(it.first) }
                .average()
                .toFloat()
                .coerceIn(0f, 1f)
            val pct = (avgProgress * 100f).toInt()
            val inFlightCount = activeRows.size + queuedRows.size

            return when (primaryPhase) {
                Phase.CHECKING_SAVED_FILE -> CloudSummary(
                    state = CloudBannerState.VERIFYING,
                    title = "Checking saved file on $destinationLabel",
                    subtitle = "${primary.first.displayName} • 100% uploaded, verifying checksum",
                    progress = null,
                    backedUpCount = backedUpGalleryCount,
                    totalGalleryCount = totalGalleryCount,
                    remainingCount = inFlightCount,
                    activeCount = activeRows.size,
                    pausedCount = pausedRows.size,
                    failedCount = failedRows.size,
                    waitingOfflineCount = offlineRows.size,
                    tone = SemanticTone.TRANSFERRING,
                )
                Phase.COMMITTING -> CloudSummary(
                    state = CloudBannerState.COMMITTING,
                    title = "Saving to $destinationLabel",
                    subtitle = "${primary.first.displayName} • Awaiting verified receipt",
                    progress = null,
                    backedUpCount = backedUpGalleryCount,
                    totalGalleryCount = totalGalleryCount,
                    remainingCount = inFlightCount,
                    activeCount = activeRows.size,
                    pausedCount = pausedRows.size,
                    failedCount = failedRows.size,
                    waitingOfflineCount = offlineRows.size,
                    tone = SemanticTone.TRANSFERRING,
                )
                else -> CloudSummary(
                    state = CloudBannerState.UPLOADING,
                    title = "Backing up $inFlightCount ${if (inFlightCount == 1) "item" else "items"}",
                    subtitle = buildString {
                        append(primary.first.displayName)
                        append(" • ")
                        append(if (pct >= 100) "100% uploaded (verifying next)" else "$pct% uploaded")
                        if (pct < 100 && speedBytesPerSec > 0L) {
                            append(" • ")
                            append(formatSpeed(speedBytesPerSec))
                        }
                    },
                    progress = avgProgress,
                    backedUpCount = backedUpGalleryCount,
                    totalGalleryCount = totalGalleryCount,
                    remainingCount = inFlightCount,
                    activeCount = activeRows.size,
                    pausedCount = pausedRows.size,
                    failedCount = failedRows.size,
                    waitingOfflineCount = offlineRows.size,
                    speedBytesPerSec = speedBytesPerSec,
                    tone = SemanticTone.TRANSFERRING,
                )
            }
        }

        if (queuedRows.isNotEmpty()) {
            return CloudSummary(
                state = CloudBannerState.UPLOADING,
                title = "Preparing ${queuedRows.size} ${if (queuedRows.size == 1) "item" else "items"}",
                subtitle = "Connecting to $destinationLabel…",
                progress = null,
                backedUpCount = backedUpGalleryCount,
                totalGalleryCount = totalGalleryCount,
                remainingCount = queuedRows.size,
                activeCount = 0,
                pausedCount = pausedRows.size,
                failedCount = failedRows.size,
                waitingOfflineCount = offlineRows.size,
                tone = SemanticTone.TRANSFERRING,
            )
        }

        if (!pcOnline || offlineRows.isNotEmpty()) {
            val waiting = maxOf(offlineRows.size, unbackedGalleryCount)
            return CloudSummary(
                state = CloudBannerState.OFFLINE,
                title = "Waiting for $destinationLabel",
                subtitle = if (waiting > 0) {
                    "$waiting ${if (waiting == 1) "item" else "items"} will resume automatically on Wi-Fi"
                } else {
                    "$destinationLabel is currently offline"
                },
                progress = null,
                backedUpCount = backedUpGalleryCount,
                totalGalleryCount = totalGalleryCount,
                remainingCount = waiting,
                activeCount = 0,
                pausedCount = pausedRows.size,
                failedCount = failedRows.size,
                waitingOfflineCount = offlineRows.size,
                tone = SemanticTone.WAITING,
            )
        }

        if (pausedRows.isNotEmpty()) {
            return CloudSummary(
                state = CloudBannerState.PAUSED,
                title = "Backup paused",
                subtitle = "${pausedRows.size} ${if (pausedRows.size == 1) "item" else "items"} ready to resume from last saved offset",
                progress = null,
                backedUpCount = backedUpGalleryCount,
                totalGalleryCount = totalGalleryCount,
                remainingCount = pausedRows.size,
                activeCount = 0,
                pausedCount = pausedRows.size,
                failedCount = failedRows.size,
                waitingOfflineCount = 0,
                tone = SemanticTone.WAITING,
            )
        }

        if (failedRows.isNotEmpty()) {
            return CloudSummary(
                state = CloudBannerState.NEEDS_ATTENTION,
                title = "${failedRows.size} ${if (failedRows.size == 1) "item needs" else "items need"} attention",
                subtitle = failedRows.first().first.blockReason ?: "Verification failed — tap Retry",
                progress = null,
                backedUpCount = backedUpGalleryCount,
                totalGalleryCount = totalGalleryCount,
                remainingCount = failedRows.size,
                activeCount = 0,
                pausedCount = 0,
                failedCount = failedRows.size,
                waitingOfflineCount = 0,
                tone = SemanticTone.FAILED,
            )
        }

        if (totalGalleryCount == 0) {
            return CloudSummary(
                state = CloudBannerState.EMPTY,
                title = "PC backup ready",
                subtitle = if (autoBackupEnabled) "Auto-backup on • $destinationLabel" else "Auto-backup off • $destinationLabel",
                progress = null,
                backedUpCount = 0,
                totalGalleryCount = 0,
                remainingCount = 0,
                activeCount = 0,
                pausedCount = 0,
                failedCount = 0,
                waitingOfflineCount = 0,
                tone = SemanticTone.NEUTRAL,
            )
        }

        if (unbackedGalleryCount > 0) {
            return CloudSummary(
                state = CloudBannerState.PENDING_BACKUP,
                title = "$unbackedGalleryCount ${if (unbackedGalleryCount == 1) "item" else "items"} not backed up",
                subtitle = if (autoBackupEnabled) {
                    "Auto-backup enabled • Ready to sync to $destinationLabel"
                } else {
                    "Auto-backup is off • Tap Back up all or select items"
                },
                progress = null,
                backedUpCount = backedUpGalleryCount,
                totalGalleryCount = totalGalleryCount,
                remainingCount = unbackedGalleryCount,
                activeCount = 0,
                pausedCount = 0,
                failedCount = 0,
                waitingOfflineCount = 0,
                tone = SemanticTone.WAITING,
            )
        }

        val lastSaved = history.firstOrNull()?.displayName
        return CloudSummary(
            state = CloudBannerState.ALL_BACKED_UP,
            title = "Backup complete",
            subtitle = if (lastSaved != null) {
                "All $backedUpGalleryCount items verified on $destinationLabel • Last: $lastSaved"
            } else {
                "All $backedUpGalleryCount items verified on $destinationLabel"
            },
            progress = 1f,
            backedUpCount = backedUpGalleryCount,
            totalGalleryCount = totalGalleryCount,
            remainingCount = remainingQueueCount,
            activeCount = 0,
            pausedCount = 0,
            failedCount = 0,
            waitingOfflineCount = 0,
            tone = SemanticTone.VERIFIED,
        )
    }

    fun formatSpeed(bytesPerSec: Long): String =
        if (bytesPerSec <= 0L) "" else "${formatFileSize(bytesPerSec)}/s"

    fun formatFileSize(bytes: Long): String {
        if (bytes < 1024L) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024.0) return String.format(Locale.US, "%.0f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024.0) return String.format(Locale.US, "%.1f MB", mb)
        return String.format(Locale.US, "%.2f GB", mb / 1024.0)
    }

    fun formatDuration(durationMillis: Long): String {
        val totalSeconds = (durationMillis / 1000L).coerceAtLeast(0L)
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        return if (hours > 0L) {
            String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.US, "%d:%02d", minutes, seconds)
        }
    }
}
