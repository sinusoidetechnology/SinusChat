package pl.sinusoide.sinuschat.messenger

import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import pl.sinusoide.sinuschat.R
import pl.sinusoide.sinuschat.util.AvatarHelper
import pl.sinusoide.sinuschat.util.Notes
import pl.sinusoide.sinuschat.util.PopupHelper

class NotesProfileActivity : AppCompatActivity() {

    private val tc by lazy { pl.sinusoide.sinuschat.ui.ThemeColors(this) }
    private val dp get() = resources.displayMetrics.density
    private var themePhotoCallback: ((Uri) -> Unit)? = null
    private val pickThemePhoto = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        val cb = themePhotoCallback
        themePhotoCallback = null
        if (uri != null) cb?.invoke(uri)
    }

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(pl.sinusoide.sinuschat.util.LocaleManager.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        pl.sinusoide.sinuschat.util.PrivacySettings.applyAntyView(this)
        buildUi()
    }

    private fun px(v: Int) = (v * dp).toInt()

    private fun buildUi() {
        val outer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(tc.bg)
        }
        ViewCompat.setOnApplyWindowInsetsListener(outer) { v, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val top = maxOf(b.top, insets.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.statusBars()).top)
            v.setPadding(0, top, 0, b.bottom); insets
        }
        ViewCompat.requestApplyInsets(outer)

        outer.addView(ImageButton(this).apply {
            setImageResource(R.drawable.ic_back)
            setBackgroundResource(0); setColorFilter(tc.text)
            setPadding(px(14), px(14), px(14), px(14))
            contentDescription = getString(R.string.back)
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(px(52), px(52)))

        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        outer.addView(ScrollView(this).apply { addView(content) }, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(outer)

        val center = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            setPadding(px(24), px(8), px(24), px(20))
        }
        center.addView(ImageView(this).apply {
            setImageBitmap(AvatarHelper.notesBitmap(this@NotesProfileActivity, px(110)))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(px(110), px(110)).apply { bottomMargin = px(14) })
        center.addView(TextView(this).apply {
            text = getString(R.string.notes_title); textSize = 24f; setTextColor(tc.text)
            gravity = Gravity.CENTER; typeface = Typeface.DEFAULT_BOLD
        })
        center.addView(TextView(this).apply {
            text = getString(R.string.notes_profile_desc); textSize = 14f; setTextColor(tc.text2)
            gravity = Gravity.CENTER; setLineSpacing(0f, 1.15f)
            setPadding(0, px(6), 0, 0)
        })
        content.addView(center)

        content.addView(separator())
        content.addView(row(getString(R.string.search), R.drawable.ic_search, tc.accent) {
            ChatActivity.pendingOpenSearch = true
            finish()
        })
        content.addView(row(getString(R.string.media_links_docs), R.drawable.ic_image, tc.accent) {
            startActivity(Intent(this, MediaGalleryActivity::class.java)
                .putExtra("conversationId", Notes.ID)
                .putExtra("otherUserName", getString(R.string.notes_title)))
        })
        content.addView(row(getString(R.string.chat_theme_title), R.drawable.ic_palette, tc.accent) {
            pl.sinusoide.sinuschat.ui.ChatThemeSheet.show(this, Notes.ID, "", getString(R.string.notes_title),
                { cb -> themePhotoCallback = cb; pickThemePhoto.launch("image/*") }) {}
        })
        content.addView(separator())
        content.addView(row(getString(R.string.notes_clear), R.drawable.ic_delete, 0xFFF39C12.toInt()) { confirmClear() })
    }

    private fun confirmClear() {
        pl.sinusoide.sinuschat.ui.ConfirmSheet.show(this,
            icon = R.drawable.ic_delete,
            color = 0xFFF39C12.toInt(),
            title = getString(R.string.notes_clear),
            message = getString(R.string.notes_clear_desc),
            confirm = getString(R.string.clear_word),
            onConfirm = {
                MessageRepository.clearChatLocal(applicationContext, Notes.ID) { ok ->
                    if (isFinishing || isDestroyed) return@clearChatLocal
                    if (ok) PopupHelper.show(this, getString(R.string.notes_cleared))
                    else PopupHelper.showError(this, getString(R.string.notes_clear_failed))
                }
            })
    }

    private fun separator(): View = View(this).apply {
        setBackgroundColor(tc.input)
        layoutParams = LinearLayout.LayoutParams(-1, px(1)).apply { topMargin = px(4); bottomMargin = px(4) }
    }

    private fun row(label: String, icon: Int, tint: Int, onClick: () -> Unit): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        setPadding(px(16), px(14), px(16), px(14))
        background = android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf((tc.text and 0x00FFFFFF) or 0x1A000000), null, GradientDrawable().apply { setColor(-1) })
        isClickable = true
        setOnClickListener { onClick() }
        addView(ImageView(context).apply {
            setImageResource(icon); setColorFilter(tint)
        }, LinearLayout.LayoutParams(px(24), px(24)).apply { marginEnd = px(18) })
        addView(TextView(context).apply { text = label; textSize = 16f; setTextColor(tc.text) })
    }
}
