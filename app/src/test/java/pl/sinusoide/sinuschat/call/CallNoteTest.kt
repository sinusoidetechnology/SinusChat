package pl.sinusoide.sinuschat.call

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CallNoteTest {

    @Test
    fun declinedCallIsNoted() {
        assertEquals(CallNote.REJECTED, CallNote.ofReject("declined"))
        assertEquals(CallNote.REJECTED, CallNote.ofReject(""))
    }

    @Test
    fun ringingOutOrBusyMeansNoAnswer() {
        assertEquals(CallNote.NO_ANSWER, CallNote.ofReject("timeout"))
        assertEquals(CallNote.NO_ANSWER, CallNote.ofReject("busy"))
    }

    @Test
    fun serverRefusalIsNotBlamedOnThePerson() {
        for (reason in listOf("limit", "account_deleted", "group_call_forbidden", "gone")) assertNull(reason, CallNote.ofReject(reason))
    }

    @Test
    fun iconsKnownToOlderComputersAreUsed() {
        assertEquals("call_declined", CallNote.REJECTED.kind)
        assertEquals("call_missed", CallNote.NO_ANSWER.kind)
    }
}
