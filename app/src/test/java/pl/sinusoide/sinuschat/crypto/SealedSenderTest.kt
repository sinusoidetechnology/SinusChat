package pl.sinusoide.sinuschat.crypto

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.signal.libsignal.protocol.ecc.ECKeyPair
import java.security.SecureRandom

class SealedSenderTest {

    private val bob = ECKeyPair.generate()

    private fun openBy(who: ECKeyPair, blob: ByteArray) =
        SealedSender.openRaw(who.privateKey, who.publicKey.serialize(), blob)

    @Test
    fun klasycznaKopertaOdrzucona() {
        val v1 = ByteArray(200).also { SecureRandom().nextBytes(it) }.apply { this[0] = 1 }
        assertNull(openBy(bob, v1))
        assertNull(openBy(bob, ByteArray(10)))
        assertNull(openBy(bob, ByteArray(0)))
    }

    @Test
    fun kopertaPqBezKontekstuOdrzucona() {
        val v2 = ByteArray(1700).also { SecureRandom().nextBytes(it) }.apply { this[0] = 2 }
        assertNull(openBy(bob, v2))
    }

    @Test
    fun kluczDostepuZaleznyOdKluczaProfilu() {
        val a = SealedSender.accessKey(ByteArray(32) { 1 })
        val b = SealedSender.accessKey(ByteArray(32) { 2 })
        assertEquals(16, a.size)
        assertFalse(a.contentEquals(b))
        assertArrayEquals(a, SealedSender.accessKey(ByteArray(32) { 1 }))
    }
}
