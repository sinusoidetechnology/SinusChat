package pl.sinusoide.sinuschat.call

import android.content.Context
import org.json.JSONObject
import pl.sinusoide.sinuschat.R
import pl.sinusoide.sinuschat.data.SinusChatDatabase
import pl.sinusoide.sinuschat.util.AppExecutor
import pl.sinusoide.sinuschat.util.ContactCache
import pl.sinusoide.sinuschat.util.LockedInbox
import pl.sinusoide.sinuschat.util.ServerTime
import java.util.concurrent.ConcurrentHashMap

object MissedCalls {

    private const val SLACK_MS = 20_000L
    private const val FIELD_TOLD = "_told"

    class Notice(val conversationId: String, val from: String, val isVideo: Boolean, val startedAt: Long, val endedAt: Long)

    private val rang = ConcurrentHashMap<String, Long>()

    fun noteRinging(conversationId: String) { rang[conversationId] = System.currentTimeMillis() }

    fun sameCall(notice: Notice, at: Long): Boolean =
        at in notice.startedAt - SLACK_MS..notice.endedAt + SLACK_MS

    fun notice(conversationId: String, from: String, isVideo: Boolean, sentAt: Long, lastedMs: Long, clockOffset: Long): Notice {
        val end = sentAt - clockOffset
        return Notice(conversationId, from, isVideo, end - lastedMs.coerceIn(0L, CallSignal.MISSED_MAX_MS), end)
    }

    fun take(ctx: Context, envelope: JSONObject, dbOpen: Boolean, strangerBlocked: (String) -> Boolean): Boolean {
        val sentAt = envelope.optLong("createdAt", 0L).takeIf { it > 0L } ?: ServerTime.now()
        val n = CallSignal.missedNotice(ctx, envelope.optString("conversationId"), envelope.optString("senderHash"),
            envelope.optString("payloadB64"), sentAt) ?: return false
        if (strangerBlocked(n.conversationId)) return true
        val app = ctx.applicationContext
        val told = envelope.optBoolean(FIELD_TOLD, false)
        if (rang[n.conversationId]?.let { sameCall(n, it) } == true) return true
        if (!dbOpen) {
            LockedInbox.add(app, JSONObject(envelope.toString()).put(FIELD_TOLD, true).toString())
            if (!told) show(app, n, notify = true, write = false)
            return true
        }
        AppExecutor.io {
            val known = SinusChatDatabase.getInstance(app).callDao().startsBetween(n.conversationId,
                n.startedAt - SLACK_MS, n.endedAt + SLACK_MS) > 0
            if (!known) show(app, n, notify = !told, write = true)
        }
        return true
    }

    private fun show(app: Context, n: Notice, notify: Boolean, write: Boolean) = AppExecutor.main {
        val name = ContactCache.getName(app, n.from) ?: app.getString(R.string.caller_unknown)
        CallNotifier.showEarlierMissedCall(app, n.conversationId, n.from, name, n.isVideo, n.startedAt, notify, write)
    }
}
