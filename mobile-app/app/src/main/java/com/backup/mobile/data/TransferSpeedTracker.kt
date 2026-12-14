package com.backup.mobile.data

import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class TransferSpeedSnapshot(
    val totalBytesPerSec: Long = 0L,
    val byItemBytesPerSec: Map<Long, Long> = emptyMap(),
)

/**
 * In-memory rolling throughput tracker for active uploads. Never touches Room on chunk writes.
 */
object TransferSpeedTracker {
    private const val WINDOW_MS = 2_000L
    private const val MIN_SPAN_MS = 250L
    private const val EMIT_INTERVAL_MS = 350L

    private data class Sample(val atMs: Long, val bytes: Long)

    private val lock = Any()
    private val samples = ConcurrentHashMap<Long, ArrayDeque<Sample>>()
    private var lastEmitMs = 0L

    private val _snapshot = MutableStateFlow(TransferSpeedSnapshot())
    val snapshot: StateFlow<TransferSpeedSnapshot> = _snapshot.asStateFlow()

    fun record(itemId: Long, bytes: Long, nowMs: Long = System.nanoTime() / 1_000_000L) {
        if (bytes <= 0L) return
        synchronized(lock) {
            val deque = samples.getOrPut(itemId) { ArrayDeque() }
            deque.addLast(Sample(nowMs, bytes))
            pruneLocked(nowMs)
            if (nowMs - lastEmitMs >= EMIT_INTERVAL_MS) {
                lastEmitMs = nowMs
                _snapshot.value = computeSnapshotLocked(nowMs)
            }
        }
    }

    fun clear(itemId: Long, nowMs: Long = System.nanoTime() / 1_000_000L) {
        synchronized(lock) {
            if (samples.remove(itemId) != null) {
                pruneLocked(nowMs)
                lastEmitMs = nowMs
                _snapshot.value = computeSnapshotLocked(nowMs)
            }
        }
    }

    fun clearAll() {
        synchronized(lock) {
            samples.clear()
            lastEmitMs = 0L
            _snapshot.value = TransferSpeedSnapshot()
        }
    }

    private fun pruneLocked(nowMs: Long) {
        val cutoff = nowMs - WINDOW_MS
        val it = samples.entries.iterator()
        while (it.hasNext()) {
            val deque = it.next().value
            while (deque.isNotEmpty() && deque.first().atMs < cutoff) {
                deque.removeFirst()
            }
            if (deque.isEmpty()) it.remove()
        }
    }

    private fun computeSnapshotLocked(nowMs: Long): TransferSpeedSnapshot {
        if (samples.isEmpty()) return TransferSpeedSnapshot()
        val rates = HashMap<Long, Long>(samples.size)
        var total = 0L
        for ((id, deque) in samples) {
            if (deque.isEmpty()) continue
            var sum = 0L
            for (s in deque) sum += s.bytes
            val spanMs = (nowMs - deque.first().atMs).coerceAtLeast(MIN_SPAN_MS)
            val bps = (sum * 1_000L) / spanMs
            if (bps > 0L) {
                rates[id] = bps
                total += bps
            }
        }
        return TransferSpeedSnapshot(totalBytesPerSec = total, byItemBytesPerSec = rates)
    }
}
