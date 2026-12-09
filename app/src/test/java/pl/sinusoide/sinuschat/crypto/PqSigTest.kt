package pl.sinusoide.sinuschat.crypto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.signal.libsignal.protocol.ecc.ECKeyPair

class PqSigTest {

    private val data = "SinusChat moved v1|a|b".toByteArray()

    @Test
    fun podpisPrzechodziPoZapisieKlucza() {
        val (pub, priv) = PqSig.generate()
        assertEquals(PqSig.PUB_LEN, pub.size)
        val sig = PqSig.signRaw(priv.copyOf(), data)
        assertNotNull(sig)
        sig!!
        assertEquals(PqSig.SIG_LEN, sig.size)
        assertTrue(PqSig.verifyRaw(pub, data, sig))
    }

    @Test
    fun kluczZZiarnaJestPowtarzalny() {
        val seed = ByteArray(32) { it.toByte() }
        val (pub1, priv1) = PqSig.fromSeed(seed)
        val (pub2, _) = PqSig.fromSeed(seed.copyOf())
        val (pub3, _) = PqSig.fromSeed(ByteArray(32) { 7 })
        assertTrue(pub1.contentEquals(pub2))
        assertFalse(pub1.contentEquals(pub3))
        assertEquals(PqSig.PUB_LEN, pub1.size)
        val sig = PqSig.signRaw(priv1, data)!!
        assertTrue(PqSig.verifyRaw(pub2, data, sig))
    }

    @Test
    fun odrzucaZmianyIInnyKlucz() {
        val (pub, priv) = PqSig.generate()
        val (otherPub, _) = PqSig.generate()
        val sig = PqSig.signRaw(priv, data)!!
        assertFalse(PqSig.verifyRaw(pub, "SinusChat moved v1|a|c".toByteArray(), sig))
        assertFalse(PqSig.verifyRaw(otherPub, data, sig))
        val broken = sig.copyOf().also { it[10] = (it[10].toInt() xor 1).toByte() }
        assertFalse(PqSig.verifyRaw(pub, data, broken))
    }

    @Test
    fun powiazanieZTozsamosciaWymagaObuPodpisow() {
        val id = ECKeyPair.generate()
        val other = ECKeyPair.generate()
        val (pub, priv) = PqSig.generate()
        val idPub = id.publicKey.serialize()
        val link = id.privateKey.calculateSignature(PqSig.linkText(pub))
        val bind = PqSig.signRaw(priv, PqSig.bindText(idPub))!!
        assertTrue(PqSig.checkBinding(idPub, pub, link, bind))
        val fakeLink = other.privateKey.calculateSignature(PqSig.linkText(pub))
        assertFalse(PqSig.checkBinding(idPub, pub, fakeLink, bind))
        val (_, otherPriv) = PqSig.generate()
        val fakeBind = PqSig.signRaw(otherPriv, PqSig.bindText(idPub))!!
        assertFalse(PqSig.checkBinding(idPub, pub, link, fakeBind))
        assertFalse(PqSig.checkBinding(other.publicKey.serialize(), pub, link, bind))
    }
}
