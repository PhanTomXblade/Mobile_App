package com.backup.mobile.ui

import com.backup.mobile.data.GalleryItem
import com.backup.mobile.data.HistoryEntity
import com.backup.mobile.data.QueueItemEntity
import com.backup.mobile.data.TransferSpeedTracker
import com.backup.mobile.domain.Phase
import java.util.Calendar
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GalleryStateMapperTest {
    private fun item(
        id: String,
        name: String = "$id.jpg",
        isVideo: Boolean = false,
        size: Long = 2_000_000L,
        dateTakenMs: Long = 1_700_000_000_000L,
        bucket: String = "Camera",
    ) = GalleryItem(
        mediaId = id,
        contentUri = "content://media/$id",
        displayName = name,
        mimeType = if (isVideo) "video/mp4" else "image/jpeg",
        isVideo = isVideo,
        sizeBytes = size,
        dateTakenMillis = dateTakenMs,
        dateModifiedSeconds = dateTakenMs / 1000L,
        durationMillis = if (isVideo) 65_000L else 0L,
        bucketName = bucket,
    )

    private fun queueRow(
        item: GalleryItem,
        phase: Phase,
        offset: Long = 0L,
        reason: String? = null,
    ) = QueueItemEntity(
        id = 1L,
        targetId = "pc-1",
        mediaId = item.mediaId,
        sourceVersion = item.sourceVersion,
        displayName = item.displayName,
        sizeBytes = item.sizeBytes,
        phase = phase.name,
        sourceSha256 = "a".repeat(64),
        createKey = "c-${item.mediaId}",
        commitKey = "m-${item.mediaId}",
        offsetHint = offset,
        blockReason = reason,
        updatedAt = 100L,
    )

    @Test
    fun hundredPercentUploadIsQualifiedNotBackedUp() {
        val label = GalleryStateMapper.qualifiedStatusLabel(Phase.UPLOADING, 100, null)
        assertTrue(label.contains("100% uploaded"))
        assertFalse(label.contains("Backed up", ignoreCase = true))

        val checking = GalleryStateMapper.qualifiedStatusLabel(Phase.CHECKING_SAVED_FILE, 100, null)
        assertTrue(checking.contains("checking saved file", ignoreCase = true))
        assertFalse(checking.contains("Backed up", ignoreCase = true))
    }

    @Test
    fun mapsGalleryTilesAndFiltersAccurately() {
        val photo1 = item("m1", bucket = "Camera")
        val video1 = item("m2", name = "clip.mp4", isVideo = true, bucket = "Camera")
        val shot = item("m3", bucket = "Screenshots")
        val rows = listOf(
            queueRow(photo1, Phase.SAVED, offset = photo1.sizeBytes),
            queueRow(video1, Phase.UPLOADING, offset = video1.sizeBytes / 2),
        )

        val tiles = GalleryStateMapper.mapTiles(listOf(photo1, video1, shot), rows)
        assertEquals(3, tiles.size)
        assertTrue(tiles[0].isBackedUp)
        assertEquals(SemanticTone.VERIFIED, tiles[0].tone)

        assertTrue(tiles[1].isActive)
        assertEquals(50, tiles[1].uploadPercent)
        assertEquals(SemanticTone.TRANSFERRING, tiles[1].tone)

        assertFalse(tiles[2].isBackedUp)
        assertTrue(tiles[2].canBackUp)
        assertEquals(SemanticTone.NEUTRAL, tiles[2].tone)

        assertEquals(1, GalleryStateMapper.applyFilter(tiles, GalleryFilter.BackedUp).size)
        assertEquals(2, GalleryStateMapper.applyFilter(tiles, GalleryFilter.NotBackedUp).size)
        assertEquals(1, GalleryStateMapper.applyFilter(tiles, GalleryFilter.Videos).size)
        assertEquals(2, GalleryStateMapper.applyFilter(tiles, GalleryFilter.Album("Camera")).size)
    }

    @Test
    fun groupsItemsIntoTodayYesterdayAndDateSections() {
        val now = Calendar.getInstance().apply {
            set(2026, Calendar.DECEMBER, 12, 15, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val dayMs = 24 * 60 * 60 * 1000L

        val todayItem = item("t1", dateTakenMs = now - 60_000L)
        val yesterdayItem = item("y1", dateTakenMs = now - dayMs)
        val olderItem = item("o1", dateTakenMs = now - 4 * dayMs)

        val tiles = GalleryStateMapper.mapTiles(listOf(todayItem, yesterdayItem, olderItem), emptyList())
        val sections = GalleryStateMapper.groupByDate(tiles, nowMillis = now, locale = Locale.US)

        assertEquals(3, sections.size)
        assertEquals("Today", sections[0].title)
        assertEquals("Yesterday", sections[1].title)
        assertTrue(sections[2].title.contains("Dec 8"))
    }

    @Test
    fun cloudSummaryReflectsVerifyingPausedOfflineFailedAndComplete() {
        val photo = item("m1", name = "IMG_0001.jpg")
        val tileUnbacked = GalleryStateMapper.mapTiles(listOf(photo), emptyList())

        // Pending
        val pending = GalleryStateMapper.summarizeCloud(tileUnbacked, emptyList(), emptyList(), pcOnline = true, autoBackupEnabled = false)
        assertEquals(CloudBannerState.PENDING_BACKUP, pending.state)

        // Verifying (100% uploaded, still checking)
        val verifyingRow = queueRow(photo, Phase.CHECKING_SAVED_FILE, offset = photo.sizeBytes)
        val verifying = GalleryStateMapper.summarizeCloud(
            GalleryStateMapper.mapTiles(listOf(photo), listOf(verifyingRow)),
            listOf(verifyingRow),
            emptyList(),
            pcOnline = true,
            autoBackupEnabled = true,
        )
        assertEquals(CloudBannerState.VERIFYING, verifying.state)
        assertTrue(verifying.subtitle.contains("100% uploaded"))

        // Paused
        val pausedRow = queueRow(photo, Phase.PAUSED, offset = photo.sizeBytes / 2)
        val paused = GalleryStateMapper.summarizeCloud(
            GalleryStateMapper.mapTiles(listOf(photo), listOf(pausedRow)),
            listOf(pausedRow),
            emptyList(),
            pcOnline = true,
            autoBackupEnabled = true,
        )
        assertEquals(CloudBannerState.PAUSED, paused.state)

        // Offline
        val offline = GalleryStateMapper.summarizeCloud(tileUnbacked, emptyList(), emptyList(), pcOnline = false, autoBackupEnabled = true)
        assertEquals(CloudBannerState.OFFLINE, offline.state)

        // Failed
        val failedRow = queueRow(photo, Phase.FAILED, reason = "Checksum mismatch")
        val failed = GalleryStateMapper.summarizeCloud(
            GalleryStateMapper.mapTiles(listOf(photo), listOf(failedRow)),
            listOf(failedRow),
            emptyList(),
            pcOnline = true,
            autoBackupEnabled = true,
        )
        assertEquals(CloudBannerState.NEEDS_ATTENTION, failed.state)

        // Complete with receipt
        val savedRow = queueRow(photo, Phase.SAVED, offset = photo.sizeBytes)
        val receipt = HistoryEntity(
            id = 1L,
            receiptId = "r1",
            displayName = photo.displayName,
            sizeBytes = photo.sizeBytes,
            destinationLabel = "Home PC",
            outcome = Phase.SAVED.name,
            completedAt = 200L,
        )
        val complete = GalleryStateMapper.summarizeCloud(
            GalleryStateMapper.mapTiles(listOf(photo), listOf(savedRow)),
            listOf(savedRow),
            listOf(receipt),
            pcOnline = true,
            autoBackupEnabled = true,
        )
        assertEquals(CloudBannerState.ALL_BACKED_UP, complete.state)
        assertEquals(SemanticTone.VERIFIED, complete.tone)
    }

    @Test
    fun formatsDurationsAndSizes() {
        assertEquals("1:05", GalleryStateMapper.formatDuration(65_000L))
        assertEquals("0:09", GalleryStateMapper.formatDuration(9_000L))
        assertEquals("1.0 MB", GalleryStateMapper.formatFileSize(1_048_576L))
    }

    @Test
    fun mapsAllSemanticRolesAndCommitCheckingCopy() {
        assertEquals(SemanticTone.NEUTRAL, GalleryStateMapper.semanticToneFor(null))
        assertEquals(SemanticTone.NEUTRAL, GalleryStateMapper.semanticToneFor(Phase.CANCELLED))
        assertEquals(SemanticTone.WAITING, GalleryStateMapper.semanticToneFor(Phase.QUEUED))
        assertEquals(SemanticTone.WAITING, GalleryStateMapper.semanticToneFor(Phase.PAUSED))
        assertEquals(SemanticTone.WAITING, GalleryStateMapper.semanticToneFor(Phase.WAITING_FOR_PC))
        assertEquals(SemanticTone.TRANSFERRING, GalleryStateMapper.semanticToneFor(Phase.UPLOADING))
        assertEquals(SemanticTone.TRANSFERRING, GalleryStateMapper.semanticToneFor(Phase.CHECKING_SAVED_FILE))
        assertEquals(SemanticTone.TRANSFERRING, GalleryStateMapper.semanticToneFor(Phase.COMMITTING))
        assertEquals(SemanticTone.VERIFIED, GalleryStateMapper.semanticToneFor(Phase.SAVED))
        assertEquals(SemanticTone.VERIFIED, GalleryStateMapper.semanticToneFor(Phase.ALREADY_BACKED_UP))
        assertEquals(SemanticTone.FAILED, GalleryStateMapper.semanticToneFor(Phase.FAILED))

        val checking = GalleryStateMapper.qualifiedStatusLabel(Phase.COMMITTING, 100, "Checking final result when the PC reconnects")
        assertTrue(checking.contains("Checking final result"))
        assertFalse(checking.contains("Backed up", ignoreCase = true))
    }

    @Test
    fun tracksAndFormatsLiveUploadSpeed() {
        TransferSpeedTracker.clearAll()
        try {
            TransferSpeedTracker.record(itemId = 7L, bytes = 1_048_576L, nowMs = 1_000L)
            TransferSpeedTracker.record(itemId = 7L, bytes = 1_048_576L, nowMs = 2_000L)
            val snap = TransferSpeedTracker.snapshot.value
            assertEquals(2_097_152L, snap.totalBytesPerSec)
            assertEquals(2_097_152L, snap.byItemBytesPerSec[7L])

            assertEquals("2.0 MB/s", GalleryStateMapper.formatSpeed(snap.totalBytesPerSec))
            val label = GalleryStateMapper.qualifiedStatusLabel(
                Phase.UPLOADING,
                uploadPercent = 45,
                blockReason = null,
                speedBytesPerSec = snap.byItemBytesPerSec[7L] ?: 0L,
            )
            assertTrue(label.contains("45%"))
            assertTrue(label.contains("2.0 MB/s"))

            TransferSpeedTracker.clear(itemId = 7L, nowMs = 2_100L)
            assertEquals(0L, TransferSpeedTracker.snapshot.value.totalBytesPerSec)
        } finally {
            TransferSpeedTracker.clearAll()
        }
    }

    @Test
    fun mapsFiltersAndGroupsLargeGalleryOf2500Items() {
        val base = 1_750_000_000_000L
        val items = (0 until 2_500).map { idx ->
            item(
                id = "media:$idx",
                isVideo = idx % 10 == 0,
                dateTakenMs = base - (idx / 25) * 86_400_000L,
                bucket = if (idx % 3 == 0) "Camera" else "Screenshots",
            )
        }
        val rows = items.take(500).mapIndexed { i, it ->
            queueRow(it, Phase.SAVED, offset = it.sizeBytes).copy(id = i + 1L)
        }
        val tiles = GalleryStateMapper.mapTiles(items, rows)
        val filters = GalleryStateMapper.buildFilters(tiles)
        val counts = GalleryStateMapper.countFilters(tiles, filters)
        val sections = GalleryStateMapper.groupByDate(tiles, nowMillis = base)

        assertEquals(2_500, tiles.size)
        assertEquals(2_500, counts[GalleryFilter.All])
        assertEquals(500, counts[GalleryFilter.BackedUp])
        assertEquals(2_000, counts[GalleryFilter.NotBackedUp])
        assertEquals(250, counts[GalleryFilter.Videos])
        assertEquals(100, sections.size)
        assertEquals("Today", sections.first().title)
        assertEquals("Yesterday", sections[1].title)
    }

    @Test
    fun sortActiveQueuePlacesActiveUploadOnTop() {
        val rows = listOf(
            queueRow(item("1"), Phase.PAUSED).copy(id = 1L, blockReason = "Automatic backup settings changed"),
            queueRow(item("2"), Phase.FAILED).copy(id = 2L),
            queueRow(item("3"), Phase.QUEUED).copy(id = 3L),
            queueRow(item("4"), Phase.SAVED).copy(id = 4L),
            queueRow(item("5"), Phase.CANCELLED).copy(id = 5L),
            queueRow(item("6"), Phase.UPLOADING, offset = 50L).copy(id = 6L),
            queueRow(item("7"), Phase.COMMITTING).copy(id = 7L),
            queueRow(item("8"), Phase.PAUSED, offset = 40L).copy(id = 8L, blockReason = "Paused by user", updatedAt = 200L),
        )
        val sorted = GalleryStateMapper.sortActiveQueue(rows)
        assertEquals(listOf(6L, 7L, 8L, 3L, 1L, 2L), sorted.map { it.id })
    }
}
