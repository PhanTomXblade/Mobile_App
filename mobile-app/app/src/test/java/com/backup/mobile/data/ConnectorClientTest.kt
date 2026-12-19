package com.backup.mobile.data

import com.backup.mobile.domain.Phase
import com.backup.mobile.pairing.PinnedTls
import java.io.ByteArrayInputStream
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test

class ConnectorClientTest {
    private lateinit var server: MockWebServer
    private lateinit var fingerprint: String

    @Before
    fun setUp() {
        val cert = HeldCertificate.Builder().commonName("stub-pc").addSubjectAlternativeName("127.0.0.1").build()
        fingerprint = PinnedTls.sha256Hex(cert.certificate.encoded)
        val tls = HandshakeCertificates.Builder().heldCertificate(cert).build()
        server = MockWebServer().apply {
            useHttps(tls.sslSocketFactory(), false)
        }
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun uploadSendsChunkChecksumRecoversFrom460AndComputesSinglePassSha256() = runBlocking {
        // 3 MiB payload -> 2 chunks (2 MiB + 1 MiB)
        val payload = ByteArray(3 * 1024 * 1024) { (it * 31).toByte() }
        val expectedFullSha = MessageDigest.getInstance("SHA-256").digest(payload)
            .joinToString("") { "%02x".format(it) }
        val received = ByteArray(payload.size)
        var serverOffset = 0L
        val chunk2Attempts = AtomicInteger(0)
        val checksumHeaders = mutableListOf<String>()
        val patchOffsets = mutableListOf<Long>()

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    request.method == "HEAD" && path == "/tus/mobile/v2/files/up-1" -> {
                        MockResponse()
                            .setResponseCode(200)
                            .setHeader("Upload-Length", payload.size.toString())
                            .setHeader("Upload-Offset", serverOffset.toString())
                    }
                    request.method == "PATCH" && path == "/tus/mobile/v2/files/up-1" -> {
                        val offset = request.getHeader("Upload-Offset")!!.toLong()
                        val checksum = request.getHeader("Upload-Checksum")
                        assertNotNull(checksum)
                        checksumHeaders += checksum!!
                        patchOffsets += offset
                        val bytes = request.body.readByteArray()
                        val expectedHeader = "sha256 " + Base64.getEncoder()
                            .encodeToString(MessageDigest.getInstance("SHA-256").digest(bytes))
                        assertEquals(expectedHeader, checksum)

                        // Simulate corrupted 2nd chunk on first try -> 460
                        if (offset == 2L * 1024 * 1024 && chunk2Attempts.incrementAndGet() == 1) {
                            MockResponse().setResponseCode(460)
                        } else {
                            System.arraycopy(bytes, 0, received, offset.toInt(), bytes.size)
                            serverOffset = offset + bytes.size
                            MockResponse()
                                .setResponseCode(204)
                                .setHeader("Upload-Offset", serverOffset.toString())
                        }
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()

        val pc = PairedPcEntity(
            deviceId = "dev-1",
            pcName = "Test PC",
            host = "127.0.0.1",
            port = server.port,
            certSha256 = fingerprint,
            destinationId = "dest-1",
            pairedAt = 1L,
        )
        val item = QueueItemEntity(
            id = 42L,
            targetId = pc.targetId,
            mediaId = "media:42",
            sourceVersion = "v1",
            displayName = "big.bin",
            sizeBytes = payload.size.toLong(),
            phase = Phase.UPLOADING.name,
            sourceSha256 = null,
            createKey = "op-42",
            commitKey = "op-42",
            uploadId = "up-1",
            offsetHint = 0L,
            updatedAt = 1L,
        )
        val client = ConnectorClient(pc, "t".repeat(43))
        val streamedSha = client.upload(item, { off ->
            ByteArrayInputStream(payload, off.toInt(), payload.size - off.toInt())
        }) {}

        assertEquals(payload.size.toLong(), serverOffset)
        assertEquals(listOf(0L, 2L * 1024 * 1024, 2L * 1024 * 1024), patchOffsets)
        assertEquals(3, checksumHeaders.size)
        // After 460 fallback re-resumes at offset 2 MiB, single-pass full hash is safely skipped (null)
        // so BackupRepository falls back to computeSha256; verify normal 0-offset pass returns exact hash.
        assertEquals(null, streamedSha)

        // Now verify clean 0-offset pass returns exact single-pass SHA-256
        serverOffset = 0L
        chunk2Attempts.set(10)
        val cleanSha = client.upload(item, { off ->
            ByteArrayInputStream(payload, off.toInt(), payload.size - off.toInt())
        }) {}
        assertEquals(expectedFullSha, cleanSha)
    }
}
