package com.backup.mobile.pairing

import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.backup.mobile.data.AppDatabase
import java.time.Instant
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class PairingDiscoveryIntegrationTest {
    private class MemoryTokenStore : TokenStore {
        private val tokens = mutableMapOf<String, String>()
        override fun save(deviceId: String, token: String) {
            tokens[deviceId] = token
        }

        override fun load(deviceId: String): String? = tokens[deviceId]
        override fun delete(deviceId: String) {
            tokens.remove(deviceId)
        }
    }

    private fun heldServer(
        cert: HeldCertificate,
        token: String,
    ): MockWebServer {
        val tls = HandshakeCertificates.Builder().heldCertificate(cert).build()
        return MockWebServer().apply {
            useHttps(tls.sslSocketFactory(), false)
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val path = request.path.orEmpty()
                    return when {
                        path == "/api/mobile/v2/pairing/request" -> MockResponse().setResponseCode(201).setBody(
                            """{"request_id":"req-1","exchange_secret":"${"s".repeat(24)}","expires_at":"${Instant.now().plusSeconds(60)}"}""",
                        )
                        path.endsWith("/exchange") -> MockResponse().setResponseCode(200).setBody(
                            """{"device_id":"dev-1","device_token":"$token","pc_name":"Home PC","destination_id":"dest-1"}""",
                        )
                        path == "/api/mobile/v2/health" -> MockResponse().setResponseCode(200)
                        else -> MockResponse().setResponseCode(404)
                    }
                }
            }
            start()
        }
    }

    @Test
    fun android17DiscoveryFallbackReassignedQrIpBlockedMdnsAndDhcpReconnect() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        // Exercise Android NsdManager on Android 17 emulator when no matching mDNS responder exists.
        assertNull(PcDiscovery(context).find("00".repeat(32)))

        val token = "t".repeat(48)
        val realCert = HeldCertificate.Builder().commonName("pc").addSubjectAlternativeName("127.0.0.1").build()
        val otherCert = HeldCertificate.Builder().commonName("other").addSubjectAlternativeName("127.0.0.1").build()
        val realPin = PinnedTls.sha256Hex(realCert.certificate.encoded)

        val realServer = heldServer(realCert, token)
        val hijackedIpServer = heldServer(otherCert, token)
        val dbName = "discovery-test-${System.nanoTime()}.db"
        val db = Room.databaseBuilder(context, AppDatabase::class.java, dbName).build()
        try {
            val tokens = MemoryTokenStore()
            val client = PairingClient(pollIntervalMs = 10L)

            // 1. Blocked mDNS with reassigned QR IP must fail with CERT_MISMATCH without weakening TLS.
            val blockedRepo = PairingRepository(db, tokens, client, LanDiscovery { null })
            val hijackedQr = PairingQr("127.0.0.1", hijackedIpServer.port, realPin, "n".repeat(20))
            try {
                blockedRepo.pair(hijackedQr, "Android 17", "0.2.0") {}
                fail("Expected CERT_MISMATCH when QR IP belongs to another host and mDNS is blocked")
            } catch (e: PairingException) {
                assertEquals(PairingFailure.CERT_MISMATCH, e.kind)
            }

            // 2. Reassigned QR IP with discovery recovers via pinned TLS and persists real port.
            val rediscoveringRepo = PairingRepository(db, tokens, client, LanDiscovery { "127.0.0.1" to realServer.port })
            val paired = rediscoveringRepo.pair(hijackedQr, "Android 17", "0.2.0") {}
            assertEquals(realServer.port, paired.port)
            assertEquals(realPin, paired.certSha256)

            // 3. Simulated DHCP/port reassignment on saved PC triggers rediscovery and updates paired_pc.
            db.pairedPcDao().upsert(paired.copy(port = hijackedIpServer.port))
            assertEquals(Reachability.CERT_CHANGED, blockedRepo.checkConnection())
            assertEquals(Reachability.REACHABLE, rediscoveringRepo.checkConnection())
            val updated = db.pairedPcDao().current()!!
            assertEquals(realServer.port, updated.port)
            assertTrue((updated.lastSeenAt ?: 0L) > 0L)

            // 4. Discovery pointing at a wrong-cert host must stay rejected and not update paired_pc.
            db.pairedPcDao().upsert(paired.copy(port = 1))
            val wrongDiscoveryRepo = PairingRepository(db, tokens, client, LanDiscovery { "127.0.0.1" to hijackedIpServer.port })
            assertEquals(Reachability.CERT_CHANGED, wrongDiscoveryRepo.checkConnection())
            assertEquals(1, db.pairedPcDao().current()!!.port)
        } finally {
            realServer.shutdown()
            hijackedIpServer.shutdown()
            db.close()
            context.deleteDatabase(dbName)
        }
    }
}
