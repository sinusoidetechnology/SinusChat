package pl.sinusoide.sinuschat

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import pl.sinusoide.sinuschat.call.CallNote
import pl.sinusoide.sinuschat.data.MessageEntity
import pl.sinusoide.sinuschat.data.SinusChatDatabase

@RunWith(AndroidJUnit4::class)
class CallNoteChatTest {

    private val ctx: Context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun noteLandsInTheChat() {
        assumeTrue(ctx.packageName != "pl.sinusoide.sinuschat")
        val conv = InstrumentationRegistry.getArguments().getString("conv") ?: "note_test"
        val since = System.currentTimeMillis()
        CallNote.REJECTED.write(ctx, conv, false)
        Thread.sleep(300)
        CallNote.NO_ANSWER.write(ctx, conv, true)
        val db = SinusChatDatabase.getInstance(ctx).openHelper.readableDatabase
        val end = since + 5_000
        var found = emptyList<Triple<String, String, String>>()
        while (found.size < 2 && System.currentTimeMillis() < end) {
            Thread.sleep(100)
            found = db.query("SELECT text, fileId, status FROM messages WHERE conversationId = ? AND isSystemMessage = 1 " +
                "AND timestampMs >= ? ORDER BY timestampMs", arrayOf<Any>(conv, since)).use { c ->
                buildList { while (c.moveToNext()) add(Triple(c.getString(0), c.getString(1), c.getString(2))) }
            }
        }
        assertEquals(listOf(
            Triple(CallNote.REJECTED.text(ctx, false), "call_declined", MessageEntity.STATUS_READ),
            Triple(CallNote.NO_ANSWER.text(ctx, true), "call_missed", MessageEntity.STATUS_READ)
        ), found)
        assertTrue(found[0].first != found[1].first)
        if (conv == "note_test") SinusChatDatabase.getInstance(ctx).openHelper.writableDatabase
            .execSQL("DELETE FROM messages WHERE conversationId = ?", arrayOf<Any>(conv))
    }
}
