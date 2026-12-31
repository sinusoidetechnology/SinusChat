package pl.sinusoide.sinuschat.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.sinusoide.sinuschat.data.MessageEntity

class NotesTest {

    private fun message(conv: String) = MessageEntity(
        id = "m", conversationId = conv, senderHash = "me", text = "t", timestampMs = 1L,
        status = MessageEntity.STATUS_PENDING
    )

    @Test
    fun onlyTheNotesConversationMatches() {
        assertTrue(Notes.isNotes("notes"))
        assertFalse(Notes.isNotes(null))
        assertFalse(Notes.isNotes(""))
        assertFalse(Notes.isNotes("g_notes"))
        assertFalse(Notes.isNotes("bt_notes"))
    }

    @Test
    fun notesNeedNoDelivery() {
        assertEquals(MessageEntity.STATUS_READ, Notes.settled(message(Notes.ID)).status)
        assertEquals(MessageEntity.STATUS_PENDING, Notes.settled(message("a_b")).status)
    }

    @Test
    fun voiceNotesHaveTheirOwnIds() {
        assertTrue(Notes.isNote(Notes.newId()))
        assertNotEquals(Notes.newId(), Notes.newId())
        assertFalse(Notes.isNote(java.util.UUID.randomUUID().toString()))
    }
}
