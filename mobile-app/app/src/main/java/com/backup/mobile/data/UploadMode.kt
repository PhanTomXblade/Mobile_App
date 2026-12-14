package com.backup.mobile.data

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select

enum class UploadMode(val label: String, val slots: Int?) {
    BATTERY_SAVER("Battery saver", 1),
    BALANCED("Balanced", 2),
    FAST("Fast", 4),
    HIGH_PERFORMANCE("High performance", 6),
    ADAPTIVE("Adaptive", null);

    companion object {
        fun stored(name: String?) = entries.find { it.name == name } ?: BALANCED
    }
}

internal fun adaptiveSlots(
    constrained: Boolean,
    charging: Boolean,
    unmeteredWifi: Boolean,
): Int = when {
    constrained -> 1
    !unmeteredWifi -> 2
    charging -> 6
    else -> 4
}

// Share one phone-wide budget across PCs. Rotate the starting target even
// when battery saver permits just one transfer, and park only a failed PC.
internal suspend fun drainDestinations(
    targets: List<String>,
    limit: () -> Int,
    next: suspend (String, Int) -> List<QueueItemEntity>,
    process: suspend (QueueItemEntity) -> Boolean,
): Set<String> {
    val failed = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    var cursor = 0
    drainUploads(limit, next = { capacity ->
        val queues = targets.indices.map { targets[(cursor + it) % targets.size] }
            .filterNot { it in failed }.map { next(it, capacity) }
        if (targets.isNotEmpty()) cursor = (cursor + 1) % targets.size
        (0 until capacity).flatMap { index -> queues.mapNotNull { it.getOrNull(index) } }
    }) { row ->
        if (!process(row)) failed.add(row.targetId)
        true
    }
    return failed
}

// Only this coordinator owns the active IDs. Room also returns resumable rows
// already being processed, so query past them and never start a second copy.
@OptIn(ExperimentalCoroutinesApi::class)
internal suspend fun drainUploads(
    limit: () -> Int,
    next: suspend (Int) -> List<QueueItemEntity>,
    process: suspend (QueueItemEntity) -> Boolean,
): Boolean = coroutineScope {
    val active = mutableMapOf<Long, Deferred<Boolean>>()
    var retry = false
    while (true) {
        val capacity = limit().coerceIn(1, 6)
        if (!retry && active.size < capacity) {
            for (item in next(capacity)) {
                if (active.size >= capacity) break
                if (item.id !in active) active[item.id] = async { process(item) }
            }
        }
        if (active.isEmpty()) break
        // Recheck preferences during long transfers, even if no file finishes.
        val result = select<Pair<Long, Boolean>?> {
            active.forEach { (id, task) -> task.onAwait { id to it } }
            if (!retry) onTimeout(3_000L) { null }
        } ?: continue
        active.remove(result.first)
        if (!result.second) retry = true
    }
    !retry
}
