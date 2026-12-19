package com.backup.mobile.pairing

import java.net.InetAddress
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
 * The QR fixes the certificate and route. OkHttp still validates the certificate SAN.
 */
object PinnedTls {
    private val baseClient = OkHttpClient()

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

    fun authority(route: String) = if (route == "127.0.0.1") route else "mobile-backup.local"

    fun client(pinHex: String, route: String, connectTimeoutSec: Long = 5, readTimeoutSec: Long = 15): OkHttpClient {
        require(pinHex.length == 64) { "pin must be 64 hex digits" }
        val trust = PinnedTrustManager(pinHex)
        val ctx = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), SecureRandom()) }
        return baseClient.newBuilder()
            .sslSocketFactory(ctx.socketFactory, trust)
            .dns(object : okhttp3.Dns {
                override fun lookup(hostname: String): List<InetAddress> {
                    if (hostname != authority(route)) throw java.net.UnknownHostException()
                    return InetAddress.getAllByName(route).filter {
                        it.isSiteLocalAddress || it.isLoopbackAddress || it.isLinkLocalAddress
                    }.ifEmpty { throw java.net.UnknownHostException() }
                }
            })
            .protocols(listOf(Protocol.HTTP_1_1))
            .connectTimeout(connectTimeoutSec, TimeUnit.SECONDS)
            .readTimeout(readTimeoutSec, TimeUnit.SECONDS)
            .callTimeout(30, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .followRedirects(false)
            .build()
    }
}
