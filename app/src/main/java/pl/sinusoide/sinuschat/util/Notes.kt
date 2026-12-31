package pl.sinusoide.sinuschat.util

import android.content.Context
import android.content.Intent
import org.json.JSONArray
import org.json.JSONObject
import pl.sinusoide.sinuschat.R
import pl.sinusoide.sinuschat.data.MessageEntity
import pl.sinusoide.sinuschat.decoy.Decoy

object Notes {

    const val ID = "notes"
    const val LOCAL = "local"
    const val ID_PREFIX = "note_"
    const val COLOR = "#E5A50A"

    fun isNotes(conversationId: String?): Boolean = conversationId == ID

    fun isNote(messageId: String): Boolean = messageId.startsWith(ID_PREFIX)

    fun newId(): String = ID_PREFIX + java.util.UUID.randomUUID().toString()

    fun name(ctx: Context): String = LocaleManager.wrap(ctx).getString(R.string.notes_title)

    fun isAvailable(ctx: Context): Boolean = !Decoy.isHidden(ctx, ID)

    fun isEnabled(ctx: Context): Boolean = ExperimentalFeatures.isNotesEnabled(ctx) && isAvailable(ctx)

    fun settled(entity: MessageEntity): MessageEntity =
        if (isNotes(entity.conversationId)) entity.copy(status = MessageEntity.STATUS_READ) else entity

    fun row(ctx: Context, lastAt: Long): JSONObject? {
        if (!isEnabled(ctx)) return null
        return JSONObject()
            .put("id", ID)
            .put("other_hash", "")
            .put("other_name", name(ctx))
            .put("is_group", false)
            .put("last_message_at", maxOf(lastAt, ExperimentalFeatures.notesSince(ctx)))
            .put("unread_count", 0)
            .put("is_online", false)
            .put("last_heartbeat_ms", 0)
            .put("last_seen_ms", 0)
    }

    fun inList(ctx: Context, rows: JSONArray?): JSONArray? {
        val own = row(ctx, 0L)
        val at = rows?.let { r -> (0 until r.length()).firstOrNull { isNotes(r.optJSONObject(it)?.optString("id")) } }
        return when {
            own != null && at == null -> (rows ?: JSONArray()).put(own)
            own == null && at != null -> rows.apply { remove(at) }
            else -> rows
        }
    }

    fun setEnabled(ctx: Context, on: Boolean) {
        val app = ctx.applicationContext
        if (Decoy.active) Decoy.showForSession(ID, on)
        if (!Decoy.active || on && !ExperimentalFeatures.isNotesEnabled(app)) ExperimentalFeatures.setNotesEnabled(app, on)
        if (!on) ChatPins.setPinned(app, ID, false)
        AppExecutor.disk {
            pl.sinusoide.sinuschat.pclink.PcLinkHub.refreshChats()
            pl.sinusoide.sinuschat.pclink.PcLinkHub.onPrivacyChanged()
            app.sendBroadcast(Intent("pl.sinusoide.sinuschat.REFRESH_CONVERSATIONS").setPackage(app.packageName))
        }
    }
}
