package com.backup.mobile.data

import com.backup.mobile.domain.Phase
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class FakeReceiverAdapterTest {
    private fun item(offset: Long = 0L, size: Long = 1000L) = QueueItemEntity(
        id = 7L,
        targetId = "pc-1",
        mediaId = "media:7",
        sourceVersion = "1000-1",
        displayName = "IMG_0007.jpg",
        sizeBytes = size,
        phase = Phase.UPLOADING.name,
        sourceSha256 = "f".repeat(64),
        createKey = "create-7",
        commitKey = "commit-7",
        offsetHint = offset,
        updatedAt = 1L,
    )

    @Test
    fun uploadResumesFromExistingOffset() = runTest {
        val adapter = FakeReceiverAdapter(stepDelayMs = 0L)
        val reported = mutableListOf<Long>()
        adapter.upload(item(offset = 600L, size = 1000L)) { reported += it }
        assertTrue(reported.all { it > 600L })
        assertEquals(1000L, reported.last())
    }

    @Test
    fun offlineThrowsPcOfflineException() = runTest {
        val adapter = FakeReceiverAdapter(offline = true, stepDelayMs = 0L)
        try {
            adapter.upload(item()) {}
            fail("Expected PcOfflineException")
        } catch (_: PcOfflineException) {
            // expected
        }
    }

    @Test
    fun corruptDigestProducesMismatch() = runTest {
        val adapter = FakeReceiverAdapter(corruptDigest = true, stepDelayMs = 0L)
        val row = item()
        val digest = adapter.awaitDigest(row)
        assertNotEquals(row.sourceSha256, digest.sha256)
    }
}
