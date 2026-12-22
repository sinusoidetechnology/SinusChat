package pl.sinusoide.sinuschat.bt

import android.bluetooth.BluetoothAdapter
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.nfc.NfcAdapter
import android.nfc.cardemulation.CardEmulation
import android.nfc.tech.IsoDep
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import pl.sinusoide.sinuschat.R
import pl.sinusoide.sinuschat.crypto.E2EManager
import pl.sinusoide.sinuschat.messenger.QrScanActivity
import pl.sinusoide.sinuschat.messenger.StyledQr
import pl.sinusoide.sinuschat.nfc.NfcContactService
import pl.sinusoide.sinuschat.setup.SetupActivity
import pl.sinusoide.sinuschat.ui.ConfirmSheet
import pl.sinusoide.sinuschat.ui.IconDrawView
import pl.sinusoide.sinuschat.ui.SineProgressRing
import pl.sinusoide.sinuschat.ui.ThemeUi
import pl.sinusoide.sinuschat.util.ContactCache
import pl.sinusoide.sinuschat.util.LocaleManager
import pl.sinusoide.sinuschat.util.PeerKeyCache
import pl.sinusoide.sinuschat.util.PopupHelper
import pl.sinusoide.sinuschat.util.PrivacySettings
import pl.sinusoide.sinuschat.util.ThemeManager
import java.text.DateFormat
import java.util.Date

class BtSetupActivity : AppCompatActivity() {

    companion object {
        private const val EXTRA_HASH = "bt_hash"
        private const val EXTRA_NAME = "bt_name"
        private const val EXTRA_SETTINGS = "bt_settings"
        private val AID = byteArrayOf(0xF0.toByte(), 0x53, 0x49, 0x4E, 0x55, 0x53, 0x43)

        fun intent(ctx: Context, hash: String, name: String?, settings: Boolean = false): Intent =
            Intent(ctx, BtSetupActivity::class.java).putExtra(EXTRA_HASH, hash).putExtra(EXTRA_NAME, name)
                .putExtra(EXTRA_SETTINGS, settings)
    }

    private enum class Step { HOME, METHOD, QR_ROLE, QR_SHOW, QR_SEEK, NFC_ROLE, NFC_SEND, NFC_READ, SEARCH }

    private class FoundRow(val wrap: LinearLayout, val divider: View, val sub: TextView, val signal: BtSignalView)

    private val dp by lazy { resources.displayMetrics.density }
    private val main = Handler(Looper.getMainLooper())
    private val ease = PathInterpolator(0.23f, 1f, 0.32f, 1f)
    private var cPrimary = 0
    private var cSecondary = 0
    private var cAccent = 0
    private var cCard = 0
    private lateinit var body: LinearLayout
    private lateinit var titleView: TextView
    private lateinit var hash: String
    private lateinit var myHash: String
    private lateinit var name: String
    private var step = Step.HOME
    private var afterReady: (() -> Unit)? = null
    private var hero: BtLinkView? = null
    private var heroTitle: TextView? = null
    private var radar: BtRadarView? = null
    private var foundBox: LinearLayout? = null
    private var emptyRow: View? = null
    private val rows = LinkedHashMap<String, FoundRow>()
    private val levels = HashMap<String, Int>()
    private var sheet: BtCodeSheet? = null
    private var waitingFor: String? = null
    private var requestFrom: String? = null
    private var readerOn = false
    private var preferredOn = false
    private var nfcOffShown = false

    private val tick = object : Runnable {
        override fun run() {
            if (step != Step.SEARCH) return
            renderFound(BtLink.currentFound())
            main.postDelayed(this, 3000L)
        }
    }

    private val permLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (BtStore.hasPermissions(this)) ready() else {
            afterReady = null
            PopupHelper.show(this, getString(R.string.bt_need_permission))
        }
    }

    private val enableLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (BtLink.bluetoothOn(this)) ready() else afterReady = null
    }

    private val scanLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val raw = res.data?.getStringExtra("qr_result")
        if (raw == null) { show(Step.QR_ROLE); return@registerForActivityResult }
        useCode(raw)
    }

    private val listener = object : BtLink.Listener {
        override fun onFound(list: List<BtLink.Found>) { renderFound(list) }
        override fun onRequest(req: BtLink.Request) { askRequest(req) }
        override fun onRequestGone(hash: String) { requestGone(hash) }
        override fun onWaiting(hash: String, sas: String) { showCode(hash, sas) }
        override fun onPaired(hash: String) { onPairedWith(hash) }
        override fun onFailed(code: Int) { failed(code) }
        override fun onState() { if (step == Step.HOME) updateHome() }
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleManager.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        ThemeManager.applyTheme(this)
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        supportActionBar?.hide()
        PrivacySettings.applyAntyView(this)
        hash = intent.getStringExtra(EXTRA_HASH).orEmpty()
        myHash = SetupActivity.getUserPhoneHash(this)
        if (hash.isEmpty() || myHash.isEmpty()) { finish(); return }
        name = intent.getStringExtra(EXTRA_NAME) ?: ContactCache.getName(this, hash) ?: getString(R.string.user_generic)
        BtLink.init(this)

        cPrimary = ThemeUi.textPrimary(this)
        cSecondary = ThemeUi.textSecondary(this)
        cAccent = ThemeUi.accent(this)
        cCard = ThemeUi.card(this)

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        bar.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_back); setColorFilter(cPrimary)
            val p = (10 * dp).toInt(); setPadding(p, p, p, p)
            background = ContextCompat.getDrawable(this@BtSetupActivity, R.drawable.bg_menu_ripple)
            contentDescription = getString(R.string.back)
            setOnClickListener { goBack() }
        }, LinearLayout.LayoutParams((44 * dp).toInt(), (44 * dp).toInt()))
        titleView = TextView(this).apply {
            textSize = 19f; setTextColor(cPrimary); typeface = Typeface.DEFAULT_BOLD
            maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding((8 * dp).toInt(), 0, 0, 0)
            text = getString(if (intent.getBooleanExtra(EXTRA_SETTINGS, false)) R.string.bt_settings_title else R.string.bt_title)
        }
        bar.addView(titleView, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(bar)
        val scroll = ScrollView(this).apply { clipToPadding = false; isFillViewport = true }
        body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((16 * dp).toInt(), (4 * dp).toInt(), (16 * dp).toInt(), (28 * dp).toInt())
        }
        scroll.addView(body)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            bar.setPadding(b.left + (6 * dp).toInt(), b.top + (6 * dp).toInt(), b.right + (16 * dp).toInt(), (6 * dp).toInt())
            scroll.setPadding(b.left, 0, b.right, b.bottom)
            insets
        }
        setContentView(root)
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { goBack() }
        })
        show(Step.HOME)
    }

    override fun onResume() {
        super.onResume()
        BtLink.addListener(listener)
        when (step) {
            Step.NFC_SEND, Step.NFC_READ -> startNfc()
            Step.NFC_ROLE -> if (nfcOffShown && NfcAdapter.getDefaultAdapter(this)?.isEnabled == true) show(Step.NFC_ROLE)
            Step.HOME -> updateHome()
            else -> {}
        }
    }

    override fun onPause() {
        BtLink.removeListener(listener)
        stopNfc()
        super.onPause()
    }

    override fun onDestroy() {
        main.removeCallbacks(tick)
        BtLink.stopPairing()
        BtPairCode.nfcPayload = null
        sheet?.dismiss()
        sheet = null
        super.onDestroy()
    }

    private fun goBack() {
        when (step) {
            Step.HOME -> finish()
            Step.METHOD -> if (paired()) show(Step.HOME) else finish()
            Step.QR_ROLE, Step.NFC_ROLE, Step.SEARCH -> show(Step.METHOD)
            Step.QR_SHOW, Step.QR_SEEK -> show(Step.QR_ROLE)
            Step.NFC_SEND, Step.NFC_READ -> show(Step.NFC_ROLE)
        }
    }

    private fun paired() = BtStore.peer(this, hash)?.paired == true

    private fun show(target: Step) {
        val s = if (target == Step.HOME && BtStore.supported(this) && !paired()) Step.METHOD else target
        if (step == Step.NFC_SEND || step == Step.NFC_READ) stopNfc()
        step = s
        main.removeCallbacks(tick)
        BtLink.stopPairing()
        BtPairCode.nfcPayload = null
        hero = null; heroTitle = null; radar = null; foundBox = null; emptyRow = null
        rows.clear(); levels.clear()
        nfcOffShown = false
        afterReady = null
        body.removeAllViews()
        when (s) {
            Step.HOME -> { home(); reveal() }
            Step.METHOD -> { method(); reveal() }
            Step.QR_ROLE -> { qrRole(); reveal() }
            Step.NFC_ROLE -> { nfcRole(); reveal() }
            Step.QR_SHOW -> ensureReady { qrShow() }
            Step.QR_SEEK -> ensureReady { scanLauncher.launch(Intent(this, QrScanActivity::class.java)) }
            Step.NFC_SEND -> ensureReady { nfcTouch(true) }
            Step.NFC_READ -> ensureReady { nfcTouch(false) }
            Step.SEARCH -> ensureReady { search() }
        }
    }

    private fun ensureReady(then: () -> Unit) {
        val at = step
        afterReady = { if (step == at) { then(); reveal() } }
        ready()
    }

    private fun ready() {
        val then = afterReady ?: return
        if (!BtStore.hasPermissions(this)) { permLauncher.launch(BtStore.permissions()); return }
        if (!BtLink.bluetoothOn(this)) {
            runCatching { enableLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) }
                .onFailure { PopupHelper.show(this, getString(R.string.bt_turn_on)) }
            return
        }
        afterReady = null
        then()
    }

    private fun reveal() {
        for (i in 0 until body.childCount) {
            val c = body.getChildAt(i)
            c.alpha = 0f
            c.translationY = 16 * dp
            c.animate().alpha(1f).translationY(0f).setStartDelay(30L + i * 40L).setDuration(320)
                .setInterpolator(ease).start()
        }
    }

    private fun link(mode: BtLinkView.Mode, badge: Int) = BtLinkView(this).apply {
        setColors(cPrimary, cAccent)
        setBadge(badge)
        this.mode = mode
    }

    private fun drawn(drawing: IconDrawView.Drawing) = IconDrawView(this).apply {
        setColors(cPrimary, cAccent)
        setDrawing(drawing)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun header(art: View?, title: String, desc: String?, artHeight: Int = 150): TextView {
        art?.let { body.addView(it, LinearLayout.LayoutParams(-1, (artHeight * dp).toInt()).apply { topMargin = (4 * dp).toInt() }) }
        val t = TextView(this).apply {
            text = title
            textSize = 22f; setTextColor(cPrimary); typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding((8 * dp).toInt(), (12 * dp).toInt(), (8 * dp).toInt(), 0)
        }
        body.addView(t)
        if (desc != null) body.addView(TextView(this).apply {
            text = desc
            textSize = 14.5f; setTextColor(cSecondary); gravity = Gravity.CENTER
            setLineSpacing(2 * dp, 1f)
            setPadding((10 * dp).toInt(), (8 * dp).toInt(), (10 * dp).toInt(), 0)
        })
        space(20)
        return t
    }

    private fun home() {
        if (!BtStore.supported(this)) {
            header(drawn(IconDrawView.bluetooth(this)), getString(R.string.bt_title), getString(R.string.bt_unsupported))
            return
        }
        val peer = BtStore.peer(this, hash) ?: return
        hero = link(BtLinkView.Mode.SEARCHING, R.drawable.ic_bluetooth)
        heroTitle = header(hero, "", getString(R.string.bt_paired_on,
            DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(peer.pairedAt))))
        updateHome()
        val card = card()
        card.addView(row(R.drawable.ic_chat, getString(R.string.bt_open_chat), null) { openChat() })
        card.addView(divider())
        card.addView(row(R.drawable.ic_qr_code, getString(R.string.bt_pair_again), null) { show(Step.METHOD) })
        body.addView(card)
        space(14)
        val danger = card()
        danger.addView(row(R.drawable.ic_delete, getString(R.string.bt_unpair), null, 0xFFFF4444.toInt()) {
            ConfirmSheet.show(this, R.drawable.ic_bluetooth, 0xFFFF4444.toInt(), getString(R.string.bt_unpair),
                getString(R.string.bt_unpair_msg), getString(R.string.bt_unpair), R.drawable.ic_delete, onConfirm = {
                    BtLink.unpair(hash)
                    finish()
                })
        })
        body.addView(danger)
    }

    private fun updateHome() {
        val h = hero ?: return
        val peer = BtStore.peer(this, hash) ?: return
        val m = when {
            !peer.active || !BtLink.bluetoothOn(this) -> BtLinkView.Mode.OFF
            BtLink.isConnected(hash) -> BtLinkView.Mode.LINKED
            else -> BtLinkView.Mode.SEARCHING
        }
        h.mode = m
        heroTitle?.text = getString(when (m) {
            BtLinkView.Mode.LINKED -> R.string.bt_home_connected
            BtLinkView.Mode.SEARCHING -> R.string.bt_home_searching
            else -> R.string.bt_home_off
        }, name)
    }

    private fun openChat() {
        startActivity(BtChatActivity.intent(this, hash).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
    }

    private fun method() {
        if (!BtStore.supported(this)) {
            header(drawn(IconDrawView.bluetooth(this)), getString(R.string.bt_title), getString(R.string.bt_unsupported))
            return
        }
        if (paired()) header(link(BtLinkView.Mode.IDLE, R.drawable.ic_bluetooth), getString(R.string.bt_method_title), getString(R.string.bt_method_hint))
        else {
            header(drawn(IconDrawView.bluetooth(this)), getString(R.string.bt_title), getString(R.string.bt_intro))
            heading(getString(R.string.bt_method_title))
        }
        val card = card()
        card.addView(row(R.drawable.ic_qr_code, getString(R.string.bt_method_qr), getString(R.string.bt_method_qr_desc)) {
            show(Step.QR_ROLE)
        })
        if (NfcAdapter.getDefaultAdapter(this) != null) {
            card.addView(divider())
            card.addView(row(R.drawable.ic_nfc, getString(R.string.bt_method_nfc), getString(R.string.bt_method_nfc_desc)) {
                show(Step.NFC_ROLE)
            })
        }
        card.addView(divider())
        card.addView(row(R.drawable.ic_search, getString(R.string.bt_method_search), getString(R.string.bt_method_search_desc)) {
            show(Step.SEARCH)
        })
        body.addView(card)
    }

    private fun qrRole() {
        header(link(BtLinkView.Mode.IDLE, R.drawable.ic_qr_code), getString(R.string.bt_method_qr), getString(R.string.bt_method_qr_desc))
        val card = card()
        card.addView(row(R.drawable.ic_qr_code, getString(R.string.bt_qr_show), null) { show(Step.QR_SHOW) })
        card.addView(divider())
        card.addView(row(R.drawable.ic_camera, getString(R.string.bt_qr_scan), null) { show(Step.QR_SEEK) })
        body.addView(card)
    }

    private fun qrShow() {
        val nonce = BtLink.newCode()
        val size = (240 * dp).toInt()
        val bmp = StyledQr.generate(BtPairCode.encode(myHash, nonce), size)
        body.addView(FrameLayout(this).apply {
            background = ThemeUi.rounded(context, 0xFFFFFFFF.toInt(), 22f)
            val p = (14 * dp).toInt(); setPadding(p, p, p, p)
            addView(ImageView(context).apply {
                setImageBitmap(bmp)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, FrameLayout.LayoutParams(size, size))
        }, LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = (8 * dp).toInt() })
        header(null, getString(R.string.bt_qr_show), getString(R.string.bt_qr_show_hint, name))
        loader()
        BtLink.showCode(hash, nonce)
    }

    private fun useCode(raw: String) {
        val code = BtPairCode.decode(raw)
        if (code == null) { PopupHelper.show(this, getString(R.string.bt_qr_invalid)); show(Step.QR_ROLE); return }
        if (code.first != hash) { PopupHelper.show(this, getString(R.string.bt_qr_wrong)); show(Step.QR_ROLE); return }
        body.removeAllViews()
        header(link(BtLinkView.Mode.SEARCHING, R.drawable.ic_qr_code), getString(R.string.bt_connecting), null)
        loader()
        reveal()
        BtLink.seekCode(hash, code.second)
    }

    private fun nfcRole() {
        val adapter = NfcAdapter.getDefaultAdapter(this)
        val art = link(BtLinkView.Mode.APPROACH, R.drawable.ic_nfc)
        if (adapter == null) {
            header(art, getString(R.string.bt_method_nfc), getString(R.string.bt_nfc_missing))
            return
        }
        if (!adapter.isEnabled) {
            nfcOffShown = true
            header(art, getString(R.string.bt_method_nfc), getString(R.string.bt_nfc_off))
            body.addView(button(getString(R.string.bt_nfc_settings)) {
                runCatching { startActivity(Intent(android.provider.Settings.ACTION_NFC_SETTINGS)) }
            })
            return
        }
        header(art, getString(R.string.bt_method_nfc), getString(R.string.bt_qr_role))
        val card = card()
        card.addView(row(R.drawable.ic_nfc, getString(R.string.bt_nfc_send), getString(R.string.bt_nfc_send_desc)) {
            show(Step.NFC_SEND)
        })
        card.addView(divider())
        card.addView(row(R.drawable.ic_new_phone, getString(R.string.bt_nfc_receive), getString(R.string.bt_nfc_receive_desc)) {
            show(Step.NFC_READ)
        })
        body.addView(card)
    }

    private fun nfcTouch(send: Boolean) {
        val adapter = NfcAdapter.getDefaultAdapter(this)
        if (adapter == null || !adapter.isEnabled) { show(Step.NFC_ROLE); return }
        hero = link(BtLinkView.Mode.APPROACH, R.drawable.ic_nfc)
        heroTitle = header(hero, getString(R.string.bt_nfc_touch),
            getString(if (send) R.string.bt_nfc_send_hint else R.string.bt_nfc_read_hint, name))
        loader()
        startNfc()
    }

    private fun startNfc() {
        val adapter = NfcAdapter.getDefaultAdapter(this) ?: return
        if (!adapter.isEnabled) return
        when (step) {
            Step.NFC_READ -> {
                if (readerOn) return
                val flags = NfcAdapter.FLAG_READER_NFC_A or NfcAdapter.FLAG_READER_NFC_B or
                    NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK or NfcAdapter.FLAG_READER_NO_PLATFORM_SOUNDS
                runCatching {
                    adapter.enableReaderMode(this, { tag -> readTag(tag) }, flags,
                        Bundle().apply { putInt(NfcAdapter.EXTRA_READER_PRESENCE_CHECK_DELAY, 500) })
                    readerOn = true
                }
            }
            Step.NFC_SEND -> {
                if (BtPairCode.nfcPayload == null) {
                    val nonce = BtLink.newCode()
                    BtPairCode.nfcPayload = BtPairCode.encode(myHash, nonce)
                    BtLink.showCode(hash, nonce)
                }
                if (!preferredOn) runCatching {
                    CardEmulation.getInstance(adapter).setPreferredService(this, ComponentName(this, NfcContactService::class.java))
                    preferredOn = true
                }
            }
            else -> {}
        }
    }

    private fun stopNfc() {
        val adapter = NfcAdapter.getDefaultAdapter(this)
        if (readerOn) {
            runCatching { adapter?.disableReaderMode(this) }
            readerOn = false
        }
        if (preferredOn) {
            runCatching { adapter?.let { CardEmulation.getInstance(it).unsetPreferredService(this) } }
            preferredOn = false
        }
    }

    private fun readTag(tag: android.nfc.Tag) {
        val iso = IsoDep.get(tag) ?: return
        val payload = runCatching {
            iso.timeout = 5000
            iso.connect()
            val select = byteArrayOf(0x00, 0xA4.toByte(), 0x04, 0x00, AID.size.toByte()) + AID + byteArrayOf(0x00)
            val resp = iso.transceive(select)
            iso.close()
            if (resp == null || resp.size < 2) null
            else if ((resp[resp.size - 2].toInt() and 0xFF) == 0x90 && resp[resp.size - 1].toInt() == 0)
                String(resp.copyOfRange(0, resp.size - 2), Charsets.UTF_8)
            else ""
        }.getOrNull() ?: return
        runOnUiThread {
            if (step != Step.NFC_READ) return@runOnUiThread
            val code = BtPairCode.decode(payload)
            when {
                code == null -> PopupHelper.show(this, getString(R.string.bt_nfc_other))
                code.first != hash -> PopupHelper.show(this, getString(R.string.bt_qr_wrong))
                else -> {
                    stopNfc()
                    hero?.mode = BtLinkView.Mode.SEARCHING
                    heroTitle?.text = getString(R.string.bt_connecting)
                    BtLink.seekCode(hash, code.second)
                }
            }
        }
    }

    private fun search() {
        val r = BtRadarView(this).apply { setColors(cPrimary, cAccent) }
        radar = r
        header(r, getString(R.string.bt_method_search), getString(R.string.bt_search_hint), artHeight = 190)
        heading(getString(R.string.bt_my_device))
        val me = card()
        me.addView(row(R.drawable.ic_new_phone, BtStore.deviceName(this),
            getString(R.string.bt_key, BtCrypto.fingerprint(E2EManager.getMyPublicKey(this))), onClick = null))
        body.addView(me)
        note(getString(R.string.bt_compare_hint))
        heading(getString(R.string.bt_nearby))
        val box = card()
        foundBox = box
        body.addView(box)
        renderFound(BtLink.currentFound())
        BtLink.setSearch(true)
        main.postDelayed(tick, 3000L)
    }

    private fun levelFor(h: String, rssi: Int): Int {
        val l = when (levels[h]) {
            3 -> if (rssi < -84) 1 else if (rssi < -69) 2 else 3
            2 -> if (rssi >= -61) 3 else if (rssi < -84) 1 else 2
            1 -> if (rssi >= -61) 3 else if (rssi >= -76) 2 else 1
            else -> if (rssi >= -65) 3 else if (rssi >= -80) 2 else 1
        }
        levels[h] = l
        return l
    }

    private fun renderFound(list: List<BtLink.Found>) {
        val box = foundBox ?: return
        val seen = list.map { it.hash }.toSet()
        for (gone in rows.keys.filter { it !in seen }) {
            val row = rows.remove(gone) ?: continue
            levels.remove(gone)
            row.wrap.animate().alpha(0f).setDuration(220).withEndAction { box.removeView(row.wrap); fixDividers() }.start()
        }
        radar?.setPeers(list.map { it.hash to levelFor(it.hash, it.rssi) })
        if (list.isEmpty() && rows.isEmpty()) {
            if (emptyRow == null) {
                val e = emptyState()
                emptyRow = e
                box.addView(e)
            }
            return
        }
        emptyRow?.let { box.removeView(it) }
        emptyRow = null
        for (f in list) {
            val level = levels[f.hash] ?: 1
            val sub = subFor(f)
            val existing = rows[f.hash]
            if (existing != null) {
                if (existing.sub.text.toString() != sub) existing.sub.text = sub
                existing.signal.level = level
                existing.signal.contentDescription = signalText(level)
                continue
            }
            val fr = foundRow(f.hash, sub, level)
            rows[f.hash] = fr
            box.addView(fr.wrap)
            fr.wrap.alpha = 0f
            fr.wrap.translationY = 10 * dp
            fr.wrap.animate().alpha(1f).translationY(0f).setDuration(280).setInterpolator(ease).start()
        }
        fixDividers()
    }

    private fun fixDividers() {
        rows.values.forEachIndexed { i, r -> r.divider.visibility = if (i == 0) View.GONE else View.VISIBLE }
    }

    private fun subFor(f: BtLink.Found): String {
        val key = BtCrypto.fingerprint(PeerKeyCache.getKey(this, f.hash))
        return f.name?.let { getString(R.string.bt_found_sub, it, key) } ?: getString(R.string.bt_key, key)
    }

    private fun signalText(level: Int) = getString(when (level) {
        3 -> R.string.bt_signal_good
        2 -> R.string.bt_signal_fair
        else -> R.string.bt_signal_weak
    })

    private fun nameOf(h: String) = ContactCache.getName(this, h) ?: getString(R.string.user_generic)

    private fun foundRow(peer: String, sub: String, level: Int): FoundRow {
        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val div = divider()
        wrap.addView(div)
        val signal = BtSignalView(this).apply {
            setColor(cAccent)
            this.level = level
            contentDescription = signalText(level)
        }
        val r = row(R.drawable.ic_new_phone, nameOf(peer), sub, trailing = signal, onClick = { requestPeer(peer) })
        wrap.addView(r)
        val subView = (r.getChildAt(1) as LinearLayout).getChildAt(1) as TextView
        return FoundRow(wrap, div, subView, signal)
    }

    private fun emptyState() = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding((14 * dp).toInt(), (14 * dp).toInt(), (14 * dp).toInt(), (14 * dp).toInt())
        addView(SineProgressRing(context).apply {
            color = cAccent; disc = 0; showCancel = false; isClickable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams((32 * dp).toInt(), (32 * dp).toInt()).apply { marginEnd = (14 * dp).toInt() })
        addView(TextView(context).apply {
            text = getString(R.string.bt_search_empty); textSize = 14.5f; setTextColor(cSecondary)
        })
    }

    private fun requestPeer(peer: String) {
        if (BtLink.isConnecting(peer)) return
        if (!BtLink.request(peer)) return
        sheet?.close()
        waitingFor = peer
        requestFrom = null
        sheet = BtCodeSheet(this, getString(R.string.bt_waiting_title), getString(R.string.bt_connecting), null,
            null, getString(R.string.cancel), onPositive = {}, onNegative = {
                BtLink.cancelRequest(peer)
                waitingFor = null
                sheet = null
            }).also { it.show() }
    }

    private fun showCode(peer: String, sas: String) {
        val s = sheet ?: return
        if (waitingFor != peer) return
        s.setMessage(getString(R.string.bt_waiting_check, nameOf(peer)))
        s.setCode(sas)
    }

    private fun askRequest(req: BtLink.Request) {
        sheet?.close()
        requestFrom = req.hash
        waitingFor = null
        sheet = BtCodeSheet(this, getString(R.string.bt_request_title), getString(R.string.bt_request_check, nameOf(req.hash)),
            req.sas, getString(R.string.bt_accept), getString(R.string.bt_reject),
            onPositive = { req.decide(true); sheet = null },
            onNegative = { req.decide(false); requestFrom = null; sheet = null }).also { it.show() }
    }

    private fun requestGone(peer: String) {
        if (requestFrom != peer) return
        requestFrom = null
        sheet?.close()
        sheet = null
        PopupHelper.show(this, getString(R.string.bt_request_gone))
    }

    private fun onPairedWith(peer: String) {
        sheet?.close()
        sheet = null
        waitingFor = null
        requestFrom = null
        PopupHelper.showSuccess(this, getString(R.string.bt_paired, nameOf(peer).takeIf { peer != hash } ?: name))
        if (peer != hash) { show(Step.METHOD); return }
        show(Step.HOME)
        openChat()
    }

    private fun failed(code: Int) {
        if (step == Step.HOME || step == Step.METHOD || step == Step.QR_ROLE || step == Step.NFC_ROLE) return
        sheet?.close()
        sheet = null
        waitingFor = null
        PopupHelper.showError(this, getString(when (code) {
            BtLink.FAIL_BLUETOOTH_OFF -> R.string.bt_turn_on
            BtLink.FAIL_REJECTED -> R.string.bt_failed_rejected
            BtLink.FAIL_NO_KEY -> R.string.bt_failed_key
            BtLink.FAIL_UNSUPPORTED -> R.string.bt_unsupported
            else -> R.string.bt_failed_connect
        }))
        when (step) {
            Step.QR_SEEK -> show(Step.QR_ROLE)
            Step.NFC_SEND, Step.NFC_READ -> show(step)
            Step.SEARCH -> if (code == BtLink.FAIL_BLUETOOTH_OFF) show(Step.METHOD)
            else -> {}
        }
    }

    private fun note(text: String) {
        body.addView(TextView(this).apply {
            this.text = text
            textSize = 13.5f; setTextColor(cSecondary)
            setLineSpacing(2 * dp, 1f)
            setPadding((8 * dp).toInt(), (10 * dp).toInt(), (8 * dp).toInt(), (6 * dp).toInt())
        })
    }

    private fun heading(text: String) {
        body.addView(TextView(this).apply {
            this.text = text
            textSize = 15f; setTextColor(cPrimary); typeface = Typeface.DEFAULT_BOLD
            setPadding((8 * dp).toInt(), (14 * dp).toInt(), (8 * dp).toInt(), (8 * dp).toInt())
        })
    }

    private fun space(h: Int) {
        body.addView(View(this), LinearLayout.LayoutParams(-1, (h * dp).toInt()))
    }

    private fun loader() {
        body.addView(SineProgressRing(this).apply {
            color = cAccent; disc = 0; showCancel = false; isClickable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams((44 * dp).toInt(), (44 * dp).toInt()).apply {
            gravity = Gravity.CENTER_HORIZONTAL
        })
    }

    private fun button(text: String, onClick: () -> Unit) = TextView(this).apply {
        this.text = text
        textSize = 16f; setTextColor(ThemeUi.onAccent(context)); typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        background = GradientDrawable().apply { cornerRadius = 26 * dp; setColor(cAccent) }
        val pv = (15 * dp).toInt(); setPadding((20 * dp).toInt(), pv, (20 * dp).toInt(), pv)
        isClickable = true
        setOnClickListener { onClick() }
    }

    private fun row(
        icon: Int, title: String, sub: String?, tint: Int? = null,
        trailing: View? = null, selected: Boolean = false, onClick: (() -> Unit)?
    ) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding((14 * dp).toInt(), (13 * dp).toInt(), (12 * dp).toInt(), (13 * dp).toInt())
        val c = tint ?: cAccent
        if (onClick != null) {
            background = ContextCompat.getDrawable(this@BtSetupActivity, R.drawable.bg_menu_ripple)
            isClickable = true
            setOnClickListener { onClick() }
        }
        addView(ImageView(context).apply {
            setImageResource(icon); setColorFilter(c)
            background = GradientDrawable().apply { cornerRadius = 13 * dp; setColor((c and 0x00FFFFFF) or 0x24000000) }
            val p = (9 * dp).toInt(); setPadding(p, p, p, p)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams((42 * dp).toInt(), (42 * dp).toInt()).apply { marginEnd = (14 * dp).toInt() })
        val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        col.addView(TextView(context).apply { text = title; textSize = 15.5f; setTextColor(tint ?: cPrimary) })
        if (sub != null) col.addView(TextView(context).apply {
            text = sub; textSize = 13f; setTextColor(cSecondary)
            setPadding(0, (2 * dp).toInt(), 0, 0)
        })
        addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        if (trailing != null) addView(trailing, LinearLayout.LayoutParams((24 * dp).toInt(), (24 * dp).toInt()).apply {
            marginStart = (8 * dp).toInt(); marginEnd = (4 * dp).toInt()
        })
        if (selected) addView(ImageView(context).apply {
            setImageResource(R.drawable.ic_check); setColorFilter(cAccent)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams((22 * dp).toInt(), (22 * dp).toInt()))
        else if (onClick != null) addView(ImageView(context).apply {
            setImageResource(R.drawable.ic_chevron_right); setColorFilter((cSecondary and 0x00FFFFFF) or 0xAA000000.toInt())
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams((20 * dp).toInt(), (20 * dp).toInt()))
        if (selected) contentDescription = "$title, ${getString(R.string.bt_selected)}"
    }

    private fun card() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = ThemeUi.rounded(context, cCard, 18f)
        clipToOutline = true
    }

    private fun divider() = View(this).apply {
        setBackgroundColor(ThemeUi.divider(context))
        layoutParams = LinearLayout.LayoutParams(-1, (1 * dp).toInt().coerceAtLeast(1)).apply {
            marginStart = (70 * dp).toInt()
        }
    }
}
