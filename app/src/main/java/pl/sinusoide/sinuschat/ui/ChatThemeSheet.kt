package pl.sinusoide.sinuschat.ui

import android.app.Activity
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import pl.sinusoide.sinuschat.R
import pl.sinusoide.sinuschat.util.AppExecutor
import pl.sinusoide.sinuschat.util.ChatTheme
import pl.sinusoide.sinuschat.util.ChatThemeSync
import pl.sinusoide.sinuschat.util.PopupHelper
import java.io.File

object ChatThemeSheet {

    fun show(
        activity: Activity,
        conversationId: String,
        otherHash: String,
        otherName: String,
        pickPhoto: ((Uri) -> Unit) -> Unit,
        groupCanSet: Boolean = false,
        bluetooth: Boolean = false,
        onChanged: () -> Unit,
    ) {
        if (activity.isFinishing || activity.isDestroyed) return
        val ctx = activity
        val dp = ctx.resources.displayMetrics.density
        val direct = !bluetooth && !conversationId.startsWith("g_") && otherHash.isNotEmpty()
        val current = ChatTheme.effective(ctx, conversationId)
        var dialog: com.google.android.material.bottomsheet.BottomSheetDialog? = null

        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding((2 * dp).toInt(), (4 * dp).toInt(), (2 * dp).toInt(), (4 * dp).toInt())
        }

        fun tile(id: String, onClick: () -> Unit) {
            val selected = id == current.id
            val label = ChatTheme.label(ctx, id)
            val col = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding((5 * dp).toInt(), 0, (5 * dp).toInt(), 0)
                isClickable = true
                setOnClickListener { onClick() }
                contentDescription = label
            }
            col.addView(preview(activity, id, if (id == ChatTheme.CUSTOM) current.file?.takeIf { selected } else null, selected),
                LinearLayout.LayoutParams((82 * dp).toInt(), (168 * dp).toInt()))
            col.addView(TextView(ctx).apply {
                text = label; textSize = 13f; gravity = Gravity.CENTER
                setTextColor(if (selected) ThemeUi.accent(ctx) else ThemeUi.textPrimary(ctx))
                if (selected) typeface = Typeface.DEFAULT_BOLD
                setPadding(0, (6 * dp).toInt(), 0, 0)
                maxLines = 2
            }, LinearLayout.LayoutParams((86 * dp).toInt(), -2))
            row.addView(col)
        }

        fun applyLocal(id: String, draft: File?) {
            if (id == ChatTheme.CUSTOM) {
                val dst = ChatTheme.file(ctx, conversationId, ChatTheme.Slot.LOCAL)
                if (draft == null || !draft.exists()) return
                dst.delete()
                if (!draft.renameTo(dst)) { draft.copyTo(dst, overwrite = true); draft.delete() }
            }
            ChatTheme.setLocal(ctx, conversationId, id)
            if (!bluetooth) pl.sinusoide.sinuschat.pclink.PcLinkThemes.changed(ctx, conversationId)
            onChanged()
        }

        fun sendRequest(id: String, draft: File?) {
            PopupHelper.show(activity, ctx.getString(R.string.chat_theme_req_sending))
            AppExecutor.io {
                val ok = ChatThemeSync.propose(ctx, conversationId, otherHash, id, draft)
                draft?.delete()
                AppExecutor.main {
                    if (activity.isFinishing) return@main
                    if (ok) PopupHelper.showSuccess(activity, ctx.getString(R.string.chat_theme_req_sent))
                    else PopupHelper.showError(activity, ctx.getString(R.string.chat_theme_req_failed))
                    onChanged()
                }
            }
        }

        fun setForGroup(id: String, draft: File?) {
            PopupHelper.show(activity, ctx.getString(R.string.group_theme_setting))
            AppExecutor.io {
                val ok = pl.sinusoide.sinuschat.util.GroupThemeSync.setForAll(ctx, conversationId, id, draft)
                draft?.delete()
                AppExecutor.main {
                    if (activity.isFinishing) return@main
                    if (ok) PopupHelper.showSuccess(activity, ctx.getString(R.string.group_theme_set_done))
                    else PopupHelper.showError(activity, ctx.getString(R.string.group_theme_failed))
                    onChanged()
                }
            }
        }

        fun choose(id: String, draft: File?) {
            dialog?.dismiss()
            if (groupCanSet) {
                InfoSheet.show(activity, R.drawable.ic_palette, ctx.getString(R.string.chat_theme_scope_title),
                    ctx.getString(R.string.chat_theme_scope_group_desc),
                    primary = InfoSheet.Action(ctx.getString(R.string.chat_theme_scope_group)) { setForGroup(id, draft) },
                    secondary = InfoSheet.Action(ctx.getString(R.string.chat_theme_scope_local)) { applyLocal(id, draft) })
                return
            }
            if (!direct) { applyLocal(id, draft); return }
            InfoSheet.show(activity, R.drawable.ic_palette, ctx.getString(R.string.chat_theme_scope_title),
                ctx.getString(R.string.chat_theme_scope_desc, otherName),
                primary = InfoSheet.Action(ctx.getString(R.string.chat_theme_scope_both)) { sendRequest(id, draft) },
                secondary = InfoSheet.Action(ctx.getString(R.string.chat_theme_scope_local)) { applyLocal(id, draft) })
        }

        tile(ChatTheme.NONE) { choose(ChatTheme.NONE, null) }
        if (bluetooth) tile(ChatTheme.BLUETOOTH) { choose(ChatTheme.BLUETOOTH, null) }
        for (id in ChatTheme.BUILT_IN) tile(id) { choose(id, null) }
        tile(ChatTheme.CUSTOM) {
            dialog?.dismiss()
            pickPhoto { uri ->
                AppExecutor.disk {
                    val ok = ChatTheme.saveImage(ctx, conversationId, ChatTheme.Slot.DRAFT, uri)
                    AppExecutor.main {
                        if (activity.isFinishing) return@main
                        if (ok) choose(ChatTheme.CUSTOM, ChatTheme.file(ctx, conversationId, ChatTheme.Slot.DRAFT))
                        else PopupHelper.showError(activity, ctx.getString(R.string.cant_read_file))
                    }
                }
            }
        }

        val scroll = HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(row)
        }
        val desc = when {
            direct -> R.string.chat_theme_desc_direct
            groupCanSet -> R.string.chat_theme_desc_group_admin
            else -> R.string.chat_theme_desc
        }
        dialog = InfoSheet.show(activity, R.drawable.ic_palette, ctx.getString(R.string.chat_theme_title),
            ctx.getString(desc), content = scroll)
    }

    fun showRequest(activity: Activity, conversationId: String, otherHash: String, otherName: String, onDone: () -> Unit) {
        if (activity.isFinishing || activity.isDestroyed) return
        val ctx = activity
        val r = ChatTheme.incoming(ctx, conversationId) ?: return
        val dp = ctx.resources.displayMetrics.density
        val file = if (r.theme == ChatTheme.CUSTOM) ChatTheme.file(ctx, conversationId, ChatTheme.Slot.INCOMING) else null
        val box = LinearLayout(ctx).apply { gravity = Gravity.CENTER_HORIZONTAL }
        box.addView(preview(activity, r.theme, file, false), LinearLayout.LayoutParams((110 * dp).toInt(), (226 * dp).toInt()))
        fun answer(accept: Boolean) {
            AppExecutor.io {
                val ok = ChatThemeSync.respond(ctx, conversationId, otherHash, accept)
                AppExecutor.main {
                    if (activity.isFinishing) return@main
                    if (!ok) PopupHelper.showError(activity, ctx.getString(R.string.chat_theme_req_failed))
                    onDone()
                }
            }
        }
        InfoSheet.show(activity, R.drawable.ic_palette, ctx.getString(R.string.chat_theme_req_title),
            ctx.getString(R.string.chat_theme_req_desc, otherName, ChatThemeSync.reqLabel(ctx, r.theme)),
            primary = InfoSheet.Action(ctx.getString(R.string.chat_theme_accept)) { answer(true) },
            secondary = InfoSheet.Action(ctx.getString(R.string.decline)) { answer(false) },
            content = box)
    }

    private fun preview(activity: Activity, id: String, file: File?, selected: Boolean): View {
        val ctx = activity
        val dp = ctx.resources.displayMetrics.density
        val frame = FrameLayout(ctx).apply {
            background = GradientDrawable().apply {
                cornerRadius = 14 * dp
                setColor(ThemeUi.attrOrNull(ctx, R.attr.sinuschat_background) ?: ThemeUi.card(ctx))
                setStroke((if (selected) 3 * dp else 1 * dp).toInt(),
                    if (selected) ThemeUi.accent(ctx) else ThemeUi.textSecondary(ctx) and 0x40FFFFFF)
            }
            clipToOutline = true
            val pad = (3 * dp).toInt(); setPadding(pad, pad, pad, pad)
        }
        val img = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            clipToOutline = true
            background = GradientDrawable().apply { cornerRadius = 11 * dp }
        }
        frame.addView(img, FrameLayout.LayoutParams(-1, -1))
        when {
            id == ChatTheme.NONE -> Unit
            id == ChatTheme.CUSTOM && file == null -> {
                img.setImageResource(R.drawable.ic_image)
                img.scaleType = ImageView.ScaleType.CENTER
                img.setColorFilter(ThemeUi.accent(ctx))
            }
            else -> ChatTheme.load {
                val bmp = ChatTheme.bitmap(ctx, id, file, 360)
                AppExecutor.main {
                    if (bmp != null && !activity.isDestroyed) {
                        img.colorFilter = ChatTheme.print(ctx, id)
                        img.setImageBitmap(bmp)
                    }
                }
            }
        }
        return frame
    }
}
