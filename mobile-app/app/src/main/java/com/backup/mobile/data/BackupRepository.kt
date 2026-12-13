package com.backup.mobile.data

import androidx.room.withTransaction
import com.backup.mobile.domain.Phase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/** Result of the PC-side disk hash for one sealed version (digest endpoint, spec p. 13). */
data class PcDigest(val sealedVersion: String, val byteLength: Long, val sha256: String)

data class CommitReceipt(val receiptId: String, val sha256: String, val byteLength: Long, val destinationLabel: String)

/** Thrown when the target PC connector is temporarily unreachable. */
class PcOfflineException(message: String = "Waiting for Home PC on Wi-Fi") : RuntimeException(message)

/** Boundary to the Windows connector. A real OkHttp/tus adapter replaces the fake in Steps 4 and 6-7. */
interface ReceiverAdapter {
    suspend fun upload(item: QueueItemEntity, onOffset: suspend (Long) -> Unit)
    suspend fun awaitDigest(item: QueueItemEntity): PcDigest
    suspend fun commit(item: QueueItemEntity, digest: PcDigest): CommitReceipt
}

/**
 * Deterministic in-memory connector for UI and state-machine tests.
 * - [corruptDigest] simulates a PC that stored different bytes.
 * - [offline] simulates an unreachable PC connector so items transition to WAITING_FOR_PC.
 * - [stepDelayMs] paces simulated cloud uploads in the UI (defaults to 0L for instant unit tests).
 */
class FakeReceiverAdapter(
    @Volatile var corruptDigest: Boolean = false,
    @Volatile var offline: Boolean = false,
    private val stepDelayMs: Long = 0L,
) : ReceiverAdapter {
    override suspend fun upload(item: QueueItemEntity, onOffset: suspend (Long) -> Unit) {
        if (offline) throw PcOfflineException()
        val total = item.sizeBytes.coerceAtLeast(1L)
        val start = item.offsetHint.coerceIn(0L, total)
        if (start >= total) {
            onOffset(total)
            return
        }
        val remaining = total - start
        val steps = if (stepDelayMs > 0L) 5 else 2
        for (i in 1..steps) {
            if (stepDelayMs > 0L) delay(stepDelayMs)
            if (offline) throw PcOfflineException()
            val next = if (i == steps) total else start + (remaining * i) / steps
            onOffset(next)
        }
    }

    override suspend fun awaitDigest(item: QueueItemEntity): PcDigest {
        if (stepDelayMs > 0L) delay((stepDelayMs * 1.4).toLong())
        if (offline) throw PcOfflineException()
        val src = item.sourceSha256 ?: error("source hash missing")
        val sha = if (corruptDigest) "0".repeat(64) else src
        return PcDigest("seal-${item.id}", item.sizeBytes, sha)
    }

    override suspend fun commit(item: QueueItemEntity, digest: PcDigest): CommitReceipt {
        if (stepDelayMs > 0L) delay(stepDelayMs)
        if (offline) throw PcOfflineException()
        return CommitReceipt("receipt-${item.commitKey}", digest.sha256, digest.byteLength, "Home PC")
    }
}

fun interface Clock { fun now(): Long }

/** Result of a cancel request; committing/verifying items cannot be cancelled locally. */
enum class CancelResult {
    CANCELLED,
    CHECKING_FINAL_RESULT,
    NOT_FOUND_OR_TERMINAL,
}

/**
 * Drives queue items through the durable cloud backup phase machine.
 * Success is recorded only after the PC digest and length match the phone's own source digest;
 * upload completion alone never counts.
 */
class BackupRepository(
    private val db: AppDatabase,
    private val receiver: ReceiverAdapter,
    private val clock: Clock = Clock { System.currentTimeMillis() },
) {
    val queue = db.queueDao().observeAll()
    val history = db.historyDao().observeAll()

    /** Returns the new row id, or -1 when this (target, media, version) is already queued. */
    suspend fun enqueue(item: QueueItemEntity): Long = db.queueDao().insert(item)

    suspend fun nextQueued(limit: Int): List<QueueItemEntity> = db.queueDao().nextQueued(limit)

    /** On cold start, mark interrupted mid-upload rows as paused so the user can see/resume cleanly. */
    suspend fun recoverAfterRestart() {
        db.queueDao().recoverInterruptedUploads(clock.now())
    }

    suspend fun process(id: Long) {
        val dao = db.queueDao()
        var item = dao.get(id) ?: return
        val initialPhase = Phase.valueOf(item.phase)
        if (initialPhase.terminal || initialPhase == Phase.PAUSED) return

        try {
            if (initialPhase == Phase.QUEUED || initialPhase == Phase.WAITING_FOR_PC || initialPhase == Phase.UPLOADING) {
                dao.setPhase(id, Phase.UPLOADING.name, reason = null, now = clock.now())
                item = dao.get(id) ?: return
                receiver.upload(item) { offset ->
                    val current = dao.get(id) ?: throw CancellationException("Removed")
                    if (Phase.valueOf(current.phase) != Phase.UPLOADING) {
                        throw CancellationException("Paused or cancelled")
                    }
                    dao.setOffset(id, offset, clock.now())
                }
            }

            // Re-check before entering verification in case user paused/cancelled right at 100%.
            item = dao.get(id) ?: return
            val beforeVerify = Phase.valueOf(item.phase)
            if (beforeVerify == Phase.PAUSED || beforeVerify.terminal) return

            if (beforeVerify != Phase.COMMITTING) {
                dao.setPhase(id, Phase.CHECKING_SAVED_FILE.name, reason = null, now = clock.now())
                item = dao.get(id) ?: return
            }
            val digest = receiver.awaitDigest(item)
            if (digest.sha256 != item.sourceSha256 || digest.byteLength != item.sizeBytes) {
                dao.setPhase(
                    id = id,
                    phase = Phase.FAILED.name,
                    reason = "Saved file checksum mismatch on PC — tap Retry",
                    now = clock.now(),
                )
                return // mismatch blocks commit
            }

            dao.setPhase(id, Phase.COMMITTING.name, reason = null, now = clock.now())
            val receipt = receiver.commit(item, digest)
            if (receipt.sha256 != item.sourceSha256 || receipt.byteLength != item.sizeBytes) {
                dao.setPhase(
                    id = id,
                    phase = Phase.FAILED.name,
                    reason = "Receipt verification mismatch — tap Retry",
                    now = clock.now(),
                )
                return
            }
            completeWithReceipt(item, receipt)
        } catch (e: PcOfflineException) {
            val current = dao.get(id) ?: return
            val phase = Phase.valueOf(current.phase)
            if (!phase.terminal && phase != Phase.PAUSED) {
                val msg = if (phase == Phase.COMMITTING || phase == Phase.CHECKING_SAVED_FILE) {
                    "Checking final result when PC reconnects"
                } else {
                    e.message ?: "Waiting for PC"
                }
                dao.setPhase(id, Phase.WAITING_FOR_PC.name, reason = msg, now = clock.now())
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val current = dao.get(id) ?: return
            if (!Phase.valueOf(current.phase).terminal) {
                dao.setPhase(
                    id = id,
                    phase = Phase.FAILED.name,
                    reason = e.message ?: "Transfer error — tap Retry",
                    now = clock.now(),
                )
            }
        }
    }

    /** Receipt, terminal state and history change together; replaying a receipt adds no second entry. */
    suspend fun completeWithReceipt(item: QueueItemEntity, receipt: CommitReceipt) {
        db.withTransaction {
            db.historyDao().insert(
                HistoryEntity(
                    receiptId = receipt.receiptId,
                    displayName = item.displayName,
                    sizeBytes = item.sizeBytes,
                    destinationLabel = receipt.destinationLabel,
                    outcome = Phase.SAVED.name,
                    completedAt = clock.now(),
                ),
            )
            db.queueDao().setPhase(item.id, Phase.SAVED.name, reason = null, now = clock.now())
        }
    }

    suspend fun pause(id: Long, reason: String = "Paused by user"): Boolean =
        db.queueDao().pauseIfAllowed(id, reason, clock.now()) > 0

    suspend fun pauseAll(reason: String = "Paused by user"): Int =
        db.queueDao().pauseAllAllowed(reason, clock.now())

    suspend fun resume(id: Long): Boolean =
        db.queueDao().resumeIfAllowed(id, clock.now()) > 0

    suspend fun resumeAll(): Int =
        db.queueDao().resumeAllPaused(clock.now())

    suspend fun retryAllFailed(): Int =
        db.queueDao().retryAllFailed(clock.now())

    /**
     * Cancels a queued, paused, waiting, failed, or mid-upload row.
     * Never cancels or removes a file once it is verifying or committing on the PC.
     */
    suspend fun cancel(id: Long): CancelResult {
        val current = db.queueDao().get(id) ?: return CancelResult.NOT_FOUND_OR_TERMINAL
        val phase = Phase.valueOf(current.phase)
        if (phase == Phase.CHECKING_SAVED_FILE || phase == Phase.COMMITTING) {
            db.queueDao().setPhase(
                id = id,
                phase = phase.name,
                reason = "Checking final result — already received by PC",
                now = clock.now(),
            )
            return CancelResult.CHECKING_FINAL_RESULT
        }
        if (phase.terminal) return CancelResult.NOT_FOUND_OR_TERMINAL
        return if (db.queueDao().deleteIfPending(id) > 0) {
            CancelResult.CANCELLED
        } else {
            CancelResult.NOT_FOUND_OR_TERMINAL
        }
    }
}
