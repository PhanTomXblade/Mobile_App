package com.backup.mobile.pairing

import java.net.URI

/**
 * Contents of the QR code (or pasted link) shown by the PC tray app:
 * `backuppair://<host>:<port>?fp=<sha256 of the PC's TLS leaf certificate, hex>&n=<one-time nonce>`
 *
 * The fingerprint is what makes pairing trustworthy: the phone only ever talks to a server presenting that exact certificate.
 */
data class PairingQr(
    val host: String,
    val port: Int,
    val fingerprint: String,
    val nonce: String,
)

sealed interface QrParse {
    data class Ok(val qr: PairingQr) : QrParse
    data class Bad(val reason: String) : QrParse
}

object PairingQrParser {
    private val FP_RE = Regex("^(?:[0-9a-f]{64}|[0-9a-f]{2}(?::[0-9a-f]{2}){31})$")
    private val IPV4_RE = Regex("^(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})$")
    private val HOSTNAME_RE = Regex("^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?)*$")

    fun parse(raw: String?): QrParse {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty() || text.length > 512) return QrParse.Bad("This is not a pairing code.")
        val uri = try {
            URI(text)
        } catch (_: Exception) {
            return QrParse.Bad("This is not a pairing code.")
        }
        if (uri.scheme != "backuppair" || uri.rawUserInfo != null || uri.rawFragment != null ||
            !uri.rawPath.isNullOrEmpty()
        ) return QrParse.Bad("This is not a backup pairing code.")

        val host = uri.host?.lowercase() ?: return QrParse.Bad("The pairing code has no PC address.")
        val port = uri.port
        if (port !in 1..65535 || uri.rawAuthority.substringAfter(':').length > 5) {
            return QrParse.Bad("The pairing code has an invalid port.")
        }
        if (!isLocalNetworkHost(host)) {
            return QrParse.Bad("Pairing is only allowed with a PC on your local network.")
        }

        if (uri.rawQuery?.count { it == '&' } != 1) return QrParse.Bad("The pairing code is incomplete.")
        val params = parseQuery(uri.rawQuery)
        val fp = params["fp"]?.lowercase().orEmpty()
        if (!FP_RE.matches(fp)) return QrParse.Bad("The pairing code has an invalid certificate fingerprint.")
        val nonce = params["n"].orEmpty()
        if (nonce.length !in 16..256 || nonce.any { it.code !in 33..126 }) {
            return QrParse.Bad("The pairing code is incomplete.")
        }

        return QrParse.Ok(PairingQr(host, port, fp.replace(":", ""), nonce))
    }

    /** Private (RFC 1918), link-local and loopback IPv4, or an mDNS `.local` name. Public hosts are refused. */
    internal fun isLocalNetworkHost(host: String): Boolean {
        val m = IPV4_RE.matchEntire(host)
        if (m != null) {
            val parts = m.groupValues.drop(1)
            if (parts.any { it.length > 1 && it.startsWith('0') }) return false
            val o = parts.map { it.toInt() }
            if (o.any { it !in 0..255 }) return false
            return when {
                o[0] == 10 -> true
                o[0] == 172 && o[1] in 16..31 -> true
                o[0] == 192 && o[1] == 168 -> true
                o[0] == 169 && o[1] == 254 -> true
                o[0] == 127 -> true
                else -> false
            }
        }
        return host.endsWith(".local") && HOSTNAME_RE.matches(host)
    }

    private fun parseQuery(rawQuery: String?): Map<String, String> {
        if (rawQuery.isNullOrEmpty()) return emptyMap()
        return rawQuery.split('&').mapNotNull { part ->
            val i = part.indexOf('=')
            if (i <= 0) null
            else java.net.URLDecoder.decode(part.substring(0, i), "UTF-8") to
                java.net.URLDecoder.decode(part.substring(i + 1), "UTF-8")
        }.toMap()
    }
}
