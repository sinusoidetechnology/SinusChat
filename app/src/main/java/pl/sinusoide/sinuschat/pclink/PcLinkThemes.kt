package pl.sinusoide.sinuschat.pclink

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.util.Log
import androidx.core.content.ContextCompat
import pl.sinusoide.sinuschat.link.LinkConnection
import pl.sinusoide.sinuschat.link.LinkFrame
import pl.sinusoide.sinuschat.messenger.HiddenGroups
import pl.sinusoide.sinuschat.setup.SetupActivity
import pl.sinusoide.sinuschat.util.ChatTheme
import pl.sinusoide.sinuschat.util.ChatThemeSync
import pl.sinusoide.sinuschat.util.GroupThemeSync
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

object PcLinkThemes {

    private const val TAG = "PcLinkThemes"
    private val pool = Executors.newSingleThreadExecutor()
    private val registered = AtomicBoolean(false)

    fun register(ctx: Context) {
        if (!registered.compareAndSet(false, true)) return
        val app = ctx.applicationContext
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                val conv = intent.getStringExtra("conversationId") ?: return
                changed(app, conv)
            }
        }
        ContextCompat.registerReceiver(app, receiver, IntentFilter(ChatThemeSync.ACTION), ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    fun changed(ctx: Context, conv: String) {
        if (conv.isEmpty() || PcLinkHub.phoneLocked()) return
        val app = ctx.applicationContext
        pool.execute { runCatching { PcLinkHub.broadcastFrame(info(app, conv)) } }
    }

    fun info(ctx: Context, conv: String): LinkFrame.ChatThemeInfo {
        val c = ChatTheme.effective(ctx, conv)
        return LinkFrame.ChatThemeInfo(
            conv = conv,
            id = c.id,
            stamp = c.file?.lastModified() ?: 0L,
            direct = !conv.startsWith("g_") && !PcLinkHub.peerOf(ctx, conv).isNullOrEmpty(),
            canGroup = canGroup(ctx, conv),
            incoming = ChatTheme.incoming(ctx, conv)?.theme.orEmpty(),
            outgoing = ChatTheme.outgoing(ctx, conv)?.theme.orEmpty()
        )
    }

    private fun canGroup(ctx: Context, conv: String): Boolean {
        if (!HiddenGroups.isHidden(conv)) return false
        val st = HiddenGroups.cached(ctx, conv) ?: return false
        val role = st.roleOf(SetupActivity.getUserPhoneHash(ctx)) ?: return false
        return role >= HiddenGroups.ROLE_ADMIN || st.perm("editSettings")
    }

    fun onFrame(ctx: Context, conn: LinkConnection, frame: LinkFrame) {
        val app = ctx.applicationContext
        pool.execute {
            try {
                when (frame) {
                    is LinkFrame.ChatThemeRequest -> conn.send(info(app, frame.conv))
                    is LinkFrame.ChatThemeSet -> {
                        val ok = apply(app, frame)
                        conn.send(LinkFrame.ChatThemeResult(frame.conv, frame.req, ok, frame.scope))
                        if (ok) app.sendBroadcast(Intent(ChatThemeSync.ACTION).setPackage(app.packageName).putExtra("conversationId", frame.conv))
                        else conn.send(info(app, frame.conv))
                    }
                    else -> Unit
                }
            } catch (e: Exception) {
                Log.w(TAG, "motyw: ${e.message}")
                if (frame is LinkFrame.ChatThemeSet) conn.send(LinkFrame.ChatThemeResult(frame.conv, frame.req, false, frame.scope))
            }
        }
    }

    private fun apply(ctx: Context, f: LinkFrame.ChatThemeSet): Boolean {
        val peer = PcLinkHub.peerOf(ctx, f.conv).orEmpty()
        when (f.scope) {
            LinkFrame.THEME_ACCEPT, LinkFrame.THEME_DECLINE ->
                return peer.isNotEmpty() && ChatThemeSync.respond(ctx, f.conv, peer, f.scope == LinkFrame.THEME_ACCEPT)
        }
        if (!ChatTheme.isValid(f.id)) return false
        val draft = if (f.id == ChatTheme.CUSTOM) draftFrom(ctx, f) ?: return false else null
        try {
            return when (f.scope) {
                LinkFrame.THEME_BOTH -> peer.isNotEmpty() && ChatThemeSync.propose(ctx, f.conv, peer, f.id, draft)
                LinkFrame.THEME_GROUP -> canGroup(ctx, f.conv) && GroupThemeSync.setForAll(ctx, f.conv, f.id, draft)
                else -> {
                    if (draft != null) {
                        val dst = ChatTheme.file(ctx, f.conv, ChatTheme.Slot.LOCAL)
                        dst.delete()
                        if (!draft.renameTo(dst)) draft.copyTo(dst, overwrite = true)
                    }
                    ChatTheme.setLocal(ctx, f.conv, f.id)
                    true
                }
            }
        } finally {
            draft?.delete()
        }
    }

    private fun draftFrom(ctx: Context, f: LinkFrame.ChatThemeSet): File? {
        val staged = PcLinkMedia.takeStaged(f.imageReq, LinkFrame.THEME_IMAGE_MAX_BYTES) ?: return null
        return try {
            if (ChatTheme.saveImage(ctx, f.conv, ChatTheme.Slot.DRAFT, Uri.fromFile(staged))) ChatTheme.file(ctx, f.conv, ChatTheme.Slot.DRAFT) else null
        } finally {
            staged.delete()
        }
    }

    fun themeFile(ctx: Context, conv: String): File? = ChatTheme.effective(ctx, conv).file?.takeIf { it.exists() }
}
