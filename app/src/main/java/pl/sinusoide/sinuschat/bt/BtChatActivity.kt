package pl.sinusoide.sinuschat.bt

import android.bluetooth.BluetoothAdapter
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.PopupMenu
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import pl.sinusoide.sinuschat.R
import pl.sinusoide.sinuschat.crypto.DbKeyManager
import pl.sinusoide.sinuschat.data.MessageEntity
import pl.sinusoide.sinuschat.data.SinusChatDatabase
import pl.sinusoide.sinuschat.messenger.ContactProfileActivity
import pl.sinusoide.sinuschat.messenger.MessageAdapter
import pl.sinusoide.sinuschat.setup.SetupActivity
import pl.sinusoide.sinuschat.ui.DayDividerDecoration
import pl.sinusoide.sinuschat.ui.ThemeUi
import pl.sinusoide.sinuschat.util.AppExecutor
import pl.sinusoide.sinuschat.util.AvatarHelper
import pl.sinusoide.sinuschat.util.ChatTheme
import pl.sinusoide.sinuschat.util.ContactCache
import pl.sinusoide.sinuschat.util.LastSeenText
import pl.sinusoide.sinuschat.util.LocaleManager
import pl.sinusoide.sinuschat.util.PopupHelper
import pl.sinusoide.sinuschat.util.ThemeManager

class BtChatActivity : AppCompatActivity() {

    companion object {
        private const val EXTRA_HASH = "bt_hash"
        @Volatile var pendingOpenSearch = false
        fun intent(ctx: Context, hash: String): Intent =
            Intent(ctx, BtChatActivity::class.java).putExtra(EXTRA_HASH, hash)
    }

    private lateinit var hash: String
    private lateinit var myHash: String
    private lateinit var conv: String
    private lateinit var name: String
    private lateinit var adapter: MessageAdapter
    private lateinit var recycler: RecyclerView
    private lateinit var input: EditText
    private lateinit var status: TextView
    private lateinit var nameView: TextView
    private lateinit var avatarImage: ImageView
    private lateinit var searchBar: View
    private lateinit var searchInput: EditText
    private lateinit var searchClose: ImageButton
    private lateinit var send: ImageButton
    private var dayDivider: DayDividerDecoration? = null
    private var allMessages: List<MessageEntity> = emptyList()
    private var searching = false
    private var lastReadSent = 0L
    private var resumed = false
    private var askedPermission = false
    private var askedEnable = false
    private var appliedTheme: String? = null
    private var appliedCustomAt = 0L
    private var avatarKey: String? = null
    private val ticker = Handler(Looper.getMainLooper())

    private val tick = object : Runnable {
        override fun run() {
            updateStatus()
            ticker.postDelayed(this, 30_000L)
        }
    }

    private val listener = object : BtLink.Listener {
        override fun onState() { updateStatus() }
    }

    private val permLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (BtStore.hasPermissions(this)) activate()
        else PopupHelper.show(this, getString(R.string.bt_need_permission))
    }

    private val enableLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        activate()
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleManager.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        hash = intent.getStringExtra(EXTRA_HASH).orEmpty()
        myHash = SetupActivity.getUserPhoneHash(this)
        if (hash.isEmpty() || myHash.isEmpty() || DbKeyManager.needsPinUnlock(this)) {
            super.onCreate(null)
            finish()
            return
        }
        ThemeManager.applyTheme(this)
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_chat)
        if (pl.sinusoide.sinuschat.util.PrivacySettings.isCaptureBlockEnabled(this)) {
            window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        }
        supportActionBar?.hide()
        conv = BtStore.separateConv(myHash, hash)
        name = currentName()
        BtLink.init(this)

        val statusSpacer = findViewById<View>(R.id.status_bar_spacer)
        val navSpacer = findViewById<View>(R.id.nav_bar_spacer)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.chat_root)) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            statusSpacer.layoutParams = statusSpacer.layoutParams.apply { height = bars.top }
            if (ime.bottom > bars.bottom) {
                v.updatePadding(bottom = ime.bottom)
                navSpacer.layoutParams = navSpacer.layoutParams.apply { height = 0 }
            } else {
                v.updatePadding(bottom = 0)
                navSpacer.layoutParams = navSpacer.layoutParams.apply { height = bars.bottom }
            }
            WindowInsetsCompat.CONSUMED
        }

        listOf(R.id.btn_chat_walkie, R.id.btn_chat_call, R.id.btn_chat_video, R.id.btn_chat_more, R.id.btn_attach,
            R.id.selection_toolbar, R.id.search_container, R.id.undo_bar, R.id.reply_bar,
            R.id.attach_preview_scroll, R.id.link_preview_draft, R.id.chat_blocked_bar,
            R.id.chat_request_bar, R.id.chat_disappearing_bar).forEach { findViewById<View>(it)?.visibility = View.GONE }

        nameView = findViewById(R.id.chat_toolbar_name)
        status = findViewById(R.id.chat_toolbar_status)
        avatarImage = findViewById(R.id.chat_toolbar_avatar_image)
        val avatarLetter = findViewById<TextView>(R.id.chat_toolbar_avatar_letter)
        avatarLetter.visibility = View.GONE
        avatarImage.visibility = View.VISIBLE
        avatarImage.clipToOutline = true
        nameView.text = name
        loadAvatar()
        val openProfile = View.OnClickListener { openProfile() }
        nameView.setOnClickListener(openProfile)
        avatarImage.setOnClickListener(openProfile)
        avatarLetter.setOnClickListener(openProfile)
        status.setOnClickListener(openProfile)
        findViewById<ImageButton>(R.id.btn_chat_back).setOnClickListener { finish() }

        input = findViewById(R.id.chat_input)
        input.hint = getString(R.string.bt_input_hint)
        send = findViewById(R.id.btn_send_message)
        send.setImageResource(R.drawable.ic_send)
        send.contentDescription = getString(R.string.action_send)
        send.setOnClickListener { sendText() }

        searchBar = findViewById(R.id.search_container)
        searchInput = findViewById(R.id.search_input)
        searchClose = findViewById(R.id.btn_search_close)
        searchClose.setOnClickListener { hideSearch() }
        searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) { if (searching) filter(s?.toString().orEmpty()) }
        })
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { if (searching) hideSearch() else finish() }
        })

        recycler = findViewById(R.id.chat_recycler)
        adapter = MessageAdapter(myHash, conv, onLongPress = { item, anchor -> showMenu(item, anchor) })
        recycler.layoutManager = LinearLayoutManager(this).apply { stackFromEnd = true }
        recycler.adapter = adapter
        dayDivider = DayDividerDecoration(this) { pos -> adapter.currentList.getOrNull(pos)?.timestampMs }
            .also { recycler.addItemDecoration(it) }
        adapter.registerAdapterDataObserver(object : RecyclerView.AdapterDataObserver() {
            override fun onChanged() { recycler.post { recycler.invalidateItemDecorations() } }
            override fun onItemRangeInserted(positionStart: Int, itemCount: Int) { recycler.post { recycler.invalidateItemDecorations() } }
            override fun onItemRangeRemoved(positionStart: Int, itemCount: Int) { recycler.post { recycler.invalidateItemDecorations() } }
            override fun onItemRangeMoved(fromPosition: Int, toPosition: Int, itemCount: Int) { recycler.post { recycler.invalidateItemDecorations() } }
        })
        SinusChatDatabase.getInstance(this).messageDao().observeMessages(conv).observe(this) { list ->
            allMessages = list
            if (searching && searchInput.text.isNotBlank()) filter(searchInput.text.toString())
            else adapter.submitList(list) { if (list.isNotEmpty()) recycler.scrollToPosition(list.size - 1) }
            sendRead(list)
        }
        applyChatTheme()
        updateStatus()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
    }

    private fun currentName(): String = ContactCache.getName(this, hash) ?: getString(R.string.user_generic)

    private fun loadAvatar() {
        val url = ContactCache.getAvatarUrl(this, hash)
        val key = (url ?: "") + "|" + name
        if (key == avatarKey) return
        avatarKey = key
        val color = AvatarHelper.getContactColor(this, hash)
        if (url.isNullOrEmpty()) {
            AvatarHelper.setLetterAvatar(this, avatarImage, name, color)
            return
        }
        com.bumptech.glide.Glide.with(this).load(url).circleCrop()
            .into(object : com.bumptech.glide.request.target.CustomTarget<android.graphics.drawable.Drawable>() {
                override fun onResourceReady(r: android.graphics.drawable.Drawable,
                                             t: com.bumptech.glide.request.transition.Transition<in android.graphics.drawable.Drawable>?) {
                    avatarImage.setImageDrawable(r)
                }
                override fun onLoadCleared(p: android.graphics.drawable.Drawable?) {}
                override fun onLoadFailed(e: android.graphics.drawable.Drawable?) {
                    if (!isDestroyed) AvatarHelper.setLetterAvatar(this@BtChatActivity, avatarImage, name, color)
                }
            })
    }

    private fun openProfile() {
        startActivity(Intent(this, ContactProfileActivity::class.java)
            .putExtra("otherUserHash", hash)
            .putExtra("otherUserName", name)
            .putExtra("conversationId", conv)
            .putExtra("bt", true))
    }

    private fun activate() {
        if (isFinishing || isDestroyed || !BtStore.supported(this)) return
        val peer = BtStore.peer(this, hash) ?: return
        if (!peer.paired) return
        if (!BtStore.hasPermissions(this)) {
            if (!askedPermission) { askedPermission = true; permLauncher.launch(BtStore.permissions()) }
            updateStatus()
            return
        }
        if (!BtLink.bluetoothOn(this)) {
            if (!askedEnable) {
                askedEnable = true
                runCatching { enableLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) }
            }
            updateStatus()
            return
        }
        if (!peer.active) BtStore.setActive(this, hash, true)
        BtService.sync(this)
        updateStatus()
    }

    private fun sendText() {
        val text = input.text.toString().trim()
        if (text.isEmpty()) return
        input.text.clear()
        if (searching) hideSearch()
        BtSender.send(this, myHash, hash, text)
    }

    private fun sendRead(list: List<MessageEntity>) {
        if (!resumed) return
        val last = list.lastOrNull { it.senderHash == hash }?.timestampMs ?: return
        if (last <= lastReadSent) return
        lastReadSent = last
        AppExecutor.io { BtLink.sendRead(hash, last) }
    }

    private fun showMenu(item: MessageEntity, anchor: View) {
        val menu = PopupMenu(this, anchor)
        menu.menu.add(0, 1, 0, getString(R.string.copy_message))
        menu.menu.add(0, 2, 1, getString(R.string.delete))
        menu.setOnMenuItemClickListener {
            when (it.itemId) {
                1 -> {
                    getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("", item.text))
                    PopupHelper.show(this, getString(R.string.copied))
                }
                2 -> AppExecutor.io { SinusChatDatabase.getInstance(this).messageDao().deleteById(item.id) }
            }
            true
        }
        menu.show()
    }

    private fun filter(query: String) {
        if (query.isBlank()) { adapter.submitList(allMessages); return }
        adapter.submitList(allMessages.filter { it.text.contains(query, ignoreCase = true) })
    }

    private fun showSearch() {
        if (searching) return
        searching = true
        searchBar.animate().cancel()
        searchBar.alpha = 1f
        searchBar.visibility = View.VISIBLE
        searchClose.rotation = 180f; searchClose.alpha = 0f
        searchBar.post {
            if (!searching) return@post
            if (searchBar.isAttachedToWindow && searchBar.width > 0) {
                val cx = searchBar.width - searchBar.height / 2
                android.view.ViewAnimationUtils.createCircularReveal(searchBar, cx, searchBar.height / 2, 0f,
                    kotlin.math.hypot(searchBar.width.toDouble(), searchBar.height.toDouble()).toFloat()).apply {
                    duration = 340L
                    interpolator = DecelerateInterpolator(1.6f)
                }.start()
            }
            searchClose.animate().rotation(0f).alpha(1f).setStartDelay(90).setDuration(300)
                .setInterpolator(DecelerateInterpolator()).start()
            searchInput.requestFocus()
            getSystemService(InputMethodManager::class.java)?.showSoftInput(searchInput, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    private fun hideSearch() {
        if (!searching) return
        searching = false
        getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(searchInput.windowToken, 0)
        searchBar.animate().cancel()
        searchBar.animate().alpha(0f).setDuration(180).withEndAction {
            if (searching) return@withEndAction
            searchBar.visibility = View.GONE
            searchBar.alpha = 1f
            searchInput.clearFocus()
            searchInput.text.clear()
            adapter.submitList(allMessages) { if (adapter.itemCount > 0) recycler.scrollToPosition(adapter.itemCount - 1) }
        }.start()
    }

    private fun updateStatus() {
        if (!::status.isInitialized || isDestroyed) return
        val seen = BtStore.peer(this, hash)?.seenAt ?: 0L
        when {
            BtLink.isConnected(hash) -> {
                status.text = getString(R.string.active_now)
                setStatusColor(true)
            }
            !BtLink.bluetoothOn(this) -> {
                status.text = getString(R.string.bt_turn_on)
                setStatusColor(false)
            }
            seen > 0 -> {
                LastSeenText.show(status, seen)
                setStatusColor(false)
            }
            else -> status.text = ""
        }
    }

    private fun setStatusColor(active: Boolean) {
        status.setTextColor(when {
            ThemeManager.isPaper(this) -> if (active) pl.sinusoide.sinuschat.ui.PaperUi.INK else 0xFF4A4A4A.toInt()
            active -> Color.parseColor("#2ECC71")
            else -> Color.parseColor("#9B9B9B")
        })
    }

    private fun applyChatTheme() {
        val choice = ChatTheme.effective(this, conv)
        val id = choice.id
        val stamp = choice.file?.lastModified() ?: 0L
        if (id == appliedTheme && stamp == appliedCustomAt) return
        appliedTheme = id
        appliedCustomAt = stamp
        val root = findViewById<View>(R.id.chat_root)
        val screen = root.parent as? View ?: return
        if (id == ChatTheme.NONE) {
            tintBars(null)
            tintSend(null)
            applyPalette(ChatTheme.paper(this))
            screen.background = null
            ThemeUi.attrOrNull(this, R.attr.sinuschat_background)?.let { root.setBackgroundColor(it) }
            return
        }
        val app = applicationContext
        ChatTheme.load {
            val bmp = ChatTheme.bitmap(app, choice.id, choice.file)
            val d = bmp?.let { ChatTheme.CoverDrawable(it, ChatTheme.print(app, choice.id)) }
            val tint = ChatTheme.tintOf(choice.id, bmp)
            AppExecutor.main {
                if (isFinishing || isDestroyed || appliedTheme != id) return@main
                if (d != null) {
                    screen.background = d; root.background = null; tintBars(tint); tintSend(tint)
                    applyPalette(ChatTheme.palette(this, id, tint))
                }
            }
        }
    }

    private fun applyPalette(p: ChatTheme.Palette?) {
        adapter.chatPalette = p
        dayDivider?.let {
            it.setPalette(p?.dayText, p?.dayScrim)
            recycler.invalidateItemDecorations()
        }
    }

    private fun tintBars(tint: Int?) {
        if (ThemeManager.isFlow(this) || ThemeManager.isPaper(this)) return
        val surface = ThemeUi.attrOrNull(this, R.attr.sinuschat_surface) ?: ThemeUi.card(this)
        val top = listOf<View>(findViewById(R.id.status_bar_spacer), findViewById(R.id.chat_toolbar))
        val bottom = listOf<View>(findViewById(R.id.chat_input_container), findViewById(R.id.nav_bar_spacer))
        if (tint == null) {
            (top + bottom).forEach { it.setBackgroundColor(surface) }
            return
        }
        val rgb = tint and 0x00FFFFFF
        fun glow(orientation: GradientDrawable.Orientation, a1: Int, a2: Int, a3: Int) =
            LayerDrawable(arrayOf(ColorDrawable(surface),
                GradientDrawable(orientation, intArrayOf(rgb or (a1 shl 24), rgb or (a2 shl 24), rgb or (a3 shl 24)))))
        top[0].background = glow(GradientDrawable.Orientation.LEFT_RIGHT, 0x30, 0x14, 0x40)
        top[1].background = glow(GradientDrawable.Orientation.TL_BR, 0x40, 0x16, 0x4A)
        bottom[0].background = glow(GradientDrawable.Orientation.BR_TL, 0x40, 0x16, 0x4A)
        bottom[1].background = glow(GradientDrawable.Orientation.RIGHT_LEFT, 0x30, 0x14, 0x40)
    }

    private fun tintSend(tint: Int?) {
        if (tint == null || ThemeManager.isPaper(this)) {
            send.backgroundTintList = ColorStateList.valueOf(ThemeUi.accent(this))
            send.imageTintList = ColorStateList.valueOf(ThemeUi.onAccent(this))
            return
        }
        val color = tint or 0xFF000000.toInt()
        val icon = if (ColorUtils.calculateLuminance(color) > 0.55) 0xFF10202C.toInt() else Color.WHITE
        send.backgroundTintList = ColorStateList.valueOf(color)
        send.imageTintList = ColorStateList.valueOf(icon)
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        BtLink.visibleConv = conv
        BtLink.addListener(listener)
        BtNotify.cancel(this, conv)
        val fresh = currentName()
        if (fresh != name) { name = fresh; nameView.text = name }
        loadAvatar()
        applyChatTheme()
        activate()
        ticker.removeCallbacks(tick)
        ticker.post(tick)
        sendRead(allMessages)
        if (pendingOpenSearch) {
            pendingOpenSearch = false
            showSearch()
        }
    }

    override fun onPause() {
        resumed = false
        ticker.removeCallbacks(tick)
        if (BtLink.visibleConv == conv) BtLink.visibleConv = null
        BtLink.removeListener(listener)
        super.onPause()
    }
}
