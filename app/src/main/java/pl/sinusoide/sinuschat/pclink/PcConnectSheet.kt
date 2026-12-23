package pl.sinusoide.sinuschat.pclink

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import pl.sinusoide.sinuschat.ui.PaperSheetDialog
import pl.sinusoide.sinuschat.R
import pl.sinusoide.sinuschat.ui.FlowGlass
import pl.sinusoide.sinuschat.ui.LinkSyncView
import pl.sinusoide.sinuschat.ui.ThemeUi

object PcConnectSheet {

    private const val TIMEOUT_MS = 25_000L
    private const val CLOSE_AFTER_MS = 1_100L

    fun show(activity: Activity) {
        if (activity.isFinishing || activity.isDestroyed) return
        val ctx = activity
        val dp = ctx.resources.displayMetrics.density
        val sheet = PaperSheetDialog(ctx, R.style.Theme_SinusChat_BottomSheet)
        val handler = Handler(Looper.getMainLooper())
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding((24 * dp).toInt(), (12 * dp).toInt(), (24 * dp).toInt(), (20 * dp).toInt())
        }
        root.addView(View(ctx).apply {
            background = GradientDrawable().apply { cornerRadius = 3 * dp; setColor(ThemeUi.handle(ctx)) }
        }, LinearLayout.LayoutParams((36 * dp).toInt(), (4 * dp).toInt()).apply { bottomMargin = (22 * dp).toInt() })
        val sync = LinkSyncView(ctx)
        root.addView(sync, LinearLayout.LayoutParams((80 * dp).toInt(), (80 * dp).toInt()).apply { bottomMargin = (18 * dp).toInt() })
        val title = TextView(ctx).apply {
            textSize = 20f
            setTextColor(ThemeUi.textPrimary(ctx))
            typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        root.addView(title, LinearLayout.LayoutParams(-1, -2))
        val desc = TextView(ctx).apply {
            textSize = 14.5f
            setTextColor(ThemeUi.textSecondary(ctx))
            gravity = Gravity.CENTER
            setLineSpacing(0f, 1.2f)
            minLines = 2
        }
        root.addView(desc, LinearLayout.LayoutParams(-1, -2).apply { topMargin = (8 * dp).toInt(); bottomMargin = (20 * dp).toInt() })
        val retry = TextView(ctx).apply {
            text = ctx.getString(R.string.pclink_connect_retry); textSize = 16f
            setTextColor(Color.WHITE); typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
            background = ThemeUi.rounded(ctx, ThemeUi.accent(ctx), 26f)
            setPadding(0, (14 * dp).toInt(), 0, (14 * dp).toInt())
            visibility = View.GONE
        }
        root.addView(retry, LinearLayout.LayoutParams(-1, -2))
        val close = TextView(ctx).apply {
            text = ctx.getString(R.string.action_close); textSize = 14.5f
            setTextColor(ThemeUi.textSecondary(ctx)); typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
            setPadding(0, (16 * dp).toInt(), 0, (6 * dp).toInt())
            setOnClickListener { sheet.dismiss() }
        }
        root.addView(close, LinearLayout.LayoutParams(-1, -2))

        var done = false
        fun say(head: String, body: String) {
            if (title.text.isNullOrEmpty() || !android.animation.ValueAnimator.areAnimatorsEnabled()) {
                title.text = head; desc.text = body; return
            }
            for (v in listOf(title, desc)) v.animate().cancel()
            title.animate().alpha(0f).setDuration(110).withEndAction {
                title.text = head; desc.text = body
                title.animate().alpha(1f).setDuration(170).start()
                desc.animate().alpha(1f).setDuration(170).start()
            }.start()
            desc.animate().alpha(0f).setDuration(110).start()
        }

        fun names(): String = PcLinkServer.connectedDevices(ctx).joinToString(", ") { pc ->
            pc.name.ifBlank { ctx.getString(if (pc.isWatch) R.string.pclink_default_watch else R.string.pclink_default_name) }
        }

        var needsAccess = false
        fun showBlocked() {
            needsAccess = true
            handler.removeCallbacksAndMessages(null)
            sync.fail()
            PcLinkServer.pause()
            say(ctx.getString(R.string.pclink_lan_title), ctx.getString(R.string.pclink_lan_desc))
            retry.text = ctx.getString(R.string.pclink_lan_allow)
            retry.visibility = View.VISIBLE
        }

        val failed = Runnable {
            if (done || PcLinkServer.connectedCount() > 0) return@Runnable
            if (LocalNetworkAccess.blocked(ctx)) {
                showBlocked()
                return@Runnable
            }
            sync.fail()
            PcLinkServer.pause()
            say(ctx.getString(R.string.pclink_connect_failed_title),
                ctx.getString(if (PcLinkServer.isOnWifi()) R.string.pclink_connect_failed_desc else R.string.pclink_no_wifi))
            retry.visibility = View.VISIBLE
        }

        fun connected() {
            if (done) return
            done = true
            handler.removeCallbacks(failed)
            retry.visibility = View.GONE
            close.visibility = View.INVISIBLE
            say(ctx.getString(R.string.pclink_connected_title), names())
            sync.succeed { handler.postDelayed({ if (sheet.isShowing) sheet.dismiss() }, CLOSE_AFTER_MS) }
        }

        fun connect() {
            handler.removeCallbacks(failed)
            needsAccess = false
            if (LocalNetworkAccess.applies()) PcLinkServer.retryLocalNetwork()
            if (LocalNetworkAccess.blocked(ctx)) {
                showBlocked()
                return
            }
            retry.visibility = View.GONE
            retry.text = ctx.getString(R.string.pclink_connect_retry)
            sync.connecting()
            say(ctx.getString(R.string.pclink_connecting_title), ctx.getString(R.string.pclink_connecting_desc))
            PcLinkServer.resume()
            PcLinkServer.refresh()
            PcLinkService.update(ctx)
            handler.postDelayed(failed, TIMEOUT_MS)
        }

        val listener: () -> Unit = {
            if (!done) {
                if (PcLinkServer.connectedCount() > 0) connected()
                else if (!needsAccess && LocalNetworkAccess.blocked(ctx)) showBlocked()
            }
        }
        retry.setOnClickListener {
            if (needsAccess) {
                ctx.startActivity(Intent(ctx, PcLinkActivity::class.java).putExtra(PcLinkActivity.EXTRA_ASK_LAN, true))
                sheet.dismiss()
            } else connect()
        }
        PcLinkServer.addListener(listener)
        sheet.setOnDismissListener {
            PcLinkServer.removeListener(listener)
            handler.removeCallbacksAndMessages(null)
        }
        sheet.setContentView(ScrollView(ctx).apply { addView(root) })
        FlowGlass.show(sheet)
        sheet.show()
        connect()
    }
}
