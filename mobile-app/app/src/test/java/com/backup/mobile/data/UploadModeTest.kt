package com.backup.mobile.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class UploadModeTest {
    private fun queue(count: Int) = (1L..count.toLong()).map { id ->
        QueueItemEntity(id, "pc", "photo$id", "v1", "$id.jpg", 123, "QUEUED",
            createKey = "create$id", commitKey = "commit$id", updatedAt = 0)
    }.toMutableList()

    @Test fun defaultsAndPowerPolicy() {
        assertEquals(UploadMode.BALANCED, UploadMode.stored(null))
        assertEquals(UploadMode.BALANCED, UploadMode.stored("unknown"))
        assertEquals(listOf(1, 2, 4, 6), UploadMode.entries.mapNotNull { it.slots })
        assertEquals(1, adaptiveSlots(true, true, true))
        assertEquals(2, adaptiveSlots(false, true, false))
        assertEquals(4, adaptiveSlots(false, false, true))
        assertEquals(6, adaptiveSlots(false, true, true))
    }

    @Test fun refillsBeforeSlowFileFinishesAndHonorsLiveChanges() = runTest {
        val rows = queue(10)
        val gates = rows.associate { it.id to CompletableDeferred<Unit>() }
        val started = mutableListOf<Long>()
        var slots = 2
        val job = async {
            drainUploads({ slots }, { rows.take(it) }) { row ->
                started.add(row.id)
                gates.getValue(row.id).await()
                rows.remove(row)
                true
            }
        }
        runCurrent()
        assertEquals(listOf(1L, 2L), started)
        gates.getValue(2).complete(Unit)
        runCurrent()
        assertEquals(listOf(1L, 2L, 3L), started)
        slots = 6
        advanceTimeBy(3001)
        assertEquals((1L..7L).toList(), started)
        slots = 1
        for (id in 3L..7L) gates.getValue(id).complete(Unit)
        runCurrent()
        assertEquals(7, started.size)
        gates.getValue(1).complete(Unit)
        runCurrent()
        assertEquals(8, started.size)
        gates.values.forEach { it.complete(Unit) }
        assertTrue(job.await())
        assertEquals((1L..10L).toList(), started)
    }

    @Test fun offlineStopsNewStartsAndDrainsOtherFiles() = runTest {
        val rows = queue(5)
        val started = mutableListOf<Long>()
        val gate = CompletableDeferred<Unit>()
        val job = async {
            drainUploads({ 2 }, { rows.take(it) }) {
                started.add(it.id)
                if (it.id == 1L) false else { gate.await(); true }
            }
        }
        runCurrent()
        assertFalse(job.isCompleted)
        gate.complete(Unit)
        assertFalse(job.await())
        assertEquals(listOf(1L, 2L), started)
    }

    @Test fun offlinePcDoesNotBlockOtherDestination() = runTest {
        val rows = queue(8).map { it.copy(targetId = if (it.id <= 4) "offline" else "online") }.toMutableList()
        val seen = mutableListOf<Long>()
        val retry = drainDestinations(
            targets = listOf("offline", "online"), limit = { 2 },
            next = { target, n -> rows.filter { it.targetId == target }.take(n) },
        ) { row ->
            seen.add(row.id)
            if (row.targetId == "offline") false else rows.remove(row)
        }
        assertEquals(setOf("offline"), retry)
        assertEquals(listOf(1L, 5L, 6L, 7L, 8L), seen)
        assertEquals(4, rows.size)
    }

    @Test fun singleSlotAlternatesBetweenTwoPCs() = runTest {
        val rows = queue(6).map { it.copy(targetId = if (it.id <= 3) "A" else "B") }.toMutableList()
        val seen = mutableListOf<Long>()
        drainDestinations(listOf("A", "B"), { 1 }, { target, n -> rows.filter { it.targetId == target }.take(n) }) {
            seen.add(it.id)
            rows.remove(it)
        }
        assertEquals(listOf(1L, 4L, 2L, 5L, 3L, 6L), seen)
    }

    @Test fun cancellingWorkerReleasesEverySlot() = runTest {
        val rows = queue(9)
        var running = 0
        val job = async {
            drainUploads({ 4 }, { rows.take(it) }) {
                running++
                try { kotlinx.coroutines.awaitCancellation() } finally { running-- }
            }
        }
        runCurrent()
        assertEquals(4, running)
        job.cancelAndJoin()
        assertEquals(0, running)
    }
}
