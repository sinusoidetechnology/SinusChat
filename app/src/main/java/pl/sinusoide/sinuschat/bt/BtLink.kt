package pl.sinusoide.sinuschat.bt

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import org.json.JSONObject
import pl.sinusoide.sinuschat.crypto.E2EManager
import pl.sinusoide.sinuschat.data.MessageEntity
import pl.sinusoide.sinuschat.data.SinusChatDatabase
import pl.sinusoide.sinuschat.link.LinkCrypto
import pl.sinusoide.sinuschat.setup.SetupActivity
import pl.sinusoide.sinuschat.util.LocalChats
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

@SuppressLint("MissingPermission")
object BtLink {

    private const val TAG = "BtLink"
    private const val COMPANY = 0xFFFF
    private const val MAGIC: Byte = 0xB7.toByte()
    private const val KIND_CHAT: Byte = 1
    private const val KIND_CODE: Byte = 2
    private const val KIND_SEARCH: Byte = 3
    private const val KIND_NAME: Byte = 4
    private const val SLOT_MS = 5 * 60_000L
    private const val REQUEST_WAIT_S = 60L

    const val FAIL_BLUETOOTH_OFF = 1
    const val FAIL_CONNECT = 2
    const val FAIL_REJECTED = 3
    const val FAIL_NO_KEY = 4
    const val FAIL_UNSUPPORTED = 5

    class Found(val hash: String, val device: BluetoothDevice, val psm: Int, val rssi: Int, val seenAt: Long,
                val since: Long, val name: String?)

    class Request(val hash: String, val sas: String) {
        internal val latch = CountDownLatch(1)
        @Volatile internal var accepted = false
        fun decide(yes: Boolean) { accepted = yes; latch.countDown() }
    }

    interface Listener {
        fun onFound(list: List<Found>) {}
        fun onRequest(req: Request) {}
        fun onRequestGone(hash: String) {}
        fun onWaiting(hash: String, sas: String) {}
        fun onPaired(hash: String) {}
        fun onFailed(code: Int) {}
        fun onState() {}
    }

    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArraySet<Listener>()
    @Volatile private var app: Context? = null
    @Volatile private var myHash: String = ""

    private var server: BluetoothServerSocket? = null
    @Volatile private var psm: Int = 0
    private val adverts = HashMap<String, AdvertiseCallback>()
    private var scanning = false
    private var scanCb: ScanCallback? = null

    private val sessions = ConcurrentHashMap<String, Chat>()
    private val connecting = ConcurrentHashMap.newKeySet<String>()
    private val found = ConcurrentHashMap<String, Found>()

    @Volatile private var searchOn = false
    @Volatile private var searchKeys: List<Pair<String, ByteArray>> = emptyList()
    @Volatile private var codeShow: Pair<String, ByteArray>? = null
    @Volatile private var codeSeek: Pair<String, ByteArray>? = null
    @Volatile var visibleConv: String? = null
    @Volatile private var deviceName: String = ""
    private val dialSocks = ConcurrentHashMap<String, BluetoothSocket>()
    private val cancelled = ConcurrentHashMap.newKeySet<String>()

    private val rotate = Runnable { refresh() }

    fun addListener(l: Listener) { listeners += l }
    fun removeListener(l: Listener) { listeners -= l }
    private fun emit(block: (Listener) -> Unit) = main.post { listeners.forEach(block) }

    private fun adapter(): BluetoothAdapter? =
        app?.let { runCatching { it.getSystemService(BluetoothManager::class.java)?.adapter }.getOrNull() }

    fun bluetoothOn(ctx: Context): Boolean =
        runCatching { ctx.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true }.getOrDefault(false)

    fun init(ctx: Context) {
        val c = ctx.applicationContext
        app = c
        myHash = SetupActivity.getUserPhoneHash(c)
    }

    fun isConnected(hash: String): Boolean = sessions[hash] != null

    fun isConnecting(hash: String): Boolean = hash in connecting

    private fun slot(now: Long = System.currentTimeMillis()) = Math.floorDiv(now, SLOT_MS)

    private fun activePeers(): List<BtStore.Peer> {
        val c = app ?: return emptyList()
        return BtStore.peers(c).filter { it.active && it.paired }
    }

    fun refresh() {
        main.post { apply() }
    }

    private fun wanted(): Boolean = searchOn || codeShow != null || codeSeek != null ||
        activePeers().any { sessions[it.hash] == null }

    private fun apply() {
        val c = app ?: return
        main.removeCallbacks(rotate)
        val a = adapter()
        if (a == null || !a.isEnabled || !BtStore.hasPermissions(c)) {
            stopAdverts(); stopScan()
            if (searchOn || codeShow != null || codeSeek != null) emit { it.onFailed(FAIL_BLUETOOTH_OFF) }
            emit { it.onState() }
            return
        }
        if (!wanted()) {
            stopAdverts(); stopScan()
            if (sessions.isEmpty()) closeServer()
            emit { it.onState() }
            return
        }
        if (!ensureServer()) {
            emit { it.onFailed(FAIL_UNSUPPORTED) }
            return
        }
        val s = slot()
        val want = LinkedHashMap<String, ByteArray>()
        val replies = HashMap<String, ByteArray>()
        for (p in activePeers()) {
            if (sessions[p.hash] != null || myHash < p.hash) continue
            want["c:${p.hash}:$s"] = advert(KIND_CHAT, BtCrypto.tag(p.pairKey!!, "adv", s))
        }
        codeShow?.let { (h, nonce) -> want["k:$h"] = advert(KIND_CODE, BtCrypto.tag(nonce, "code", 0)) }
        if (searchOn) {
            val key = BtCrypto.searchKey(myHash)
            want["s:$s"] = advert(KIND_SEARCH, BtCrypto.tag(key, "search", s))
            BtCrypto.sealName(key, s, deviceName)?.let { replies["s:$s"] = byteArrayOf(MAGIC, KIND_NAME) + it }
        }
        adverts.keys.filter { it !in want }.forEach { k -> adverts.remove(k)?.let { stopAdvert(it) } }
        for ((k, data) in want) if (k !in adverts) startAdvert(k, data, replies[k])
        val needScan = searchOn || codeSeek != null ||
            activePeers().any { sessions[it.hash] == null && myHash < it.hash }
        if (needScan) startScan() else stopScan()
        main.postDelayed(rotate, SLOT_MS - Math.floorMod(System.currentTimeMillis(), SLOT_MS) + 1500L)
        emit { it.onState() }
    }

    private fun advert(kind: Byte, tag: ByteArray): ByteArray =
        byteArrayOf(MAGIC, kind) + tag + byteArrayOf((psm ushr 8).toByte(), psm.toByte())

    private fun startAdvert(key: String, payload: ByteArray, reply: ByteArray?) {
        val adv = adapter()?.bluetoothLeAdvertiser ?: return
        val cb = object : AdvertiseCallback() {
            override fun onStartFailure(errorCode: Int) { Log.w(TAG, "advert $errorCode") }
        }
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(if (key.startsWith("c:")) AdvertiseSettings.ADVERTISE_MODE_BALANCED else AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM)
            .setConnectable(true)
            .build()
        val data = AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .setIncludeTxPowerLevel(false)
            .addManufacturerData(COMPANY, payload)
            .build()
        val response = reply?.let {
            AdvertiseData.Builder().setIncludeDeviceName(false).setIncludeTxPowerLevel(false)
                .addManufacturerData(COMPANY, it).build()
        }
        runCatching {
            if (response != null) adv.startAdvertising(settings, data, response, cb) else adv.startAdvertising(settings, data, cb)
            adverts[key] = cb
        }
            .onFailure { Log.w(TAG, "advert: ${it.message}") }
    }

    private fun stopAdvert(cb: AdvertiseCallback) {
        runCatching { adapter()?.bluetoothLeAdvertiser?.stopAdvertising(cb) }
    }

    private fun stopAdverts() {
        adverts.values.forEach { stopAdvert(it) }
        adverts.clear()
    }

    private fun startScan() {
        if (scanning) return
        val sc = adapter()?.bluetoothLeScanner ?: return
        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) { onResult(result) }
            override fun onBatchScanResults(results: MutableList<ScanResult>) { results.forEach { onResult(it) } }
            override fun onScanFailed(errorCode: Int) { Log.w(TAG, "scan $errorCode"); scanning = false }
        }
        val filter = ScanFilter.Builder()
            .setManufacturerData(COMPANY, byteArrayOf(MAGIC), byteArrayOf(0xFF.toByte()))
            .build()
        val mode = if (searchOn || codeSeek != null) ScanSettings.SCAN_MODE_LOW_LATENCY else ScanSettings.SCAN_MODE_BALANCED
        val settings = ScanSettings.Builder().setScanMode(mode).build()
        runCatching { sc.startScan(listOf(filter), settings, cb); scanCb = cb; scanning = true }
            .onFailure { Log.w(TAG, "scan: ${it.message}") }
    }

    private fun stopScan() {
        if (!scanning) return
        scanCb?.let { cb -> runCatching { adapter()?.bluetoothLeScanner?.stopScan(cb) } }
        scanCb = null
        scanning = false
    }

    private fun entries(r: ScanResult): List<ByteArray> {
        val raw = r.scanRecord?.bytes
        val out = ArrayList<ByteArray>(2)
        if (raw != null) {
            var i = 0
            while (i < raw.size) {
                val len = raw[i].toInt() and 0xFF
                if (len == 0 || i + len > raw.size - 1) break
                if (raw[i + 1] == 0xFF.toByte() && len >= 3) {
                    val company = (raw[i + 2].toInt() and 0xFF) or ((raw[i + 3].toInt() and 0xFF) shl 8)
                    if (company == COMPANY) out += raw.copyOfRange(i + 4, i + 1 + len)
                }
                i += len + 1
            }
        }
        if (out.isEmpty()) r.scanRecord?.getManufacturerSpecificData(COMPANY)?.let { out += it }
        return out
    }

    private fun onResult(r: ScanResult) {
        val all = entries(r)
        val d = all.firstOrNull { it.size == 12 && it[0] == MAGIC && it[1] != KIND_NAME } ?: return
        val nameBlob = all.firstOrNull { it.size >= 7 && it[0] == MAGIC && it[1] == KIND_NAME }
        val kind = d[1]
        val tag = d.copyOfRange(2, 10)
        val port = ((d[10].toInt() and 0xFF) shl 8) or (d[11].toInt() and 0xFF)
        if (port <= 0) return
        val now = System.currentTimeMillis()
        val s = slot(now)
        when (kind) {
            KIND_CHAT -> for (p in activePeers()) {
                if (sessions[p.hash] != null || p.hash in connecting || myHash >= p.hash) continue
                if ((s - 1..s + 1).any { LinkCrypto.equal(BtCrypto.tag(p.pairKey!!, "adv", it), tag) }) {
                    dial(p.hash, r.device, port, BtCrypto.PURPOSE_CHAT, p.pairKey)
                }
            }
            KIND_CODE -> codeSeek?.let { (h, nonce) ->
                if (h !in connecting && LinkCrypto.equal(BtCrypto.tag(nonce, "code", 0), tag)) {
                    dial(h, r.device, port, BtCrypto.PURPOSE_CODE, nonce)
                }
            }
            KIND_SEARCH -> if (searchOn) {
                for ((h, key) in searchKeys) {
                    if ((s - 1..s + 1).any { LinkCrypto.equal(BtCrypto.tag(key, "search", it), tag) }) {
                        val prev = found[h]
                        val fresh = prev != null && now - prev.seenAt < 10_000L
                        val rssi = if (fresh) Math.round(prev!!.rssi * 0.75f + r.rssi * 0.25f) else r.rssi
                        val name = nameBlob?.let { b ->
                            val body = b.copyOfRange(2, b.size)
                            (s - 1..s + 1).firstNotNullOfOrNull { BtCrypto.openName(key, it, body) }
                        } ?: prev?.name
                        found[h] = Found(h, r.device, port, rssi, now, prev?.since ?: now, name)
                        emit { it.onFound(currentFound()) }
                    }
                }
            }
        }
    }

    fun currentFound(): List<Found> {
        val now = System.currentTimeMillis()
        return found.values.filter { now - it.seenAt < 30_000L }.sortedBy { it.since }
    }

    private fun staticSecret(hash: String): ByteArray? {
        val c = app ?: return null
        return runCatching { E2EManager.getSharedSecretCached(c, hash) }.getOrNull()
    }

    private fun ensureServer(): Boolean {
        if (server != null && psm > 0) return true
        val a = adapter() ?: return false
        val s = runCatching { a.listenUsingInsecureL2capChannel() }.getOrNull() ?: return false
        server = s
        psm = s.psm
        Thread({ acceptLoop(s) }, "bt-accept").apply { isDaemon = true }.start()
        return true
    }

    private fun closeServer() {
        runCatching { server?.close() }
        server = null
        psm = 0
    }

    private fun acceptLoop(s: BluetoothServerSocket) {
        while (server === s) {
            val sock = runCatching { s.accept() }.getOrNull() ?: break
            Thread({ handleIncoming(sock) }, "bt-in").apply { isDaemon = true }.start()
        }
    }

    private fun handleIncoming(sock: BluetoothSocket) {
        var pending: Request? = null
        try {
            val input = DataInputStream(sock.inputStream.buffered())
            val output = DataOutputStream(sock.outputStream.buffered())
            val session = BtCrypto.accept(input, output, myHash) { hash, purpose ->
                val st = staticSecret(hash) ?: return@accept null
                when (purpose) {
                    BtCrypto.PURPOSE_CHAT -> app?.let { BtStore.peer(it, hash) }
                        ?.takeIf { it.active && it.paired && sessions[hash] == null }
                        ?.let { BtCrypto.Keys(st, it.pairKey!!) }
                    BtCrypto.PURPOSE_CODE -> codeShow?.takeIf { it.first == hash }?.let { BtCrypto.Keys(st, it.second) }
                    BtCrypto.PURPOSE_REQUEST -> if (searchOn) BtCrypto.Keys(st, ByteArray(0)) else null
                    else -> null
                }
            }
            when (session.purpose) {
                BtCrypto.PURPOSE_CHAT -> startChat(session, sock)
                BtCrypto.PURPOSE_CODE -> {
                    session.write(JSONObject().put("t", "ok").toString().toByteArray())
                    paired(session)
                    runCatching { sock.close() }
                }
                BtCrypto.PURPOSE_REQUEST -> {
                    val req = Request(session.peerHash, session.sas)
                    pending = req
                    val inbox = java.util.concurrent.LinkedBlockingQueue<Result<ByteArray>>(1)
                    Thread({ inbox.offer(runCatching { session.read() }) }, "bt-req").apply { isDaemon = true }.start()
                    emit { it.onRequest(req) }
                    val deadline = System.currentTimeMillis() + REQUEST_WAIT_S * 1000L
                    var gone = false
                    while (!req.latch.await(300L, TimeUnit.MILLISECONDS)) {
                        if (inbox.peek()?.isFailure == true || System.currentTimeMillis() > deadline) { gone = true; break }
                    }
                    if (gone) {
                        req.decide(false)
                        emit { it.onRequestGone(req.hash) }
                        runCatching { sock.close() }
                    } else {
                        val yes = req.accepted
                        session.write(JSONObject().put("t", if (yes) "ok" else "no").toString().toByteArray())
                        if (yes) {
                            val back = inbox.poll(30L, TimeUnit.SECONDS)?.getOrNull()?.let { JSONObject(String(it)) }
                            if (back?.optString("t") == "ok") paired(session)
                        }
                        runCatching { sock.close() }
                    }
                }
            }
        } catch (e: Exception) {
            Log.d(TAG, "incoming: ${e.message}")
            pending?.decide(false)
            runCatching { sock.close() }
        }
    }

    private fun dial(hash: String, device: BluetoothDevice, port: Int, purpose: Int, psk: ByteArray?) {
        if (!connecting.add(hash)) return
        emit { it.onState() }
        Thread({
            var sock: BluetoothSocket? = null
            try {
                val st = staticSecret(hash) ?: run { emit { it.onFailed(FAIL_NO_KEY) }; return@Thread }
                main.post { stopScan() }
                val ch = device.createInsecureL2capChannel(port)
                sock = ch
                dialSocks[hash] = ch
                if (hash in cancelled) throw java.io.IOException("cancelled")
                val guard = Runnable { runCatching { ch.close() } }
                main.postDelayed(guard, 20_000L)
                try { ch.connect() } finally { main.removeCallbacks(guard) }
                val input = DataInputStream(sock.inputStream.buffered())
                val output = DataOutputStream(sock.outputStream.buffered())
                val session = BtCrypto.connect(input, output, myHash, hash, purpose, BtCrypto.Keys(st, psk ?: ByteArray(0)))
                when (purpose) {
                    BtCrypto.PURPOSE_CHAT -> startChat(session, sock)
                    BtCrypto.PURPOSE_CODE -> {
                        val r = JSONObject(String(session.read()))
                        if (r.optString("t") == "ok") paired(session) else emit { it.onFailed(FAIL_REJECTED) }
                        runCatching { sock.close() }
                    }
                    BtCrypto.PURPOSE_REQUEST -> {
                        emit { it.onWaiting(hash, session.sas) }
                        val r = JSONObject(String(session.read()))
                        if (r.optString("t") == "ok") {
                            session.write(JSONObject().put("t", "ok").toString().toByteArray())
                            paired(session)
                        } else emit { it.onFailed(FAIL_REJECTED) }
                        runCatching { sock.close() }
                    }
                }
            } catch (e: Exception) {
                Log.d(TAG, "dial: ${e.message}")
                runCatching { sock?.close() }
                if (purpose != BtCrypto.PURPOSE_CHAT && hash !in cancelled) emit { it.onFailed(FAIL_CONNECT) }
            } finally {
                dialSocks.remove(hash)
                cancelled.remove(hash)
                connecting.remove(hash)
                refresh()
            }
        }, "bt-dial").apply { isDaemon = true }.start()
    }

    private fun paired(session: BtCrypto.Session) {
        val c = app ?: return
        BtStore.setPaired(c, session.peerHash, session.pairKey)
        if (codeShow?.first == session.peerHash) codeShow = null
        if (codeSeek?.first == session.peerHash) codeSeek = null
        BtService.sync(c)
        emit { it.onPaired(session.peerHash) }
        refresh()
    }

    fun request(hash: String): Boolean {
        val f = found[hash] ?: return false
        cancelled.remove(hash)
        dial(hash, f.device, f.psm, BtCrypto.PURPOSE_REQUEST, null)
        return true
    }

    fun cancelRequest(hash: String) {
        if (hash !in connecting) return
        cancelled.add(hash)
        dialSocks[hash]?.let { runCatching { it.close() } }
    }

    fun setSearch(on: Boolean) {
        searchOn = on
        if (!on) found.clear()
        val c = app
        if (on && c != null) deviceName = BtStore.deviceName(c)
        if (on && c != null) Thread({
            searchKeys = runCatching { LocalChats.contacts(c, myHash) }.getOrDefault(emptyList())
                .filter { it != myHash }.map { it to BtCrypto.searchKey(it) }
        }, "bt-keys").apply { isDaemon = true }.start()
        refresh()
    }

    fun newCode(): ByteArray = LinkCrypto.randomBytes(16)

    fun showCode(hash: String?, nonce: ByteArray?) {
        codeShow = if (hash != null && nonce != null) hash to nonce else null
        refresh()
    }

    fun seekCode(hash: String?, nonce: ByteArray?) {
        codeSeek = if (hash != null && nonce != null) hash to nonce else null
        refresh()
    }

    fun stopPairing() {
        searchOn = false
        codeShow = null
        codeSeek = null
        found.clear()
        refresh()
    }

    fun disconnect(hash: String) {
        sessions.remove(hash)?.close()
        refresh()
    }

    fun unpair(hash: String) {
        val chat = sessions.remove(hash)
        app?.let { BtStore.remove(it, hash); BtService.sync(it) }
        refresh()
        if (chat != null) Thread({
            chat.sendJson(JSONObject().put("t", "u"))
            chat.close()
        }, "bt-unpair").apply { isDaemon = true }.start()
    }

    fun send(hash: String, msg: MessageEntity): Boolean {
        val s = sessions[hash] ?: return false
        return s.sendMessage(msg)
    }

    fun sendRead(hash: String, upto: Long) {
        sessions[hash]?.sendJson(JSONObject().put("t", "r").put("ts", upto))
    }

    private fun startChat(session: BtCrypto.Session, sock: BluetoothSocket) {
        val chat = Chat(session, sock)
        sessions.put(session.peerHash, chat)?.close()
        app?.let { BtStore.setSeen(it, session.peerHash) }
        emit { it.onState() }
        refresh()
        Thread({ chat.run() }, "bt-chat").apply { isDaemon = true }.start()
    }

    private class Chat(val session: BtCrypto.Session, val sock: BluetoothSocket) {
        private val closed = AtomicBoolean(false)

        fun close() {
            if (closed.compareAndSet(false, true)) runCatching { sock.close() }
        }

        fun sendJson(o: JSONObject): Boolean = try {
            session.write(o.toString().toByteArray())
            true
        } catch (e: Exception) {
            close(); false
        }

        fun sendMessage(m: MessageEntity): Boolean {
            val o = JSONObject().put("t", "m").put("id", m.id).put("x", m.text).put("ts", m.timestampMs)
            m.replyToId?.let { o.put("ri", it) }
            m.replyToText?.let { o.put("rt", it) }
            return sendJson(o)
        }

        fun run() {
            val c = app
            try {
                if (c != null) flushOutbox(c, session.peerHash)
                while (!closed.get()) {
                    val o = JSONObject(String(session.read()))
                    if (c != null) handle(c, session.peerHash, o, this)
                }
            } catch (e: Exception) {
                Log.d(TAG, "chat: ${e.message}")
            } finally {
                close()
                if (sessions.remove(session.peerHash, this)) c?.let { BtStore.setSeen(it, session.peerHash) }
                emit { it.onState() }
                refresh()
            }
        }
    }

    private fun dao(c: Context) = runCatching {
        if (pl.sinusoide.sinuschat.crypto.DbKeyManager.isEnabled(c) &&
            pl.sinusoide.sinuschat.crypto.DbKeyManager.cachedKey() == null) null
        else SinusChatDatabase.getInstance(c).messageDao()
    }.getOrNull()

    private fun flushOutbox(c: Context, hash: String) {
        val d = dao(c) ?: return
        val conv = BtStore.separateConv(myHash, hash)
        for (m in d.getPendingOutgoing(conv)) {
            if (!m.id.startsWith(BtStore.ID_PREFIX) || m.senderHash != myHash) continue
            if (!send(hash, m)) return
            if (d.getById(m.id)?.status == MessageEntity.STATUS_PENDING) d.updateStatus(m.id, MessageEntity.STATUS_SENT)
        }
    }

    private fun handle(c: Context, hash: String, o: JSONObject, chat: Chat) {
        if (pl.sinusoide.sinuschat.decoy.Decoy.isHidden(c, BtStore.convId(myHash, hash))) return
        val d = dao(c) ?: return
        val conv = BtStore.separateConv(myHash, hash)
        when (o.optString("t")) {
            "m" -> {
                val id = o.optString("id")
                if (!id.startsWith(BtStore.ID_PREFIX) || id.length > 80) return
                val text = o.optString("x").take(20_000)
                if (text.isBlank()) return
                val existing = d.getById(id)
                if (existing == null) {
                    val now = System.currentTimeMillis()
                    val ts = o.optLong("ts", now).let { if (it in (now - 7 * 86_400_000L)..(now + 60_000L)) it else now }
                    d.insert(MessageEntity(
                        id = id, conversationId = conv, senderHash = hash, text = text, timestampMs = ts,
                        status = MessageEntity.STATUS_DELIVERED,
                        replyToId = o.optString("ri").takeIf { it.isNotEmpty() },
                        replyToText = o.optString("rt").takeIf { it.isNotEmpty() }?.take(300)
                    ))
                    BtStore.setSeen(c, hash)
                    if (visibleConv != conv) BtNotify.message(c, hash, conv, text)
                }
                chat.sendJson(JSONObject().put("t", "d").put("id", id))
            }
            "u" -> {
                BtStore.remove(c, hash)
                chat.close()
                BtService.sync(c)
            }
            "d" -> {
                val id = o.optString("id")
                val m = d.getById(id) ?: return
                if (m.senderHash == myHash && m.conversationId == conv &&
                    (m.status == MessageEntity.STATUS_SENT || m.status == MessageEntity.STATUS_PENDING)) {
                    d.updateStatus(id, MessageEntity.STATUS_DELIVERED)
                }
            }
            "r" -> {
                val upto = o.optLong("ts", 0L)
                if (upto > 0) d.markReadUpTo(conv, myHash, minOf(upto, System.currentTimeMillis()))
            }
        }
    }
}
