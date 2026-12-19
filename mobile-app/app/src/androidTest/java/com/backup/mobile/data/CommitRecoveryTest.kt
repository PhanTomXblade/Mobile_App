package com.backup.mobile.data

import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.backup.mobile.domain.Phase
import com.backup.mobile.pairing.PinnedTls
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CommitRecoveryTest {
    @Test
    fun lostCommitReplyRecoversOneReceiptFromOriginalOperation() = runBlocking {
        withCommit { repo, db, client, source, item ->
            server.enqueue(MockResponse().setResponseCode(204))
            server.enqueue(
                MockResponse().setResponseCode(201).setBody(receiptBody)
                    .setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY),
            )
            assertFalse(repo.process(item, client, source))
            val pending = requireNotNull(db.queueDao().get(item.id))
            assertEquals(Phase.COMMITTING.name, pending.phase)
            assertEquals(item.commitKey, pending.commitKey)
            assertTrue(repo.history.first().isEmpty())

            server.enqueue(MockResponse().setResponseCode(200).setBody(receiptBody))
            assertTrue(repo.process(pending, client, source))
            val saved = requireNotNull(db.queueDao().get(item.id))
            assertEquals(Phase.SAVED.name, saved.phase)
            assertEquals("receipt-1", saved.receiptId)
            assertEquals("receipt-1", repo.history.first().single().receiptId)
            assertEquals(3, server.requestCount)
            assertEquals(operationPath, server.takeRequest().path)
            val commit = server.takeRequest()
            assertEquals("POST", commit.method)
            assertEquals(item.commitKey, commit.getHeader("Idempotency-Key"))
            assertEquals(operationPath, server.takeRequest().path)
        }
    }

    @Test
    fun expiredOperationFailsAndRetryUsesNewKeys() = runBlocking {
        withCommit { repo, db, client, source, item ->
            server.enqueue(MockResponse().setResponseCode(422))
            assertTrue(repo.process(item, client, source))
            val failed = requireNotNull(db.queueDao().get(item.id))
            assertEquals(Phase.FAILED.name, failed.phase)
            assertTrue(failed.blockReason.orEmpty().contains("start a new upload"))
            assertNotEquals(item.commitKey, failed.commitKey)
            assertEquals(failed.commitKey, failed.createKey)
            assertNull(failed.uploadId)
            assertTrue(repo.history.first().isEmpty())
            assertEquals(1, server.requestCount)

            assertEquals(1, repo.retryAllFailed(item.targetId))
            val queued = requireNotNull(db.queueDao().get(item.id))
            assertEquals(Phase.QUEUED.name, queued.phase)
            assertEquals(failed.commitKey, queued.commitKey)
        }
    }

    @Test
    fun staleCommitWithoutPublicationNeedsAttentionAndKeepsKeys() = runBlocking {
        withCommit { repo, db, client, source, item ->
            server.enqueue(MockResponse().setResponseCode(204))
            server.enqueue(MockResponse().setResponseCode(412))
            server.enqueue(MockResponse().setResponseCode(204))
            assertTrue(repo.process(item, client, source))
            val failed = requireNotNull(db.queueDao().get(item.id))
            assertEquals(Phase.FAILED.name, failed.phase)
            assertTrue(failed.blockReason.orEmpty().contains("Check the destination"))
            assertEquals(item.commitKey, failed.commitKey)
            assertEquals(item.uploadId, failed.uploadId)
            assertTrue(repo.history.first().isEmpty())
            assertEquals(3, server.requestCount)
        }
    }

    private lateinit var server: MockWebServer
    private val sha = "a".repeat(64)
    private val operationPath = "/api/mobile/v2/operations/op-1?destination_id=dest-1"
    private val receiptBody = """
        {"receipt_id":"receipt-1","device_id":"dev-1","destination_id":"dest-1",
        "operation_id":"op-1","upload_id":"upload-1","sealed_version":"seal-1",
        "file_version":"file-1","sha256":"$sha","byte_length":4,"verification_method":"pc_sha256_v1",
        "relative_path":"Camera/photo.jpg","published_at":"2026-12-15T00:00:00Z","state":"COMMITTED"}
    """.trimIndent()

    private suspend fun withCommit(
        test: suspend (BackupRepository, AppDatabase, ConnectorClient, MediaStoreGallerySource, QueueItemEntity) -> Unit,
    ) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val cert = HeldCertificate.Builder().addSubjectAlternativeName("127.0.0.1").build()
        val tls = HandshakeCertificates.Builder().heldCertificate(cert).build()
        val stub = MockWebServer()
        server = stub
        stub.useHttps(tls.sslSocketFactory(), false)
        stub.start()
        try {
            val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
            try {
                val pc = PairedPcEntity(
                    deviceId = "dev-1", pcName = "Test PC", host = "127.0.0.1", port = stub.port,
                    certSha256 = PinnedTls.sha256Hex(cert.certificate.encoded), destinationId = "dest-1", pairedAt = 1L,
                )
                db.pairedPcDao().upsert(pc)
                val item = QueueItemEntity(
                    targetId = pc.targetId, mediaId = "media:1", sourceVersion = "v1", displayName = "photo.jpg",
                    sizeBytes = 4, phase = Phase.COMMITTING.name, sourceSha256 = sha,
                    createKey = "op-1", commitKey = "op-1", uploadId = "upload-1", sealedVersion = "seal-1",
                    offsetHint = 4, updatedAt = 1L,
                )
                val id = db.queueDao().insert(item)
                test(
                    BackupRepository(db), db, ConnectorClient(pc, "t".repeat(43)),
                    MediaStoreGallerySource(context), item.copy(id = id),
                )
            } finally {
                db.close()
            }
        } finally {
            stub.shutdown()
        }
    }
}

