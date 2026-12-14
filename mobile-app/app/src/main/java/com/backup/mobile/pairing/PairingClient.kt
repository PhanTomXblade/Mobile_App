package com.backup.mobile.pairing

import com.backup.mobile.wire.PairingExchangeRequest
import com.backup.mobile.wire.PairingExchangeResult
import com.backup.mobile.wire.PairingRequest
import com.backup.mobile.wire.PairingRequestResponse
import com.backup.mobile.wire.WireJson
import java.io.IOException
import java.security.cert.CertificateException
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

enum class PairingFailure {
    /** The PC presented a certificate other than the one in the QR code / pinned at pairing time. */
    CERT_MISMATCH,
    UNREACHABLE,
    CODE_EXPIRED,
    DENIED,
    TOO_MANY_ATTEMPTS,
    SERVER_ERROR,
    BAD_RESPONSE,
}

class PairingException(val kind: PairingFailure, message: String, cause: Throwable? = null) :
    Exception(message, cause)

enum class Reachability { REACHABLE, UNREACHABLE, CERT_CHANGED, REVOKED_BY_PC }

/** Everything learned from a successful pairing. The token is secret: store it only in the TokenVault. */
data class PairedDevice(
    val result: PairingExchangeResult,
    val host: String,
    val port: Int,
    val certSha256: String,
)

/**
 * HTTPS client for /api/mobile/v2 pairing and connection checks. Every call goes through a client pinned to
 * one certificate fingerprint. Nothing here logs request or response bodies (they contain secrets).
 */
class PairingClient(
    private val now: () -> Instant = { Instant.now() },
    private val pollIntervalMs: Long = 1_500L,
) {
    private val jsonType = "application/json".toMediaType()

    /** Step A: present the QR nonce; the PC shows an approval prompt for [deviceName]. */
    suspend fun requestPairing(qr: PairingQr, deviceName: String, clientVersion: String): PairingRequestResponse {
        val body = WireJson.json.encodeToString(
            PairingRequest.serializer(),
            PairingRequest(qr.nonce, deviceName.take(64), clientVersion.take(32)),
        )
        val req = Request.Builder()
            .url(url(qr.host, qr.port, "/api/mobile/v2/pairing/request"))
            .post(body.toRequestBody(jsonType))
            .build()
        return call(PinnedTls.client(qr.fingerprint, qr.host), req) { code, text ->
            when (code) {
                200, 201 -> decode { WireJson.json.decodeFromString(PairingRequestResponse.serializer(), text) }
                404, 410 -> throw PairingException(PairingFailure.CODE_EXPIRED, "This pairing code has expired. Show a new QR code on the PC.")
                429 -> throw PairingException(PairingFailure.TOO_MANY_ATTEMPTS, "Too many attempts. Wait a minute and try again.")
                else -> throw PairingException(PairingFailure.SERVER_ERROR, "The PC refused the pairing request (HTTP $code).")
            }
        }
    }

    /** Step B: wait until the person at the PC approves, then trade the exchange secret for a device token. */
    suspend fun awaitApproval(qr: PairingQr, pending: PairingRequestResponse): PairedDevice {
        val deadline = Instant.parse(pending.expiresAt)
        val client = PinnedTls.client(qr.fingerprint, qr.host)
        val body = WireJson.json.encodeToString(
            PairingExchangeRequest.serializer(),
            PairingExchangeRequest(pending.requestId, pending.exchangeSecret),
        )
        val path = "/api/mobile/v2/pairing/exchange"
        while (true) {
            if (!now().isBefore(deadline)) {
                throw PairingException(PairingFailure.CODE_EXPIRED, "Approval timed out. Start pairing again.")
            }
            val req = Request.Builder().url(url(qr.host, qr.port, path)).post(body.toRequestBody(jsonType)).build()
            val done: PairingExchangeResult? = call(client, req) { code, text ->
                when (code) {
                    200 -> decode { WireJson.json.decodeFromString(PairingExchangeResult.serializer(), text) }
                    202 -> null
                    403 -> throw PairingException(PairingFailure.DENIED, "Pairing was declined on the PC.")
                    404, 410 -> throw PairingException(PairingFailure.CODE_EXPIRED, "This pairing request has expired.")
                    429 -> throw PairingException(PairingFailure.TOO_MANY_ATTEMPTS, "Too many attempts. Wait a minute and try again.")
                    else -> throw PairingException(PairingFailure.SERVER_ERROR, "The PC returned an error (HTTP $code).")
                }
            }
            if (done != null) return PairedDevice(done, qr.host, qr.port, qr.fingerprint)
            delay(pollIntervalMs)
        }
    }

    /** Authenticated health probe used by Settings and (later) by queue workers before starting an upload. */
    suspend fun checkReachable(host: String, port: Int, pinHex: String, token: String): Reachability {
        val req = Request.Builder()
            .url(url(host, port, "/api/mobile/v2/health"))
            .header("Authorization", "Bearer $token")
            .get()
            .build()
        return try {
            call(PinnedTls.client(pinHex, host), req) { code, _ ->
                when (code) {
                    200 -> Reachability.REACHABLE
                    401, 403 -> Reachability.REVOKED_BY_PC
                    else -> Reachability.UNREACHABLE
                }
            }
        } catch (e: PairingException) {
            when (e.kind) {
                PairingFailure.CERT_MISMATCH -> Reachability.CERT_CHANGED
                else -> Reachability.UNREACHABLE
            }
        }
    }

    private fun url(host: String, port: Int, path: String) = "https://${PinnedTls.authority(host)}:$port$path"

    private inline fun <T> decode(block: () -> T): T = try {
        block()
    } catch (e: IllegalArgumentException) { // SerializationException extends this
        throw PairingException(PairingFailure.BAD_RESPONSE, "The PC sent an unexpected reply.", e)
    }

    private suspend fun <T> call(client: OkHttpClient, req: Request, handle: (Int, String) -> T): T {
        val (code, text) = try {
            withContext(Dispatchers.IO) {
                runInterruptible {
                    client.newCall(req).execute().use { resp: Response ->
                        resp.code to readCapped(resp)
                    }
                }
            }
        } catch (e: SecurityException) {
            throw PairingException(
                PairingFailure.UNREACHABLE,
                "Local network access was denied. Allow local network access for Backup in Android settings.",
                e,
            )
        } catch (e: IOException) {
            throw translate(e)
        }
        return handle(code, text)
    }

    private fun readCapped(resp: Response): String {
        val body = resp.body ?: return ""
        val source = body.source()
        source.request(MAX_BODY_BYTES + 1)
        if (source.buffer.size > MAX_BODY_BYTES) {
            throw PairingException(PairingFailure.BAD_RESPONSE, "The PC sent an oversized reply.")
        }
        return source.buffer.readUtf8()
    }

    private fun translate(e: IOException): PairingException {
        var t: Throwable? = e
        while (t != null) {
            if (t is CertificateException || t is javax.net.ssl.SSLPeerUnverifiedException) {
                return PairingException(
                    PairingFailure.CERT_MISMATCH,
                    "This is not the PC you scanned. Its security certificate does not match.",
                    e,
                )
            }
            val msg = t.message.orEmpty()
            if (msg.contains("EPERM", ignoreCase = true) ||
                msg.contains("EACCES", ignoreCase = true) ||
                msg.contains("Operation not permitted", ignoreCase = true)
            ) {
                return PairingException(
                    PairingFailure.UNREACHABLE,
                    "Local network access was blocked. Allow local network access for Backup in Android settings.",
                    e,
                )
            }
            t = t.cause
        }
        return PairingException(
            PairingFailure.UNREACHABLE,
            "Cannot reach the PC. Check that both devices are on the same Wi-Fi.",
            e,
        )
    }

    private companion object {
        const val MAX_BODY_BYTES = 64L * 1024
    }
}
