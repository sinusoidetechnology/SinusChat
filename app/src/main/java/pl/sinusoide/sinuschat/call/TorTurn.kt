package pl.sinusoide.sinuschat.call

import android.content.Context
import android.util.Log
import org.json.JSONObject
import org.webrtc.PeerConnection
import pl.sinusoide.sinuschat.network.PqTls
import pl.sinusoide.sinuschat.tor.TorManager
import pl.sinusoide.sinuschat.util.PrivacySettings
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors

object TorTurn {

    private const val TAG = "TorTurn"
    private const val TURN_TLS_PORT = 5349
    private const val CONNECT_MS = 60_000

    private val pool = Executors.newCachedThreadPool()
    @Volatile private var server: ServerSocket? = null
    @Volatile private var target: String? = null
    @Volatile private var bound: InetAddress? = null

    fun active(ctx: Context): Boolean = PrivacySettings.isCallTorEnabled(ctx)

    private fun hostOf(creds: JSONObject): String? {
        val urls = creds.optJSONArray("urls") ?: return null
        for (i in 0 until urls.length()) {
            val u = urls.optString(i)
            if (!u.startsWith("turns:") && !u.startsWith("turn:")) continue
            val host = u.substringAfter(":").substringBefore("?").substringBefore(":")
            if (PqTls.isOwnHost(host)) return host
        }
        return null
    }

    private fun localAddress(ctx: Context): InetAddress? {
        val cm = ctx.getSystemService(android.net.ConnectivityManager::class.java) ?: return null
        val addrs = cm.getLinkProperties(cm.activeNetwork ?: return null)?.linkAddresses?.map { it.address } ?: return null
        val usable = addrs.filter { !it.isLoopbackAddress && !it.isLinkLocalAddress && !it.isAnyLocalAddress }
        return usable.firstOrNull { it is java.net.Inet4Address } ?: usable.firstOrNull()
    }

    private fun isOwn(addr: InetAddress?): Boolean {
        if (addr == null) return false
        if (addr.isLoopbackAddress) return true
        return runCatching { java.net.NetworkInterface.getByInetAddress(addr) != null }.getOrDefault(false)
    }

    @Synchronized
    private fun ensure(host: String, addr: InetAddress): Int? {
        server?.takeIf { !it.isClosed && target == host && bound == addr }?.let { return it.localPort }
        runCatching { server?.close() }
        val ss = try { ServerSocket(0, 16, addr) } catch (e: Exception) {
            Log.e(TAG, "Nie mogę otworzyć tunelu: ${e.message}")
            return null
        }
        server = ss
        target = host
        bound = addr
        Thread({ accept(ss, host) }, "tor-turn").apply { isDaemon = true }.start()
        return ss.localPort
    }

    private fun accept(ss: ServerSocket, host: String) {
        while (!ss.isClosed) {
            val local = try { ss.accept() } catch (_: Exception) { break }
            if (!isOwn(local.inetAddress)) {
                Log.w(TAG, "Odrzucam obce połączenie z tunelem")
                runCatching { local.close() }
                continue
            }
            pool.execute { bridge(local, host) }
        }
    }

    private fun bridge(local: Socket, host: String) {
        var remote: Socket? = null
        try {
            if (!TorManager.isReady) throw IllegalStateException("Tor niegotowy")
            val raw = Socket(Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", TorManager.socksPort)))
            raw.connect(InetSocketAddress.createUnresolved(host, TURN_TLS_PORT), CONNECT_MS)
            val tls = PqTls.strictSocket(raw, host, TURN_TLS_PORT)
            Log.d(TAG, "Tunel gotowy: ${tls.session.protocol}")
            remote = tls
            local.tcpNoDelay = true
            raw.tcpNoDelay = true
            val a = pool.submit { pump(local.getInputStream(), tls.getOutputStream()); runCatching { tls.shutdownOutput() } }
            pump(tls.getInputStream(), local.getOutputStream())
            a.cancel(true)
        } catch (e: Exception) {
            Log.w(TAG, "Tunel przez Tor: ${e.javaClass.simpleName} ${e.message}")
        } finally {
            runCatching { local.close() }
            runCatching { remote?.close() }
        }
    }

    private fun pump(input: InputStream, output: OutputStream) {
        val buf = ByteArray(16 * 1024)
        try {
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                output.write(buf, 0, n)
                output.flush()
            }
        } catch (_: Exception) {}
    }

    fun iceServers(ctx: Context, creds: JSONObject): List<PeerConnection.IceServer>? {
        val host = hostOf(creds) ?: return null
        if (!TorManager.isReady) return null
        val addr = localAddress(ctx) ?: return null
        val port = ensure(host, addr) ?: return null
        val ip = addr.hostAddress?.substringBefore('%') ?: return null
        val shown = if (addr is java.net.Inet6Address) "[$ip]" else ip
        val user = creds.optString("username")
        val pass = creds.optString("credential")
        if (user.isEmpty()) return null
        return listOf(PeerConnection.IceServer.builder("turn:$shown:$port?transport=tcp")
            .setUsername(user).setPassword(pass).createIceServer())
    }
}
