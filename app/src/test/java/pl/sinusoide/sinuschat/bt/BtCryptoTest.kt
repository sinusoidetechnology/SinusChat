package pl.sinusoide.sinuschat.bt

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicReference

class BtCryptoTest {

    private fun run(clientStatic: ByteArray, serverStatic: ByteArray, psk: ByteArray, serverPsk: ByteArray = psk):
        Pair<BtCrypto.Session?, BtCrypto.Session?> {
        val ss = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
        val server = AtomicReference<BtCrypto.Session?>()
        val t = Thread {
            val sock = ss.accept()
            sock.soTimeout = 10_000
            server.set(runCatching {
                BtCrypto.accept(DataInputStream(sock.getInputStream()), DataOutputStream(sock.getOutputStream()), "bbbbbbbbbbbbbbbb") { hash, purpose ->
                    if (hash == "aaaaaaaaaaaaaaaa" && purpose == BtCrypto.PURPOSE_CHAT) BtCrypto.Keys(serverStatic, serverPsk) else null
                }
            }.getOrNull())
            if (server.get() == null) sock.close()
        }
        t.start()
        val sock = Socket(InetAddress.getLoopbackAddress(), ss.localPort)
        sock.soTimeout = 10_000
        val client = runCatching {
            BtCrypto.connect(DataInputStream(sock.getInputStream()), DataOutputStream(sock.getOutputStream()),
                "aaaaaaaaaaaaaaaa", "bbbbbbbbbbbbbbbb", BtCrypto.PURPOSE_CHAT, BtCrypto.Keys(clientStatic, psk))
        }.getOrNull()
        if (client == null) sock.close()
        t.join(20_000)
        ss.close()
        return client to server.get()
    }

    @Test
    fun sameSecretsAgreeOnCodeAndKeys() {
        val st = ByteArray(32) { it.toByte() }
        val psk = ByteArray(32) { (it * 3).toByte() }
        val (c, s) = run(st, st, psk)
        assertNotNull(c); assertNotNull(s)
        assertEquals(c!!.sas, s!!.sas)
        assertEquals(6, c.sas.length)
        assertArrayEquals(c.pairKey, s.pairKey)
        c.write("hej".toByteArray())
        assertEquals("hej", String(s.read()))
        s.write("czesc".toByteArray())
        assertEquals("czesc", String(c.read()))
    }

    @Test
    fun differentStaticSecretFails() {
        val (c, s) = run(ByteArray(32) { 1 }, ByteArray(32) { 2 }, ByteArray(32))
        assertTrue(c == null && s == null)
    }

    @Test
    fun differentPairKeyFails() {
        val st = ByteArray(32) { 7 }
        val (c, s) = run(st, st, ByteArray(32) { 1 }, ByteArray(32) { 2 })
        assertTrue(c == null && s == null)
    }

    @Test
    fun pairCodeRoundTrip() {
        val nonce = ByteArray(16) { (it * 11).toByte() }
        val hash = "0123456789abcdef0123456789abcdef"
        val d = BtPairCode.decode(BtPairCode.encode(hash, nonce))
        assertNotNull(d)
        assertEquals(hash, d!!.first)
        assertArrayEquals(nonce, d.second)
        assertEquals(null, BtPairCode.decode("sinuschat-bt:1:x:zz"))
    }

    @Test
    fun deviceNameSealsForContactsOnly() {
        val key = BtCrypto.searchKey("0123456789abcdef")
        val sealed = BtCrypto.sealName(key, 42L, "Galaxy S10 Błażeja")!!
        assertTrue(sealed.size <= 4 + BtCrypto.NAME_MAX)
        assertEquals(sealed.size, 4 + BtCrypto.cutName("Galaxy S10 Błażeja").size)
        assertEquals(String(BtCrypto.cutName("Galaxy S10 Błażeja"), Charsets.UTF_8), BtCrypto.openName(key, 42L, sealed))
        assertEquals(null, BtCrypto.openName(BtCrypto.searchKey("fedcba9876543210"), 42L, sealed))
        assertEquals(null, BtCrypto.openName(key, 43L, sealed))
        val tampered = sealed.copyOf().also { it[6] = (it[6].toInt() xor 1).toByte() }
        assertEquals(null, BtCrypto.openName(key, 42L, tampered))
        assertEquals("Pixel 8", BtCrypto.openName(key, 7L, BtCrypto.sealName(key, 7L, "  Pixel 8 ")!!))
        assertEquals(null, BtCrypto.sealName(key, 7L, "   "))
    }

    @Test
    fun nameCutKeepsWholeCharacters() {
        val cut = BtCrypto.cutName("ąęółźżćńśąęółźżćńś")
        assertTrue(cut.size <= BtCrypto.NAME_MAX)
        assertEquals("ąęółźżćńśą", String(cut, Charsets.UTF_8))
    }

    @Test
    fun fingerprintIgnoresBase64Wrapping() {
        val raw = ByteArray(33) { (it * 7).toByte() }
        val plain = java.util.Base64.getEncoder().encodeToString(raw)
        val wrapped = plain.chunked(10).joinToString("\n") + "\n"
        assertEquals(BtCrypto.fingerprint(plain), BtCrypto.fingerprint(wrapped))
        assertEquals(6, BtCrypto.fingerprint(plain).length)
        assertEquals("------", BtCrypto.fingerprint(null))
    }
}
