package com.backup.mobile.pairing

import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager
import okhttp3.OkHttpClient
import okhttp3.Protocol

/**
 * TLS for a PC with a self-signed certificate: the connection is trusted if and only if the server's leaf
 * certificate hashes to the fingerprint captured during pairing. System CAs and host names are ignored, so a changed
 * DHCP address still works but a different certificate never does.
 */
object PinnedTls {
    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    class PinnedTrustManager(pinHex: String) : X509TrustManager {
        private val pin: ByteArray = pinHex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            throw CertificateException("Client certificates are not supported")
        }

        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            val leaf = chain?.firstOrNull() ?: throw CertificateException("Empty certificate chain")
            leaf.checkValidity()
            val actual = MessageDigest.getInstance("SHA-256").digest(leaf.encoded)
            if (!MessageDigest.isEqual(actual, pin)) {
                throw CertificateException("Certificate does not match the pinned PC fingerprint")
            }
        }

        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    fun client(pinHex: String, connectTimeoutSec: Long = 5, readTimeoutSec: Long = 15): OkHttpClient {
        require(pinHex.length == 64) { "pin must be 64 hex digits" }
        val trust = PinnedTrustManager(pinHex)
        val ctx = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), SecureRandom()) }
        return OkHttpClient.Builder()
            .sslSocketFactory(ctx.socketFactory, trust)
            // Host name checks are replaced by the certificate pin above.
            .hostnameVerifier { _, _ -> true }
            .protocols(listOf(Protocol.HTTP_1_1))
            .connectTimeout(connectTimeoutSec, TimeUnit.SECONDS)
            .readTimeout(readTimeoutSec, TimeUnit.SECONDS)
            .callTimeout(30, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .followRedirects(false)
            .build()
    }
}
