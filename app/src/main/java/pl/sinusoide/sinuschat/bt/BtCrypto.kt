package pl.sinusoide.sinuschat.bt

import org.bouncycastle.crypto.kems.MLKEMExtractor
import org.bouncycastle.crypto.kems.MLKEMGenerator
import org.bouncycastle.crypto.params.MLKEMKeyGenerationParameters
import org.bouncycastle.crypto.generators.MLKEMKeyPairGenerator
import org.bouncycastle.crypto.params.MLKEMParameters
import org.bouncycastle.crypto.params.MLKEMPrivateKeyParameters
import org.bouncycastle.crypto.params.MLKEMPublicKeyParameters
import pl.sinusoide.sinuschat.link.LinkCrypto
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.security.SecureRandom

object BtCrypto {

    const val VERSION = 1
    const val PURPOSE_CHAT = 0
    const val PURPOSE_CODE = 1
    const val PURPOSE_REQUEST = 2

    private const val MAX_BLOB = 4096
    private const val MAX_FRAME = 64 * 1024
    private val INFO = "sinuschat-bt-v1".toByteArray()
    private val FIN = "fin".toByteArray()
    private val params get() = MLKEMParameters.ml_kem_768
    private val random = SecureRandom()

    class Session(
        val peerHash: String,
        val purpose: Int,
        val sas: String,
        val pairKey: ByteArray,
        private val input: DataInputStream,
        private val output: DataOutputStream,
        sendKey: ByteArray,
        recvKey: ByteArray
    ) {
        private val sealer = LinkCrypto.FrameCipher(sendKey)
        private val opener = LinkCrypto.FrameCipher(recvKey)

        @Synchronized
        fun write(plain: ByteArray) {
            val sealed = sealer.seal(plain)
            output.writeInt(sealed.size)
            output.write(sealed)
            output.flush()
        }

        fun read(): ByteArray {
            val n = input.readInt()
            if (n <= 16 || n > MAX_FRAME) throw IOException("bad frame")
            val buf = ByteArray(n)
            input.readFully(buf)
            return opener.open(buf)
        }
    }

    fun interface Resolver {
        fun resolve(peerHash: String, purpose: Int): Keys?
    }

    class Keys(val staticSecret: ByteArray, val psk: ByteArray)

    private fun writeBlob(out: DataOutputStream, b: ByteArray) {
        out.writeShort(b.size)
        out.write(b)
    }

    private fun readBlob(input: DataInputStream): ByteArray {
        val n = input.readUnsignedShort()
        if (n > MAX_BLOB) throw IOException("bad blob")
        return ByteArray(n).also { input.readFully(it) }
    }

    private fun derive(
        th: ByteArray, keys: Keys, ecdh: ByteArray, kem: ByteArray, initiator: Boolean,
        peerHash: String, purpose: Int, input: DataInputStream, output: DataOutputStream
    ): Session {
        val ikm = LinkCrypto.lengthPrefixed(keys.staticSecret, ecdh, kem, keys.psk)
        val okm = LinkCrypto.hkdf(th, ikm, INFO, 64)
        val c2s = okm.copyOfRange(0, 32)
        val s2c = okm.copyOfRange(32, 64)
        val pair = LinkCrypto.hkdf(th, ikm, "sinuschat-bt-v1 pair".toByteArray(), 32)
        val sasBytes = LinkCrypto.hkdf(th, ikm, "sinuschat-bt-v1 sas".toByteArray(), 4)
        val n = ((sasBytes[0].toLong() and 0xFF) shl 24) or ((sasBytes[1].toLong() and 0xFF) shl 16) or
            ((sasBytes[2].toLong() and 0xFF) shl 8) or (sasBytes[3].toLong() and 0xFF)
        val sas = "%06d".format(n % 1_000_000L)
        val s = Session(peerHash, purpose, sas, pair, input, output,
            if (initiator) c2s else s2c, if (initiator) s2c else c2s)
        s.write(FIN)
        val got = try { s.read() } catch (e: Exception) { throw IOException("auth") }
        if (!got.contentEquals(FIN)) throw IOException("auth")
        return s
    }

    fun connect(
        input: DataInputStream, output: DataOutputStream, myHash: String, peerHash: String,
        purpose: Int, keys: Keys
    ): Session {
        val ec = LinkCrypto.generateKeyPair()
        val gen = MLKEMKeyPairGenerator().apply { init(MLKEMKeyGenerationParameters(random, params)) }
        val kp = gen.generateKeyPair()
        val kemPub = (kp.public as MLKEMPublicKeyParameters).encoded
        val ecPub = ec.public.encoded
        output.writeByte(VERSION)
        output.writeByte(purpose)
        writeBlob(output, myHash.toByteArray())
        writeBlob(output, ecPub)
        writeBlob(output, kemPub)
        output.flush()
        if (input.readUnsignedByte() != VERSION) throw IOException("version")
        val theirHash = String(readBlob(input))
        if (theirHash != peerHash) throw IOException("peer")
        val theirEc = readBlob(input)
        val kemCt = readBlob(input)
        val ecdh = LinkCrypto.ecdh(ec.private, LinkCrypto.decodePublic(theirEc))
        val kem = MLKEMExtractor(kp.private as MLKEMPrivateKeyParameters).extractSecret(kemCt)
        val th = LinkCrypto.sha256(LinkCrypto.lengthPrefixed(
            byteArrayOf(VERSION.toByte(), purpose.toByte()), myHash.toByteArray(), ecPub, kemPub,
            theirHash.toByteArray(), theirEc, kemCt))
        return derive(th, keys, ecdh, kem, true, peerHash, purpose, input, output)
    }

    fun accept(
        input: DataInputStream, output: DataOutputStream, myHash: String, resolver: Resolver
    ): Session {
        if (input.readUnsignedByte() != VERSION) throw IOException("version")
        val purpose = input.readUnsignedByte()
        val theirHash = String(readBlob(input))
        val theirEc = readBlob(input)
        val theirKem = readBlob(input)
        if (theirHash.isEmpty() || theirHash == myHash) throw IOException("peer")
        val keys = resolver.resolve(theirHash, purpose) ?: throw IOException("refused")
        val ec = LinkCrypto.generateKeyPair()
        val enc = MLKEMGenerator(random).generateEncapsulated(MLKEMPublicKeyParameters(params, theirKem))
        val ecPub = ec.public.encoded
        output.writeByte(VERSION)
        writeBlob(output, myHash.toByteArray())
        writeBlob(output, ecPub)
        writeBlob(output, enc.encapsulation)
        output.flush()
        val ecdh = LinkCrypto.ecdh(ec.private, LinkCrypto.decodePublic(theirEc))
        val th = LinkCrypto.sha256(LinkCrypto.lengthPrefixed(
            byteArrayOf(VERSION.toByte(), purpose.toByte()), theirHash.toByteArray(), theirEc, theirKem,
            myHash.toByteArray(), ecPub, enc.encapsulation))
        return derive(th, keys, ecdh, enc.secret, false, theirHash, purpose, input, output)
    }

    fun tag(key: ByteArray, label: String, slot: Long): ByteArray =
        LinkCrypto.hmac(key, label.toByteArray(), ByteArray(8) { i -> (slot ushr (56 - 8 * i)).toByte() }).copyOf(8)

    fun searchKey(hash: String): ByteArray = LinkCrypto.sha256("sinuschat-bt-v1 search".toByteArray(), hash.toByteArray())

    const val NAME_MAX = 21

    private fun slotBytes(slot: Long) = ByteArray(8) { i -> (slot ushr (56 - 8 * i)).toByte() }

    private fun nameStream(key: ByteArray, slot: Long, mac: ByteArray, data: ByteArray): ByteArray {
        val s = slotBytes(slot)
        val k = LinkCrypto.hmac(key, "name-key".toByteArray(), s).copyOf(16)
        val iv = LinkCrypto.hmac(key, "name-iv".toByteArray(), s, mac).copyOf(16)
        return javax.crypto.Cipher.getInstance("AES/CTR/NoPadding").run {
            init(javax.crypto.Cipher.ENCRYPT_MODE, javax.crypto.spec.SecretKeySpec(k, "AES"), javax.crypto.spec.IvParameterSpec(iv))
            doFinal(data)
        }
    }

    private fun nameMac(key: ByteArray, slot: Long, plain: ByteArray): ByteArray =
        LinkCrypto.hmac(key, "name-mac".toByteArray(), slotBytes(slot), plain).copyOf(4)

    fun cutName(name: String): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        var i = 0
        val text = name.trim()
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val b = String(Character.toChars(cp)).toByteArray(Charsets.UTF_8)
            if (out.size() + b.size > NAME_MAX) break
            out.write(b)
            i += Character.charCount(cp)
        }
        return out.toByteArray()
    }

    fun sealName(key: ByteArray, slot: Long, name: String): ByteArray? {
        val plain = cutName(name)
        if (plain.isEmpty()) return null
        val mac = nameMac(key, slot, plain)
        return mac + nameStream(key, slot, mac, plain)
    }

    fun openName(key: ByteArray, slot: Long, data: ByteArray): String? {
        if (data.size < 5 || data.size > 4 + NAME_MAX) return null
        val mac = data.copyOf(4)
        val plain = nameStream(key, slot, mac, data.copyOfRange(4, data.size))
        if (!LinkCrypto.equal(nameMac(key, slot, plain), mac)) return null
        return String(plain, Charsets.UTF_8).filter { !it.isISOControl() }.trim().takeIf { it.isNotEmpty() }
    }

    fun fingerprint(keyB64: String?): String {
        val k = keyB64?.trim().orEmpty()
        if (k.isEmpty()) return "------"
        val raw = runCatching { java.util.Base64.getMimeDecoder().decode(k) }.getOrNull()?.takeIf { it.isNotEmpty() }
            ?: runCatching { java.util.Base64.getUrlDecoder().decode(k) }.getOrNull()?.takeIf { it.isNotEmpty() }
            ?: k.toByteArray()
        return LinkCrypto.sha256(raw).copyOf(3).joinToString("") { "%02X".format(it) }
    }
}
