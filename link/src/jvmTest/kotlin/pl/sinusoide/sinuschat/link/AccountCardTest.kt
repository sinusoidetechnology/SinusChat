package pl.sinusoide.sinuschat.link

import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AccountCardTest {

    private val key = ByteArray(AccountCard.MAX_FILE) { (it * 31).toByte() }

    @Test
    fun passwordSurvivesExactly() {
        val card = AccountCard(AccountCard.EMAIL, "  jan@przyklad.pl ", " Zażółć \"gęślą\" {jaźń} \\ 日本 ")
        val back = assertNotNull(AccountCard.parse(assertNotNull(card.clean()).toJson()))
        assertEquals("jan@przyklad.pl", back.login)
        assertEquals(" Zażółć \"gęślą\" {jaźń} \\ 日本 ", back.password)
        assertEquals(AccountCard.EMAIL, back.kind)
        assertFalse(back.hasFile)
    }

    @Test
    fun keyFileSurvivesExactly() {
        val card = assertNotNull(AccountCard.withFile(AccountCard.ID, "root", "id_ed25519.pem", key))
        val back = assertNotNull(AccountCard.parse(card.toJson()))
        assertTrue(back.hasFile)
        assertEquals("id_ed25519.pem", back.fileName)
        assertEquals(key.size, back.fileSize)
        assertContentEquals(key, back.fileBytes())
        assertEquals("", back.password)
    }

    @Test
    fun largeEmptyAndBrokenFilesAreRefused() {
        assertNull(AccountCard.withFile(AccountCard.NAME, "root", "k", ByteArray(AccountCard.MAX_FILE + 1)))
        assertNull(AccountCard.withFile(AccountCard.NAME, "root", "k", ByteArray(0)))
        val broken = assertNotNull(AccountCard(login = "root", fileName = "k", fileData = "@@@", fileSize = 5).clean())
        assertFalse(broken.hasFile)
        assertEquals("", broken.fileData)
        val claimed = assertNotNull(AccountCard(login = "root", fileName = "k", fileSize = 5).clean())
        assertFalse(claimed.hasFile)
    }

    @Test
    fun emptyCardsDoNotExist() {
        assertNull(AccountCard().clean())
        assertNull(AccountCard(login = "   ").clean())
        assertNull(AccountCard.parse(null))
        assertNull(AccountCard.parse(""))
        assertNull(AccountCard.parse("nie json"))
        assertNull(AccountCard.parse("{}"))
    }

    @Test
    fun strangeValuesAreTamed() {
        val card = assertNotNull(AccountCard("root\u202E", "a\nb\u202Ec\u200B" + "x".repeat(999), "p\u0000q\n" + "y".repeat(5000)).clean())
        assertEquals(AccountCard.NAME, card.kind)
        assertTrue(card.login.startsWith("abcx"))
        assertEquals(AccountCard.MAX_LOGIN, card.login.length)
        assertTrue(card.password.startsWith("pqy"))
        assertEquals(AccountCard.MAX_PASSWORD, card.password.length)
        assertEquals("root", AccountCard.parse("{\"n\":\"root\",\"from\":\"future\"}")?.login)
    }

    @Test
    fun fileNamesCannotEscape() {
        assertEquals("passwd", AccountCard.safeName("../../etc/passwd"))
        assertEquals("klucz.pem", AccountCard.safeName("C:\\Users\\x\\klucz.pem"))
        assertEquals("gpj.exe", AccountCard.safeName("\u202Egpj.exe"))
        assertEquals("a.pem", AccountCard.safeName("a<>:\"|?*.pem. "))
        assertEquals("id_rsa", AccountCard.safeName(".id_rsa"))
        assertEquals("key", AccountCard.safeName("///"))
        assertEquals("key", AccountCard.safeName(" .. "))
        val long = AccountCard.safeName("n".repeat(300) + ".pem")
        assertEquals(AccountCard.MAX_FILE_NAME, long.length)
        assertTrue(long.endsWith(".pem"))
    }

    @Test
    fun nothingLeaksThroughPrinting() {
        val card = AccountCard(AccountCard.PHONE, "601", "tajne", "klucz.pem", Base64.encode(key), key.size)
        val message = ChatMessage(id = "m", conv = "c", sender = "s", at = 1L, account = card, kind = ChatMessage.KIND_ACCOUNT)
        for (text in listOf(card.toString(), message.toString(), LinkFrame.SendAccount("i", "c", card).toString())) {
            assertFalse(text.contains("tajne"), text)
            assertFalse(text.contains("601"), text)
            assertFalse(text.contains(card.fileData.take(12)), text)
        }
    }

    @Test
    fun computerGetsTheNameButNotTheFile() {
        val card = assertNotNull(AccountCard.withFile(AccountCard.NAME, "root", "id_rsa", key))
        val shown = card.withoutFile()
        assertTrue(shown.hasFile)
        assertNull(shown.fileBytes())
        val message = ChatMessage(id = "m", conv = "c", sender = "s", at = 1L, account = shown, kind = ChatMessage.KIND_ACCOUNT)
        val frame = LinkFrame.Messages("c", listOf(message), LinkFrame.MODE_LATEST, more = false)
        val text = LinkFrame.encode(frame)
        assertTrue(text.length < 1_000)
        assertEquals(frame, LinkFrame.decode(text))
    }

    @Test
    fun framesKeepTheirNames() {
        val card = assertNotNull(AccountCard.withFile(AccountCard.NAME, "root", "id_rsa", key))
        val frame = LinkFrame.SendAccount("i", "c", card, "r")
        val text = LinkFrame.encode(frame)
        assertTrue(text.contains("\"t\":\"send_account\""))
        assertTrue(text.length < LinkProtocol.MAX_FRAME_BYTES)
        assertEquals(frame, LinkFrame.decode(text))
        assertEquals(emptyList(), (LinkFrame.decode("{\"t\":\"hello\",\"name\":\"n\",\"app\":\"a\"}") as LinkFrame.Hello).features)
        val hello = LinkFrame.Hello("n", "a", features = listOf(LinkFrame.FEATURE_ACCOUNT))
        assertEquals(hello, LinkFrame.decode(LinkFrame.encode(hello)))
    }
}
