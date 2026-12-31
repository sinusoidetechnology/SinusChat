package pl.sinusoide.sinuschat.decoy

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.bumptech.glide.signature.ObjectKey
import pl.sinusoide.sinuschat.R
import pl.sinusoide.sinuschat.ScreenLockActivity
import pl.sinusoide.sinuschat.bt.BtStore
import pl.sinusoide.sinuschat.messenger.GroupRepository
import pl.sinusoide.sinuschat.setup.SetupActivity
import pl.sinusoide.sinuschat.ui.ThemeColors
import pl.sinusoide.sinuschat.ui.ThemeUi
import pl.sinusoide.sinuschat.util.AppExecutor
import pl.sinusoide.sinuschat.util.AvatarHelper
import pl.sinusoide.sinuschat.util.ContactCache
import pl.sinusoide.sinuschat.util.ConversationCache
import pl.sinusoide.sinuschat.util.LocalChats
import pl.sinusoide.sinuschat.util.LocaleManager
import pl.sinusoide.sinuschat.util.PopupHelper
import pl.sinusoide.sinuschat.util.optStringOrNull

class DecoyChatsActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_EDIT = "edit"
    }

    private class Chat(val id: String, val name: String, val isGroup: Boolean, val other: String,
                       val avatar: String?, val color: String)

    private val tc by lazy { ThemeColors(this) }
    private val dp get() = resources.displayMetrics.density
    private fun px(v: Float) = (v * dp).toInt()

    private var chats: List<Chat> = emptyList()
    private val selected = LinkedHashSet<String>()
    private var edit = false
    private var busy = false
    private val adapter = ChatAdapter()
    private lateinit var action: TextView
    private lateinit var count: TextView

    private val pinLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == RESULT_OK) {
            setResult(RESULT_OK)
            finish()
        }
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleManager.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        edit = intent.getBooleanExtra(EXTRA_EDIT, false)
        savedInstanceState?.getStringArrayList("sel")?.let { selected.addAll(it) }
        buildUi()
        val restore = savedInstanceState != null
        AppExecutor.io {
            val list = load()
            val current = if (edit && !restore) Decoy.chats(applicationContext) else emptySet()
            AppExecutor.main {
                if (isFinishing || isDestroyed) return@main
                chats = list
                selected.addAll(current.filter { id -> list.any { it.id == id } })
                adapter.notifyDataSetChanged()
                updateCount()
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putStringArrayList("sel", ArrayList(selected))
    }

    private fun load(): List<Chat> {
        val me = SetupActivity.getUserPhoneHash(this)
        val arr = try { LocalChats.offline(this, me, ConversationCache.load(this)) } catch (_: Exception) { return emptyList() }
        val out = ArrayList<Chat>()
        val seen = HashSet<String>()
        for (i in 0 until arr.length()) {
            val j = arr.optJSONObject(i) ?: continue
            val id = j.optString("id")
            if (id.isEmpty() || id.startsWith(BtStore.CONV_PREFIX) || !seen.add(id)) continue
            val isGroup = j.optBoolean("is_group", false) || GroupRepository.isGroup(id)
            val other = if (isGroup) "" else j.optString("other_hash")
            val notes = pl.sinusoide.sinuschat.util.Notes.isNotes(id)
            if (!isGroup && !notes && other.isEmpty()) continue
            val name = if (notes) getString(R.string.notes_title) else if (isGroup) j.optStringOrNull("group_name") ?: getString(R.string.group)
                else ContactCache.bestName(this, other, j.optStringOrNull("other_name")).ifEmpty { getString(R.string.contact) }
            val avatar = if (isGroup) j.optStringOrNull("avatar_url")
                else ContactCache.getAvatarUrl(this, other)
                    ?: j.optStringOrNull("avatar_url")?.takeIf { !pl.sinusoide.sinuschat.crypto.ProfileCrypto.isEncryptedAvatar(it) }
            out += Chat(id, name, isGroup, other, avatar, j.optStringOrNull("group_avatar_color") ?: "#5288C1")
        }
        return out
    }

    private fun buildUi() {
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(tc.bg)
        }
        ViewCompat.setOnApplyWindowInsetsListener(column) { v, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(b.left, b.top, b.right, b.bottom)
            insets
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(6f), px(8f), px(12f), px(8f))
        }
        header.addView(ImageButton(this).apply {
            setImageResource(R.drawable.ic_back)
            background = RippleDrawable(ColorStateList.valueOf((tc.text and 0x00FFFFFF) or 0x22000000), null, null)
            setColorFilter(tc.text)
            setPadding(px(10f), px(10f), px(10f), px(10f))
            contentDescription = getString(R.string.back)
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(px(44f), px(44f)))
        header.addView(TextView(this).apply {
            text = getString(R.string.decoy_chats_title)
            textSize = 19f
            setTextColor(tc.text)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(px(6f), 0, 0, 0)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        column.addView(header, LinearLayout.LayoutParams(-1, -2))

        column.addView(TextView(this).apply {
            text = getString(R.string.decoy_chats_info)
            textSize = 14f
            setTextColor(tc.text2)
            setLineSpacing(0f, 1.15f)
            setPadding(px(20f), px(2f), px(20f), px(10f))
        }, LinearLayout.LayoutParams(-1, -2))

        val recycler = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@DecoyChatsActivity)
            adapter = this@DecoyChatsActivity.adapter
            clipToPadding = false
            setPadding(0, px(4f), 0, px(12f))
        }
        column.addView(recycler, LinearLayout.LayoutParams(-1, 0, 1f))

        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(20f), px(10f), px(14f), px(12f))
        }
        count = TextView(this).apply {
            textSize = 14f
            setTextColor(tc.text2)
        }
        bottom.addView(count, LinearLayout.LayoutParams(0, -2, 1f))
        action = TextView(this).apply {
            text = getString(if (edit) R.string.lock_save else R.string.next)
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(tc.onAccent)
            gravity = Gravity.CENTER
            background = RippleDrawable(ColorStateList.valueOf(0x33FFFFFF),
                GradientDrawable().apply { cornerRadius = 24 * dp; setColor(tc.accent) }, null)
            setPadding(px(26f), px(12f), px(26f), px(12f))
            setOnClickListener { proceed() }
        }
        bottom.addView(action, LinearLayout.LayoutParams(-2, -2))
        column.addView(bottom, LinearLayout.LayoutParams(-1, -2))
        setContentView(column)
        updateCount()
    }

    private fun updateCount() {
        count.text = getString(R.string.lock_decoy_chats_desc, selected.size)
    }

    private fun proceed() {
        if (busy) return
        val chosen = ArrayList(selected)
        if (!edit) {
            pinLauncher.launch(Intent(this, ScreenLockActivity::class.java)
                .putExtra(ScreenLockActivity.EXTRA_MODE, ScreenLockActivity.MODE_SET_DECOY)
                .putStringArrayListExtra(ScreenLockActivity.EXTRA_DECOY_CHATS, chosen))
            return
        }
        busy = true
        action.alpha = 0.5f
        val app = applicationContext
        AppExecutor.io {
            val ok = Decoy.setChats(app, chosen.toSet())
            AppExecutor.main {
                busy = false
                action.alpha = 1f
                if (isFinishing || isDestroyed) return@main
                if (ok) {
                    PopupHelper.showSuccess(this, getString(R.string.decoy_chats_saved))
                    setResult(RESULT_OK)
                    finish()
                } else {
                    PopupHelper.showError(this, getString(R.string.lock_decoy_failed))
                }
            }
        }
    }

    private fun toggle(c: Chat, holder: Holder) {
        if (busy) return
        if (!selected.remove(c.id)) selected.add(c.id)
        holder.itemView.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        holder.bind(c)
        updateCount()
    }

    private fun loadAvatar(img: ImageView, c: Chat, size: Int) {
        if (c.isGroup) {
            AvatarHelper.loadGroupAvatar(this, img, c.name, c.color, c.avatar, size, c.id)
            return
        }
        if (pl.sinusoide.sinuschat.util.Notes.isNotes(c.id)) {
            Glide.with(img).clear(img)
            img.setImageBitmap(AvatarHelper.notesBitmap(this, size))
            return
        }
        val letter = BitmapDrawable(resources, AvatarHelper.createLetterBitmap(
            AvatarHelper.initialOf(c.name), AvatarHelper.getContactColor(this, c.other), size))
        Glide.with(img).clear(img)
        val url = c.avatar
        if (url.isNullOrEmpty()) img.setImageDrawable(letter)
        else Glide.with(img).load(url).signature(ObjectKey(url)).circleCrop().placeholder(letter).error(letter).into(img)
    }

    private inner class Holder(val root: LinearLayout) : RecyclerView.ViewHolder(root) {
        val avatar = ImageView(this@DecoyChatsActivity)
        val name = TextView(this@DecoyChatsActivity).apply {
            textSize = 16f
            setTextColor(tc.text)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val sub = TextView(this@DecoyChatsActivity).apply {
            textSize = 13f
            setTextColor(tc.text2)
            maxLines = 1
        }
        val check = ImageView(this@DecoyChatsActivity)
        var chat: Chat? = null

        init {
            root.orientation = LinearLayout.HORIZONTAL
            root.gravity = Gravity.CENTER_VERTICAL
            root.setPadding(px(12f), px(9f), px(12f), px(9f))
            root.layoutParams = RecyclerView.LayoutParams(-1, -2).apply { setMargins(px(6f), px(1f), px(6f), px(1f)) }
            root.addView(avatar, LinearLayout.LayoutParams(px(46f), px(46f)))
            root.addView(LinearLayout(this@DecoyChatsActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(px(14f), 0, px(10f), 0)
                addView(name)
                addView(sub)
            }, LinearLayout.LayoutParams(0, -2, 1f))
            root.addView(check, LinearLayout.LayoutParams(px(26f), px(26f)))
            root.setOnClickListener { chat?.let { toggle(it, this) } }
        }

        fun bind(c: Chat) {
            val changed = chat !== c
            chat = c
            if (changed) {
                name.text = c.name
                sub.text = getString(R.string.group)
                sub.visibility = if (c.isGroup) View.VISIBLE else View.GONE
                loadAvatar(avatar, c, px(46f))
            }
            val isSel = c.id in selected
            root.isSelected = isSel
            root.contentDescription = c.name
            val mask = GradientDrawable().apply { cornerRadius = 18 * dp; setColor(Color.WHITE) }
            root.background = RippleDrawable(ColorStateList.valueOf((tc.text and 0x00FFFFFF) or 0x1A000000),
                GradientDrawable().apply {
                    cornerRadius = 18 * dp
                    setColor(if (isSel) (tc.accent and 0x00FFFFFF) or 0x26000000 else Color.TRANSPARENT)
                }, mask)
            check.setImageResource(if (isSel) R.drawable.ic_check else 0)
            check.setColorFilter(Color.WHITE)
            check.setPadding(px(4f), px(4f), px(4f), px(4f))
            check.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                if (isSel) setColor(tc.accent) else { setColor(Color.TRANSPARENT); setStroke(px(2f), tc.muted) }
            }
        }
    }

    private inner class ChatAdapter : RecyclerView.Adapter<Holder>() {
        override fun getItemCount() = chats.size
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Holder(LinearLayout(parent.context))
        override fun onBindViewHolder(holder: Holder, position: Int) = holder.bind(chats[position])
    }
}
