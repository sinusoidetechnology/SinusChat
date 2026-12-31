package pl.sinusoide.sinuschat.messenger

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import pl.sinusoide.sinuschat.R
import pl.sinusoide.sinuschat.link.AccountCard
import pl.sinusoide.sinuschat.link.PictureCheck
import pl.sinusoide.sinuschat.ui.ThemeUi
import pl.sinusoide.sinuschat.util.MediaManager

object AccountBubble {

    private const val DOTS = 10

    class Look(val text: Int, val soft: Int, val icon: Int, val disc: Int, val fill: Int, val line: Int)

    class Host(
        val id: String,
        val open: MutableSet<String>,
        val shown: MutableSet<String>,
        val look: Look,
        val tap: (() -> Unit) -> Unit,
        val press: () -> Unit,
        val copy: (String) -> Unit,
        val visit: (String) -> Unit,
        val save: () -> Unit,
        val note: String? = null
    )

    fun reset(box: LinearLayout) {
        (box.getTag(R.id.msg_account) as? View)?.let { stop(it) }
        box.setTag(R.id.msg_account, null)
        box.removeAllViews()
        box.visibility = View.GONE
    }

    fun bind(box: LinearLayout, card: AccountCard, host: Host) {
        reset(box)
        val ctx = box.context
        val look = host.look
        fun px(v: Float) = (v * ctx.resources.displayMetrics.density).toInt()

        val title = TextView(ctx).apply {
            text = card.title.ifEmpty { ctx.getString(R.string.acct_title) }
            textSize = 14f
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(look.text)
        }
        val hint = TextView(ctx).apply {
            textSize = 11.5f
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            setTextColor(look.soft)
            setPadding(0, px(2f), 0, 0)
        }
        val chevron = ImageView(ctx).apply {
            setImageResource(R.drawable.ic_chevron_down)
            setColorFilter(look.text)
            setPadding(px(4f), px(4f), px(4f), px(4f))
            rotation = if (host.id in host.open) 180f else 0f
        }
        val site = card.iconBytes()?.let { runCatching { BitmapFactory.decodeByteArray(it, 0, it.size) }.getOrNull() }
        val photo = site != null && PictureCheck.isPhoto(card.iconBytes())
        val body = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(10f), px(10f), px(8f), px(10f))
            isFocusable = true
            addView(FrameLayout(ctx).apply {
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(if (site != null) Color.WHITE else look.disc) }
                clipToOutline = photo
                addView(ImageView(ctx).apply {
                    if (site != null) setImageBitmap(site)
                    else {
                        setImageResource(R.drawable.ic_key)
                        setColorFilter(look.icon)
                    }
                }, FrameLayout.LayoutParams(px(if (photo) 40f else if (site != null) 24f else 22f), px(if (photo) 40f else if (site != null) 24f else 22f), Gravity.CENTER))
            }, LinearLayout.LayoutParams(px(40f), px(40f)).apply { marginEnd = px(12f) })
            addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                addView(title)
                addView(hint)
            }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(chevron, LinearLayout.LayoutParams(px(30f), px(30f)))
        }

        fun label(open: Boolean) {
            val tip = ctx.getString(if (open) R.string.acct_tap_hide else R.string.acct_tap)
            hint.text = if (open) tip else host.note ?: tip
            header.contentDescription = listOf(ctx.getString(R.string.acct_title), card.title, host.note.orEmpty(), tip).filter { it.isNotEmpty() }.joinToString(". ")
        }

        header.setOnClickListener {
            host.tap {
                val opening = host.open.add(host.id)
                if (!opening) { host.open.remove(host.id); host.shown.remove(host.id) }
                label(opening)
                chevron.animate().rotation(if (opening) 180f else 0f).setDuration(220).start()
                if (opening) {
                    fill(body, card, host)
                    unfold(body, box.width)
                } else fold(body)
            }
        }
        header.setOnLongClickListener { host.press(); true }

        box.background = ThemeUi.rounded(ctx, look.fill, 12f)
        box.addView(header, LinearLayout.LayoutParams(-1, -2))
        box.addView(body, LinearLayout.LayoutParams(-1, -2))
        box.setTag(R.id.msg_account, body)
        box.visibility = View.VISIBLE
        val open = host.id in host.open
        label(open)
        if (open) fill(body, card, host) else body.visibility = View.GONE
    }

    private fun fill(body: LinearLayout, card: AccountCard, host: Host) {
        val ctx = body.context
        val look = host.look
        body.removeAllViews()
        body.visibility = View.VISIBLE

        if (card.site.isNotEmpty()) {
            val name = ctx.getString(R.string.acct_site)
            val row = row(body, look, name, card.site).first
            row.addView(button(ctx, look, R.drawable.ic_language, ctx.getString(R.string.acct_open)) { host.tap { host.visit(card.site) } })
            row.addView(button(ctx, look, R.drawable.ic_copy, ctx.getString(R.string.acct_copy, name)) { host.tap { host.copy(card.site) } })
        }
        if (card.login.isNotEmpty()) {
            val name = ctx.getString(Accounts.kindLabel(card.kind))
            row(body, look, name, card.login).first.addView(
                button(ctx, look, R.drawable.ic_copy, ctx.getString(R.string.acct_copy, name)) { host.tap { host.copy(card.login) } })
        }
        if (card.password.isNotEmpty()) {
            val name = ctx.getString(R.string.acct_password)
            val (row, value) = row(body, look, name, "")
            val eye = button(ctx, look, R.drawable.ic_visibility, "") {}
            fun paint() {
                val shown = host.id in host.shown
                value.text = if (shown) card.password else "\u2022".repeat(DOTS)
                value.typeface = if (shown) Typeface.MONOSPACE else Typeface.DEFAULT_BOLD
                value.contentDescription = if (shown) null else ctx.getString(R.string.acct_hidden)
                eye.setImageResource(if (shown) R.drawable.ic_visibility_off else R.drawable.ic_visibility)
                eye.contentDescription = ctx.getString(if (shown) R.string.acct_hide else R.string.acct_show)
            }
            eye.setOnClickListener {
                host.tap {
                    if (!host.shown.remove(host.id)) host.shown.add(host.id)
                    paint()
                }
            }
            paint()
            row.addView(eye)
            row.addView(button(ctx, look, R.drawable.ic_copy, ctx.getString(R.string.acct_copy, name)) { host.tap { host.copy(card.password) } })
        }
        if (card.hasFile) {
            val row = row(body, look, ctx.getString(R.string.acct_key), card.fileName, MediaManager.formatSize(card.fileSize.toLong())).first
            row.addView(button(ctx, look, R.drawable.ic_download, ctx.getString(R.string.save_to_device)) { host.tap { host.save() } })
        }
    }

    private fun row(body: LinearLayout, look: Look, label: String, value: String, below: String? = null): Pair<LinearLayout, TextView> {
        val ctx = body.context
        fun px(v: Float) = (v * ctx.resources.displayMetrics.density).toInt()
        body.addView(View(ctx).apply { setBackgroundColor(look.line) },
            LinearLayout.LayoutParams(-1, px(1f).coerceAtLeast(1)).apply { marginStart = px(12f); marginEnd = px(12f) })
        val shown = TextView(ctx).apply {
            text = value
            textSize = 14.5f
            setTextColor(look.text)
            textDirection = View.TEXT_DIRECTION_LTR
            breakStrategy = android.text.Layout.BREAK_STRATEGY_SIMPLE
        }
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = px(54f)
            setPadding(px(12f), px(4f), px(4f), px(4f))
            addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(ctx).apply {
                    text = label
                    textSize = 11.5f
                    setTextColor(look.soft)
                })
                addView(shown)
                if (below != null) addView(TextView(ctx).apply {
                    text = below
                    textSize = 11.5f
                    setTextColor(look.soft)
                })
            }, LinearLayout.LayoutParams(0, -2, 1f))
        }
        body.addView(row, LinearLayout.LayoutParams(-1, -2))
        return row to shown
    }

    private fun button(ctx: Context, look: Look, icon: Int, label: String, onClick: () -> Unit) = ImageView(ctx).apply {
        val d = ctx.resources.displayMetrics.density
        val ripple = TypedValue()
        ctx.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, ripple, true)
        setBackgroundResource(ripple.resourceId)
        setImageResource(icon)
        setColorFilter(look.text)
        val p = (10 * d).toInt()
        setPadding(p, p, p, p)
        contentDescription = label
        isFocusable = true
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams((42 * d).toInt(), (42 * d).toInt())
    }

    private fun running(v: View): ValueAnimator? = v.getTag(R.id.msg_account) as? ValueAnimator

    private fun stop(v: View) {
        val a = running(v)
        v.setTag(R.id.msg_account, null)
        a?.cancel()
        v.animate().cancel()
        v.alpha = 1f
    }

    private fun unfold(body: View, width: Int) {
        stop(body)
        body.measure(View.MeasureSpec.makeMeasureSpec(width.coerceAtLeast(1), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        slide(body, 0, body.measuredHeight, 260) {
            body.layoutParams = body.layoutParams.apply { height = ViewGroup.LayoutParams.WRAP_CONTENT }
        }
        body.alpha = 0f
        body.animate().alpha(1f).setDuration(220).start()
    }

    private fun fold(body: LinearLayout) {
        stop(body)
        slide(body, body.height, 0, 200) {
            body.removeAllViews()
            body.visibility = View.GONE
            body.layoutParams = body.layoutParams.apply { height = ViewGroup.LayoutParams.WRAP_CONTENT }
        }
    }

    private fun slide(body: View, from: Int, to: Int, time: Long, done: () -> Unit) {
        val a = ValueAnimator.ofInt(from, to)
        a.duration = time
        a.interpolator = DecelerateInterpolator()
        a.addUpdateListener { if (running(body) === a) body.layoutParams = body.layoutParams.apply { height = it.animatedValue as Int } }
        a.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                if (running(body) !== a) return
                body.setTag(R.id.msg_account, null)
                done()
            }
        })
        body.setTag(R.id.msg_account, a)
        a.start()
    }
}
