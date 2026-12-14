package com.backup.mobile.data

import kotlinx.coroutines.delay

/** Result of the PC-side disk hash for one sealed version (digest endpoint, spec p. 13). */
data class PcDigest(val sealedVersion: String, val byteLength: Long, val sha256: String)

data class CommitReceipt(val receiptId: String, val sha256: String, val byteLength: Long, val destinationLabel: String)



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
