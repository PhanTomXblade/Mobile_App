package com.backup.mobile.data

import androidx.room.withTransaction
import com.backup.mobile.domain.Phase
import com.backup.mobile.wire.Receipt
import com.backup.mobile.wire.WireJson
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.combine
import kotlinx.serialization.encodeToString

enum class CancelResult { CANCELLED, CHECKING_FINAL_RESULT, NOT_FOUND_OR_TERMINAL }
data class CancelAllResult(val cancelledCount: Int, val checkingFinalResultCount: Int)

private class RowChanged : Exception()

/** Owns durable transitions. The worker may be stopped after any request or database write. */
class BackupRepository(private val db: AppDatabase) {
    private val dao = db.queueDao()
    private val historyDao = db.historyDao()
    private val paired = db.pairedPcDao().observeAll()

    val queue = dao.observeAll().combine(paired) { rows, pcs ->
        val targets = pcs.map { it.targetId }.toSet()
        rows.filter { it.targetId in targets }
    }
    val history = historyDao.observeAll().combine(paired) { rows, pcs ->
        val targets = pcs.map { it.targetId }.toSet()
        rows.filter { it.targetId in targets }
    }

    suspend fun enqueue(target: String, media: List<GalleryItem>, automatic: Boolean) {
        media.chunked(100).forEach { page ->
            db.withTransaction {
                if (db.pairedPcDao().all().none { it.targetId == target }) return@withTransaction
                for (item in page) {
                    if (item.isSample || item.sizeBytes <= 0) continue
                    val key = UUID.randomUUID().toString()
                    val row = QueueItemEntity(
                        targetId = target,
                        mediaId = item.mediaId,
                        sourceVersion = item.sourceVersion,
                        displayName = item.displayName,
                        sizeBytes = item.sizeBytes,
                        phase = Phase.QUEUED.name,
                        contentUri = item.contentUri,
                        createKey = key,
                        commitKey = key,
                        automatic = automatic,
                        updatedAt = System.currentTimeMillis(),
                    )
                    if (dao.insert(row) != -1L) continue
                    val old = dao.find(target, item.mediaId, item.sourceVersion) ?: continue
                    if (automatic) {
                        if (old.automatic && old.phase == Phase.PAUSED.name &&
                            old.blockReason == "Automatic backup settings changed"
                        ) dao.resumeIfAllowed(old.id, System.currentTimeMillis())
                        continue
                    }
                    if (old.phase == Phase.CANCELLED.name) dao.update(row.copy(id = old.id))
                    else if (old.phase in setOf("FAILED", "WAITING_FOR_PC", "PAUSED", "QUEUED")) {
                        if (old.automatic) dao.update(old.copy(automatic = false))
                        dao.resumeIfAllowed(old.id, System.currentTimeMillis())
                    }
                }
            }
        }
    }

    private fun historyEntry(pc: PairedPcEntity, receipt: Receipt) = HistoryEntity(
        receiptId = receipt.receiptId,
        targetId = pc.targetId,
        displayName = receipt.relativePath.substringAfterLast('/').substringAfterLast('\\'),
        sizeBytes = receipt.byteLength,
        destinationLabel = pc.pcName,
        outcome = Phase.SAVED.name,
        sha256 = receipt.sha256,
        receiptJson = WireJson.json.encodeToString(receipt),
        completedAt = Instant.parse(receipt.publishedAt).toEpochMilli(),
    )

    internal suspend fun importReceipts(client: ConnectorClient) {
        client.importReceipts { receipts ->
            db.withTransaction {
                receipts.forEach { historyDao.insert(historyEntry(client.pc, it)) }
            }
        }
    }

    /** A cancelled or paused row must never be revived by a delayed network reply. */
    private suspend fun update(previous: QueueItemEntity, next: QueueItemEntity): QueueItemEntity =
        db.withTransaction {
            val current = dao.get(previous.id)
            if (current != previous || db.pairedPcDao().all().none { it.targetId == current.targetId }) throw RowChanged()
            next.copy(updatedAt = System.currentTimeMillis()).also { dao.update(it) }
        }

    private suspend fun complete(
        item: QueueItemEntity,
        pc: PairedPcEntity,
        receipt: Receipt,
        outcome: Phase,
    ) = db.withTransaction {
        check(receipt.deviceId == pc.deviceId && receipt.destinationId == pc.destinationId)
        check(receipt.sha256 == item.sourceSha256 && receipt.byteLength == item.sizeBytes)
        historyDao.insert(historyEntry(pc, receipt))
        update(item, item.copy(
            phase = outcome.name, receiptId = receipt.receiptId,
            blockReason = null, offsetHint = item.sizeBytes,
        ))
    }

    internal suspend fun verifyHistory(client: ConnectorClient, entry: HistoryEntity): Boolean {
        check(entry.targetId == client.pc.targetId)
        val receipt = WireJson.json.decodeFromString<Receipt>(requireNotNull(entry.receiptJson))
        if (client.verify(receipt)) return true
        // Retirement only removes the stale receipt. It never deletes the published media.
        db.withTransaction {
            val target = client.pc.targetId
            historyDao.retire(target, receipt.receiptId)
            for (saved in dao.savedWith(target, receipt.receiptId)) {
                dao.update(freshAttempt(saved, "The PC copy changed or is missing. Retry to save it again."))
            }
        }
        return false
    }

    private fun freshAttempt(item: QueueItemEntity, reason: String): QueueItemEntity {
        val key = UUID.randomUUID().toString()
        return item.copy(
            phase = Phase.FAILED.name, blockReason = reason, createKey = key, commitKey = key,
            uploadId = null, sealedVersion = null, offsetHint = 0, receiptId = null, sourceSha256 = null,
        )
    }

    /** Returns false to request a delayed retry without losing the current operation. */
    internal suspend fun process(
        initial: QueueItemEntity,
        client: ConnectorClient,
        source: MediaStoreGallerySource,
    ): Boolean {
        if (client.pc.targetId != initial.targetId) return true
        var item = initial
        try {
            if (item.phase != Phase.COMMITTING.name && item.phase != Phase.CHECKING_SAVED_FILE.name) {
                item = update(item, item.copy(phase = Phase.UPLOADING.name, blockReason = null))
                if (item.sourceSha256 == null && (item.uploadId != null || historyDao.hasMatchingSize(item.targetId, item.sizeBytes))) {
                    val hash = source.computeSha256(item)
                    item = update(item, item.copy(sourceSha256 = hash))
                }
                if (item.uploadId == null) {
                    source.checkVersion(item)
                    val existingHash = item.sourceSha256
                    if (existingHash != null) {
                        val candidate = historyDao.matching(item.targetId, existingHash, item.sizeBytes)
                        if (candidate != null && verifyHistory(client, candidate)) {
                            val receipt = WireJson.json.decodeFromString<Receipt>(requireNotNull(candidate.receiptJson))
                            complete(item, client.pc, receipt, Phase.ALREADY_BACKED_UP)
                            return true
                        }
                    }
                    val id = client.create(item, source.uploadMetadata(item))
                    item = update(item, item.copy(uploadId = id))
                }
                var lastPersistedOffset = item.offsetHint
                var lastPersistedAt = System.currentTimeMillis()
                var lastCheckedAt = lastPersistedAt
                val streamedSha = client.upload(item, { offset -> source.open(item, offset) }) { offset ->
                    val now = System.currentTimeMillis()
                    if (offset == item.sizeBytes ||
                        offset - lastPersistedOffset >= 8 * 1024 * 1024L ||
                        now - lastPersistedAt >= 2_500L
                    ) {
                        item = update(item, item.copy(offsetHint = offset))
                        lastPersistedOffset = offset
                        lastPersistedAt = now
                        lastCheckedAt = now
                    } else if (now - lastCheckedAt >= 400L) {
                        lastCheckedAt = now
                        val latest = dao.get(item.id)
                        if (latest != item) {
                            if (latest?.phase == Phase.PAUSED.name) {
                                dao.savePausedOffset(item.id, offset, now)
                            }
                            throw RowChanged()
                        }
                    }
                }
                if (item.sourceSha256 == null) {
                    val hash = streamedSha ?: source.computeSha256(item)
                    item = update(item, item.copy(sourceSha256 = hash))
                }
                val version = client.seal(item)
                item = update(item, item.copy(phase = Phase.CHECKING_SAVED_FILE.name, sealedVersion = version))
            }

            if (item.phase == Phase.CHECKING_SAVED_FILE.name) {
                client.verifyDigest(item)
                source.checkVersion(item)
                item = update(item, item.copy(phase = Phase.COMMITTING.name, blockReason = null))
            }
            // COMMITTING is persisted before the request. Replay that exact key after any ambiguous result.
            val receipt = client.finishCommit(item, recovering = initial.phase == Phase.COMMITTING.name)
            if (receipt.operationId != item.commitKey) {
                if (!client.verify(receipt)) throw PcOfflineException("Retrying after an edited PC copy")
                complete(item, client.pc, receipt, Phase.ALREADY_BACKED_UP)
                // A leftover sealed upload expires safely if cleanup is interrupted.
                try {
                    client.cancel(requireNotNull(item.uploadId))
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // The receipt and terminal queue state are already durable.
                }
            } else {
                complete(item, client.pc, receipt, Phase.SAVED)
            }
            return true
        } catch (e: CancellationException) {
            throw e
        } catch (_: RowChanged) {
            return true
        } catch (e: Exception) {
            return recordFailure(item, e)
        }
    }

    private suspend fun recordFailure(item: QueueItemEntity, e: Exception): Boolean {
        val definitive = e is CommitEnded || e is CommitNeedsAttention
        val retry = e is PcOfflineException || (item.phase == Phase.COMMITTING.name && !definitive)
        val next = when {
            e is CommitEnded -> freshAttempt(item, requireNotNull(e.message))
            e is CommitNeedsAttention -> item.copy(phase = Phase.FAILED.name, blockReason = e.message)
            item.phase == Phase.COMMITTING.name -> item.copy(blockReason = "Checking final result when the PC reconnects")
            e is PcOfflineException && item.phase == Phase.CHECKING_SAVED_FILE.name -> item.copy(blockReason = e.message)
            e is PcOfflineException -> item.copy(phase = Phase.WAITING_FOR_PC.name, blockReason = e.message)
            e is UploadExpired -> freshAttempt(item, requireNotNull(e.message))
            else -> item.copy(
                phase = Phase.FAILED.name,
                blockReason = if (e is TransferFailure) e.message else "Cannot read the media. Check access and retry.",
            )
        }
        try {
            update(item, next)
        } catch (_: RowChanged) {
            return true
        }
        return !retry
    }

    suspend fun pause(id: Long): Boolean =
        dao.pauseIfAllowed(id, "Paused by user", System.currentTimeMillis()) > 0

    suspend fun pauseAll(target: String) = dao.pauseAllAllowed(target, "Paused by user", System.currentTimeMillis())
    suspend fun resume(id: Long): Boolean = dao.resumeIfAllowed(id, System.currentTimeMillis()) > 0
    suspend fun resumeAll(target: String) = dao.resumeAllPaused(target, System.currentTimeMillis())
    suspend fun retryAllFailed(target: String) = dao.retryAllFailed(target, System.currentTimeMillis())

    suspend fun cancel(id: Long): CancelResult = db.withTransaction {
        val item = dao.get(id) ?: return@withTransaction CancelResult.NOT_FOUND_OR_TERMINAL
        val phase = Phase.valueOf(item.phase)
        when {
            phase == Phase.COMMITTING || phase == Phase.CHECKING_SAVED_FILE -> CancelResult.CHECKING_FINAL_RESULT
            phase.isBackedUp || phase == Phase.CANCELLED -> CancelResult.NOT_FOUND_OR_TERMINAL
            else -> {
                dao.update(item.copy(phase = Phase.CANCELLED.name, updatedAt = System.currentTimeMillis()))
                CancelResult.CANCELLED
            }
        }
    }

    suspend fun cancelAll(target: String): CancelAllResult = db.withTransaction {
        val now = System.currentTimeMillis()
        val cancelled = dao.cancelAllAllowed(target, now)
        val finalizing = dao.countFinalizing(target)
        CancelAllResult(cancelledCount = cancelled, checkingFinalResultCount = finalizing)
    }
}
