package com.backup.mobile.pairing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PairingQrParserTest {
    private val fp = "ab".repeat(32)
    private val nonce = "n".repeat(20)

    private fun ok(text: String) = (PairingQrParser.parse(text) as QrParse.Ok).qr
    private fun bad(text: String?) = PairingQrParser.parse(text) is QrParse.Bad

    @Test
    fun parsesValidLink() {
        val qr = ok("backuppair://192.168.1.20:8443?fp=$fp&n=$nonce")
        assertEquals("192.168.1.20", qr.host)
        assertEquals(8443, qr.port)
        assertEquals(fp, qr.fingerprint)
        assertEquals(nonce, qr.nonce)
    }

    @Test
    fun acceptsColonSeparatedUppercaseFingerprint() {
        val colon = fp.uppercase().chunked(2).joinToString(":")
        assertEquals(fp, ok("backuppair://10.0.0.5:9000?fp=$colon&n=$nonce").fingerprint)
    }

    @Test
    fun acceptsPrivateRangesAndMdnsNames() {
        for (h in listOf("10.1.2.3", "172.16.0.9", "172.31.255.1", "192.168.0.1", "169.254.3.4", "my-pc.local")) {
            assertTrue(h, PairingQrParser.parse("backuppair://$h:8443?fp=$fp&n=$nonce") is QrParse.Ok)
        }
    }

    @Test
    fun rejectsPublicHosts() {
        for (h in listOf("8.8.8.8", "172.32.0.1", "172.15.0.1", "example.com", "192.169.1.1")) {
            assertTrue(h, bad("backuppair://$h:8443?fp=$fp&n=$nonce"))
        }
    }

    @Test
    fun rejectsMalformedInput() {
        assertTrue(bad(null))
        assertTrue(bad(""))
        assertTrue(bad("https://192.168.1.2:8443?fp=$fp&n=$nonce"))
        assertTrue(bad("backuppair://192.168.1.2?fp=$fp&n=$nonce")) // no port
        assertTrue(bad("backuppair://192.168.1.2:0?fp=$fp&n=$nonce"))
        assertTrue(bad("backuppair://192.168.1.2:8443?fp=${"z".repeat(64)}&n=$nonce"))
        assertTrue(bad("backuppair://192.168.1.2:8443?fp=${fp.take(60)}&n=$nonce"))
        assertTrue(bad("backuppair://192.168.1.2:8443?fp=$fp&n=short"))
        assertTrue(bad("backuppair://192.168.1.2:8443?n=$nonce"))
    }
}
