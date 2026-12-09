package pl.sinusoide.sinuschat.network

import android.util.Log
import okhttp3.OkHttpClient
import org.conscrypt.Conscrypt
import java.net.InetAddress
import java.net.Socket
import java.security.KeyStore
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

object PqTls {

    private const val TAG = "PqTls"
    private val STRICT = arrayOf("X25519MLKEM768")
    private val OPEN = arrayOf("X25519MLKEM768", "X25519", "P-256")

    private class Built(val strict: SSLSocketFactory?, val open: SSLSocketFactory, val tm: X509TrustManager)

    private val state: Built by lazy { build() }

    fun isOwnHost(host: String?): Boolean {
        val h = host?.lowercase()?.trimEnd('.') ?: return false
        return h == "sinusoide.pl" || h.endsWith(".sinusoide.pl")
    }

    private fun trustManager(): X509TrustManager {
        val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        tmf.init(null as KeyStore?)
        return tmf.trustManagers.filterIsInstance<X509TrustManager>().first()
    }

    private fun conscrypt(tm: X509TrustManager, groups: Array<String>): SSLSocketFactory {
        val ctx = SSLContext.getInstance("TLS", Conscrypt.newProvider())
        ctx.init(null, arrayOf(tm), null)
        return ctx.socketFactory.also { Conscrypt.setNamedGroups(it, groups) }
    }

    private fun build(): Built {
        val tm = trustManager()
        val strict = try {
            if (Conscrypt.isAvailable()) conscrypt(tm, STRICT) else null
        } catch (e: Throwable) {
            Log.e(TAG, "Hybrydowe TLS niedostępne: ${e.javaClass.simpleName} ${e.message}")
            null
        }
        val open = try {
            if (Conscrypt.isAvailable()) conscrypt(tm, OPEN) else null
        } catch (_: Throwable) { null } ?: SSLContext.getInstance("TLS").apply { init(null, arrayOf(tm), null) }.socketFactory
        return Built(strict, open, tm)
    }

    private class Routing(private val b: Built) : SSLSocketFactory() {
        private fun pick(host: String?): SSLSocketFactory =
            if (isOwnHost(host)) b.strict ?: throw SSLHandshakeException("post-quantum TLS unavailable") else b.open

        override fun getDefaultCipherSuites(): Array<String> = b.open.defaultCipherSuites
        override fun getSupportedCipherSuites(): Array<String> = b.open.supportedCipherSuites
        override fun createSocket(s: Socket?, host: String?, port: Int, autoClose: Boolean): Socket =
            pick(host).createSocket(s, host, port, autoClose)
        override fun createSocket(host: String?, port: Int): Socket = pick(host).createSocket(host, port)
        override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket =
            pick(host).createSocket(host, port, localHost, localPort)
        override fun createSocket(host: InetAddress?, port: Int): Socket = pick(host?.hostName).createSocket(host, port)
        override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket =
            pick(address?.hostName).createSocket(address, port, localAddress, localPort)
    }

    fun strictSocket(raw: Socket, host: String, port: Int): javax.net.ssl.SSLSocket {
        val f = state.strict ?: throw SSLHandshakeException("post-quantum TLS unavailable")
        val s = f.createSocket(raw, host, port, true) as javax.net.ssl.SSLSocket
        s.sslParameters = s.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
        s.startHandshake()
        if (!javax.net.ssl.HttpsURLConnection.getDefaultHostnameVerifier().verify(host, s.session)) {
            runCatching { s.close() }
            throw SSLHandshakeException("hostname mismatch")
        }
        return s
    }

    fun apply(builder: OkHttpClient.Builder): OkHttpClient.Builder {
        val b = state
        return builder.sslSocketFactory(Routing(b), b.tm)
    }

    val active: Boolean get() = state.strict != null
}
