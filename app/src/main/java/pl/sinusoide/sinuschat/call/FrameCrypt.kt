package pl.sinusoide.sinuschat.call

import android.util.Log
import org.webrtc.FrameCryptor
import org.webrtc.FrameCryptorAlgorithm
import org.webrtc.FrameCryptorFactory
import org.webrtc.FrameCryptorKeyDerivationAlgorithm
import org.webrtc.FrameCryptorKeyProvider
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.RtpSender

class FrameCrypt(private val factory: PeerConnectionFactory) {

    private var keys: FrameCryptorKeyProvider? = null
    private val cryptors = LinkedHashMap<String, FrameCryptor>()

    val enabled: Boolean get() = keys != null

    @Synchronized
    fun enable(pc: PeerConnection, key: ByteArray): Boolean {
        if (keys == null) {
            keys = try {
                FrameCryptorFactory.createFrameCryptorKeyProvider(
                    true, "SinusChat frame v1".toByteArray(), 0, ByteArray(0), -1, 16, false,
                    FrameCryptorKeyDerivationAlgorithm.HKDF)
            } catch (e: Throwable) {
                Log.e(TAG, "FrameCryptor niedostępny: ${e.message}")
                null
            } ?: return false
            keys?.setSharedKey(0, key)
        }
        pc.senders.forEach { attachSender(it) }
        pc.receivers.forEach { attachReceiver(it) }
        return true
    }

    @Synchronized
    fun attachSender(sender: RtpSender?) {
        val k = keys ?: return
        val id = "s:" + (sender ?: return).id()
        if (cryptors.containsKey(id)) return
        if (runCatching { sender.track() }.getOrNull() == null) return
        try {
            FrameCryptorFactory.createFrameCryptorForRtpSender(factory, sender, "peer", FrameCryptorAlgorithm.AES_GCM, k)
                .also { it.setKeyIndex(0); it.setEnabled(true); cryptors[id] = it }
        } catch (e: Throwable) { Log.w(TAG, "Szyfrowanie nadawcy: ${e.message}") }
    }

    @Synchronized
    fun attachReceiver(receiver: RtpReceiver?) {
        val k = keys ?: return
        val id = "r:" + (receiver ?: return).id()
        if (cryptors.containsKey(id)) return
        try {
            FrameCryptorFactory.createFrameCryptorForRtpReceiver(factory, receiver, "peer", FrameCryptorAlgorithm.AES_GCM, k)
                .also { it.setKeyIndex(0); it.setEnabled(true); cryptors[id] = it }
        } catch (e: Throwable) { Log.w(TAG, "Szyfrowanie odbiorcy: ${e.message}") }
    }

    @Synchronized
    fun dispose() {
        cryptors.values.forEach { runCatching { it.setEnabled(false); it.dispose() } }
        cryptors.clear()
        runCatching { keys?.dispose() }
        keys = null
    }

    private companion object { const val TAG = "FrameCrypt" }
}
