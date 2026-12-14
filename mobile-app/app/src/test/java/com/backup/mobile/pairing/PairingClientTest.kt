package com.backup.mobile.pairing

import java.time.Instant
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
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/** Runs the real pinned-TLS client against a stub "PC" over genuine TLS with a self-signed certificate. */
class PairingClientTest {
    private lateinit var server: MockWebServer
    private lateinit var pcCert: HeldCertificate
    private lateinit var pcFingerprint: String
    private val recorded = mutableListOf<RecordedRequest>()

    /** Behaviour knobs for the stub PC. */
    private var exchangeStatuses = ArrayDeque<Int>()
    private var requestStatus = 201
    private var healthStatus = 200
    private val exchangeCalls = AtomicInteger()
    private val token = "t".repeat(48)

    @Before
    fun setUp() {
        pcCert = HeldCertificate.Builder().commonName("stub-pc").addSubjectAlternativeName("127.0.0.1").build()
        pcFingerprint = PinnedTls.sha256Hex(pcCert.certificate.encoded)
        val tls = HandshakeCertificates.Builder().heldCertificate(pcCert).build()
        server = MockWebServer().apply {
            useHttps(tls.sslSocketFactory(), false)
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    synchronized(recorded) { recorded += request }
                    val path = request.path.orEmpty()
                    return when {
                        path == "/api/mobile/v2/pairing/request" -> {
                            if (requestStatus in 200..201) {
                                MockResponse().setResponseCode(requestStatus).setBody(
                                    """{"request_id":"req-1","exchange_secret":"${"s".repeat(24)}","expires_at":"${Instant.now().plusSeconds(60)}"}""",
                                )
                            } else MockResponse().setResponseCode(requestStatus)
                        }
                        path.endsWith("/exchange") -> {
                            exchangeCalls.incrementAndGet()
                            val status = exchangeStatuses.removeFirstOrNull() ?: 200
                            if (status == 200) {
                                MockResponse().setBody(
                                    """{"device_id":"dev-1","device_token":"$token","pc_name":"Home PC","destination_id":"dest-1"}""",
                                )
                            } else MockResponse().setResponseCode(status)
                        }
                        path == "/api/mobile/v2/health" -> MockResponse().setResponseCode(healthStatus)
                        else -> MockResponse().setResponseCode(404)
                    }
                }
            }
            start()
        }
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun qr(fp: String = pcFingerprint) = PairingQr("127.0.0.1", server.port, fp, "n".repeat(20))
    private fun client() = PairingClient(pollIntervalMs = 10L)

    private fun pairingKind(block: suspend () -> Unit): PairingFailure {
        try {
            runBlocking { block() }
        } catch (e: PairingException) {
            return e.kind
        }
        fail("expected PairingException")
        error("unreachable")
    }

    @Test
    fun pairsAfterPendingApproval() = runBlocking {
        exchangeStatuses.addAll(listOf(202, 202, 200))
        val c = client()
        val pending = c.requestPairing(qr(), "Pixel 9", "0.1.0")
        val device = c.awaitApproval(qr(), pending)

        assertEquals("dev-1", device.result.deviceId)
        assertEquals("Home PC", device.result.pcName)
        assertEquals(token, device.result.deviceToken)
        assertEquals(pcFingerprint, device.certSha256)
        assertEquals(3, exchangeCalls.get())

        val first = recorded.first()
        assertEquals("POST", first.method)
        assertTrue(first.body.readUtf8().let { it.contains("\"nonce\"") && it.contains("Pixel 9") })
        val exchange = recorded.first { it.path!!.endsWith("/exchange") }
        assertTrue(exchange.body.readUtf8().contains("\"exchange_secret\""))
    }

    @Test
    fun wrongCertificateFingerprintFailsBeforeAnyRequestIsServed() {
        val kind = pairingKind { client().requestPairing(qr(fp = "00".repeat(32)), "Pixel", "0.1.0") }
        assertEquals(PairingFailure.CERT_MISMATCH, kind)
        assertTrue("no HTTP request may reach a server with the wrong certificate", recorded.isEmpty())
    }

    @Test
    fun correctPinStillRequiresTheCertificateHostname() {
        val route = qr().copy(host = "127.0.0.1")
        val http = PinnedTls.client(pcFingerprint, route.host)
        // Exercise the production LAN hostname against a loopback-only certificate.
        val client = http.newBuilder().dns(object : okhttp3.Dns {
            override fun lookup(hostname: String) = listOf(java.net.InetAddress.getByName(route.host))
        }).build()
        val hostname = PinnedTls.authority("192.168.1.2")
        val request = okhttp3.Request.Builder().url("https://$hostname:${server.port}/health").build()
        try {
            client.newCall(request).execute().close()
            fail("The pin alone must not authorize a different hostname")
        } catch (_: javax.net.ssl.SSLPeerUnverifiedException) {
            assertTrue(recorded.isEmpty())
        }
    }

    @Test
    fun declinedOnPc() {
        exchangeStatuses.add(403)
        val kind = pairingKind {
            val c = client()
            c.awaitApproval(qr(), c.requestPairing(qr(), "Pixel", "0.1.0"))
        }
        assertEquals(PairingFailure.DENIED, kind)
    }

    @Test
    fun expiredCodeIsReported() {
        requestStatus = 410
        assertEquals(
            PairingFailure.CODE_EXPIRED,
            pairingKind { client().requestPairing(qr(), "Pixel", "0.1.0") },
        )
    }

    @Test
    fun unreachablePcIsReported() {
        val dead = PairingQr("127.0.0.1", 1, pcFingerprint, "n".repeat(20))
        assertEquals(
            PairingFailure.UNREACHABLE,
            pairingKind { client().requestPairing(dead, "Pixel", "0.1.0") },
        )
    }

    @Test
    fun malformedReplyIsRejected() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) =
                MockResponse().setResponseCode(201).setBody("""{"request_id":"r","unexpected":true}""")
        }
        assertEquals(
            PairingFailure.BAD_RESPONSE,
            pairingKind { client().requestPairing(qr(), "Pixel", "0.1.0") },
        )
    }

    @Test
    fun healthCheckStates() = runBlocking {
        val c = client()
        assertEquals(Reachability.REACHABLE, c.checkReachable("127.0.0.1", server.port, pcFingerprint, token))
        val auth = recorded.last().getHeader("Authorization")
        assertEquals("Bearer $token", auth)

        healthStatus = 401
        assertEquals(Reachability.REVOKED_BY_PC, c.checkReachable("127.0.0.1", server.port, pcFingerprint, token))

        assertEquals(
            Reachability.CERT_CHANGED,
            c.checkReachable("127.0.0.1", server.port, "11".repeat(32), token),
        )
        assertEquals(Reachability.UNREACHABLE, c.checkReachable("127.0.0.1", 1, pcFingerprint, token))
    }

    @Test
    fun localNetworkPermissionErrorIsDistinctFromGenericUnreachable() {
        val lanBlockedServer = MockWebServer().apply { start() }
        try {
            // Simulate EPERM socket failure message translation in PairingClient.
            val client = PairingClient(pollIntervalMs = 10L)
            val method = PairingClient::class.java.getDeclaredMethod("translate", java.io.IOException::class.java)
            method.isAccessible = true
            val translated = method.invoke(client, java.net.SocketException("sendto failed: EPERM (Operation not permitted)")) as PairingException
            assertEquals(PairingFailure.UNREACHABLE, translated.kind)
            assertTrue(translated.message!!.contains("Local network access", ignoreCase = true))

            val generic = method.invoke(client, java.net.ConnectException("Connection refused")) as PairingException
            assertEquals(PairingFailure.UNREACHABLE, generic.kind)
            assertTrue(generic.message!!.contains("Cannot reach the PC", ignoreCase = true))
        } finally {
            lanBlockedServer.shutdown()
        }
    }
}
