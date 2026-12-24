package pl.sinusoide.sinuschat.call

import android.content.Context
import pl.sinusoide.sinuschat.R
import pl.sinusoide.sinuschat.messenger.MessageRepository
import pl.sinusoide.sinuschat.util.AppExecutor
import pl.sinusoide.sinuschat.util.LocaleManager

enum class CallNote(val kind: String, private val voice: Int, private val video: Int) {

    REJECTED("call_declined", R.string.call_note_rejected, R.string.call_note_rejected_video),
    NO_ANSWER("call_missed", R.string.call_note_no_answer, R.string.call_note_no_answer_video);

    fun text(ctx: Context, isVideo: Boolean): String =
        LocaleManager.wrap(ctx).getString(if (isVideo) video else voice)

    fun write(ctx: Context, conversationId: String, isVideo: Boolean) {
        val app = ctx.applicationContext
        val label = text(app, isVideo)
        AppExecutor.io { MessageRepository.insertSystemMessage(app, conversationId, label, kind) }
    }

    companion object {
        fun ofReject(reason: String): CallNote? = when (reason) {
            "", "declined" -> REJECTED
            "timeout", "busy" -> NO_ANSWER
            else -> null
        }
    }
}
