package pl.sinusoide.sinuschat

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.bumptech.glide.Glide
import com.bumptech.glide.signature.ObjectKey
import pl.sinusoide.sinuschat.messenger.GroupInvites
import pl.sinusoide.sinuschat.util.AvatarHelper
import pl.sinusoide.sinuschat.util.BlockList
import pl.sinusoide.sinuschat.util.ContactCache
import pl.sinusoide.sinuschat.util.PopupHelper
import pl.sinusoide.sinuschat.util.ThemeManager

class BlockedActivity : AppCompatActivity() {
    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(pl.sinusoide.sinuschat.util.LocaleManager.wrap(newBase))
    }

    private val dp get() = resources.displayMetrics.density

    private var cBg = 0; private var cSurface = 0; private var cCard = 0
    private var cPrimary = 0; private var cSecondary = 0; private var cAccent = 0; private var cRed = 0

    private lateinit var content: LinearLayout

    private fun attr(id: Int, fallback: Int): Int =
        pl.sinusoide.sinuschat.ui.ThemeUi.attrOrNull(this, id) ?: fallback

    override fun onCreate(savedInstanceState: Bundle?) {
        ThemeManager.applyTheme(this)
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        cBg = attr(R.attr.sinuschat_background, 0xFF0E1621.toInt())
        cSurface = attr(R.attr.sinuschat_surface, 0xFF17212B.toInt())
        cCard = attr(R.attr.sinuschat_surface_elevated, 0xFF1D2A38.toInt())
        cPrimary = attr(R.attr.sinuschat_text_primary, Color.WHITE)
        cSecondary = attr(R.attr.sinuschat_text_secondary, 0xFF7F91A4.toInt())
        cAccent = pl.sinusoide.sinuschat.ui.ThemeUi.accent(this)
        cRed = ContextCompat.getColor(this, R.color.sinuschat_error)

        val outer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(cBg)
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = (56 * dp).toInt()
            setBackgroundColor(cSurface)
            elevation = 2 * dp
        }
        header.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_back); setColorFilter(cPrimary)
            val p = (10 * dp).toInt(); setPadding(p, p, p, p)
            background = ContextCompat.getDrawable(this@BlockedActivity, R.drawable.bg_menu_ripple)
            contentDescription = getString(R.string.back)
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams((44 * dp).toInt(), (44 * dp).toInt()))
        header.addView(TextView(this).apply {
            text = getString(R.string.blocked_title); textSize = 20f
            setTextColor(cPrimary); typeface = Typeface.DEFAULT_BOLD
            setPadding((8 * dp).toInt(), 0, 0, 0)
        })
        outer.addView(header)
        ViewCompat.setOnApplyWindowInsetsListener(header) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding((12 * dp).toInt(), bars.top, (12 * dp).toInt(), 0)
            insets
        }
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((16 * dp).toInt(), (8 * dp).toInt(), (16 * dp).toInt(), (28 * dp).toInt())
        }
        val scroll = ScrollView(this).apply { addView(content) }
        outer.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        ViewCompat.setOnApplyWindowInsetsListener(scroll) { v, insets ->
            v.setPadding(0, 0, 0, insets.getInsets(WindowInsetsCompat.Type.systemBars()).bottom); insets
        }
        setContentView(outer)
        render()
    }

    private fun personName(hash: String): String =
        ContactCache.getNick(this, hash)
            ?: ContactCache.realName(this, hash)?.takeIf { it.isNotBlank() }
            ?: getString(R.string.blocked_unknown_person, hash.take(6))

    private fun render() {
        content.removeAllViews()
        val people = BlockList.blocked(this)
        val groups = GroupInvites.blocked(this)

        content.addView(sectionTitle(getString(R.string.blocked_people)))
        if (people.isEmpty()) content.addView(empty(getString(R.string.blocked_people_empty)))
        else {
            val c = card()
            people.forEachIndexed { i, h ->
                if (i > 0) c.addView(divider())
                val name = personName(h)
                c.addView(row(personAvatar(h, name), name) {
                    BlockList.unblock(this, h)
                    PopupHelper.show(this, getString(R.string.unblocked_toast))
                    render()
                })
            }
            content.addView(c)
        }

        content.addView(sectionTitle(getString(R.string.blocked_groups)))
        if (groups.isEmpty()) content.addView(empty(getString(R.string.blocked_groups_empty)))
        else {
            val c = card()
            groups.forEachIndexed { i, g ->
                if (i > 0) c.addView(divider())
                c.addView(row(groupIcon(), g.name.ifEmpty { getString(R.string.group) }) {
                    GroupInvites.unblock(this, g.groupId)
                    PopupHelper.show(this, getString(R.string.blocked_group_unblocked))
                    render()
                })
            }
            content.addView(c)
        }
        content.addView(TextView(this).apply {
            text = getString(R.string.blocked_hint)
            textSize = 12.5f; setTextColor(cSecondary)
            setLineSpacing(0f, 1.15f)
            setPadding((6 * dp).toInt(), (14 * dp).toInt(), (6 * dp).toInt(), 0)
        })
    }

    private fun personAvatar(hash: String, name: String): View {
        val size = (44 * dp).toInt()
        val box = FrameLayout(this)
        val img = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        val letter = android.graphics.drawable.BitmapDrawable(resources,
            AvatarHelper.createLetterBitmap(AvatarHelper.initialOf(name), AvatarHelper.getContactColor(this, hash), size))
        val url = ContactCache.getAvatarUrl(this, hash)
        if (url.isNullOrEmpty()) img.setImageDrawable(letter)
        else Glide.with(this).load(url).signature(ObjectKey(url)).circleCrop()
            .placeholder(letter).error(letter).into(img)
        box.addView(img, FrameLayout.LayoutParams(size, size))
        val badge = (18 * dp).toInt()
        box.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_block); setColorFilter(Color.WHITE)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL; setColor(cRed); setStroke((2 * dp).toInt(), cCard)
            }
            val p = (3 * dp).toInt(); setPadding(p, p, p, p)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, FrameLayout.LayoutParams(badge, badge, Gravity.BOTTOM or Gravity.END).apply {
            rightMargin = -(3 * dp).toInt(); bottomMargin = -(3 * dp).toInt()
        })
        box.clipChildren = false
        return box
    }

    private fun groupIcon(): View = ImageView(this).apply {
        setImageResource(R.drawable.ic_group); setColorFilter(cRed)
        background = GradientDrawable().apply { cornerRadius = 12 * dp; setColor((cRed and 0x00FFFFFF) or 0x24000000) }
        val p = (10 * dp).toInt(); setPadding(p, p, p, p)
    }

    private fun row(lead: View, title: String, onUnblock: () -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        clipChildren = false
        setPadding((14 * dp).toInt(), (11 * dp).toInt(), (12 * dp).toInt(), (11 * dp).toInt())
        addView(lead, LinearLayout.LayoutParams((44 * dp).toInt(), (44 * dp).toInt()).apply { marginEnd = (14 * dp).toInt() })
        addView(TextView(this@BlockedActivity).apply {
            text = title; textSize = 16f; setTextColor(cPrimary)
            maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(0, -2, 1f))
        addView(TextView(this@BlockedActivity).apply {
            text = getString(R.string.unblock)
            textSize = 14f; typeface = Typeface.DEFAULT_BOLD; setTextColor(cAccent)
            background = GradientDrawable().apply { cornerRadius = 14 * dp; setColor((cAccent and 0x00FFFFFF) or 0x22000000) }
            setPadding((12 * dp).toInt(), (7 * dp).toInt(), (12 * dp).toInt(), (7 * dp).toInt())
            isClickable = true
            setOnClickListener { onUnblock() }
        })
    }

    private fun card() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = pl.sinusoide.sinuschat.ui.ThemeUi.rounded(this@BlockedActivity, cCard, 18f)
        clipToOutline = true
    }

    private fun empty(text: String) = TextView(this).apply {
        this.text = text
        textSize = 14f; setTextColor(cSecondary)
        background = pl.sinusoide.sinuschat.ui.ThemeUi.rounded(this@BlockedActivity, cCard, 18f)
        setPadding((16 * dp).toInt(), (14 * dp).toInt(), (16 * dp).toInt(), (14 * dp).toInt())
    }

    private fun divider() = View(this).apply {
        setBackgroundColor(pl.sinusoide.sinuschat.ui.ThemeUi.divider(context))
        layoutParams = LinearLayout.LayoutParams(-1, (1 * dp).toInt().coerceAtLeast(1)).apply {
            marginStart = (72 * dp).toInt()
        }
    }

    private fun sectionTitle(text: String) = TextView(this).apply {
        this.text = text.uppercase()
        textSize = 12f; setTextColor(cAccent); typeface = Typeface.DEFAULT_BOLD
        letterSpacing = 0.06f
        setPadding((6 * dp).toInt(), (18 * dp).toInt(), 0, (8 * dp).toInt())
    }
}
