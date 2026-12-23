package pl.sinusoide.sinuschat.link

import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.io.encoding.Base64
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SiteCardTest {

    private fun picture(w: Int, h: Int, format: String): ByteArray = ByteArrayOutputStream().also {
        assertTrue(ImageIO.write(BufferedImage(w, h, BufferedImage.TYPE_INT_RGB), format, it))
    }.toByteArray()

    private val login = assertNotNull(AccountCard(AccountCard.NAME, "root", "tajne").clean())

    @Test
    fun linksAreCompletedOrRefused() {
        assertEquals("https://allegro.pl", SiteLink.normalize(" allegro.pl "))
        assertEquals("https://allegro.pl/Moje?a=B#c", SiteLink.normalize("Allegro.PL/Moje?a=B#c"))
        assertEquals("http://192.168.1.1:8080/", SiteLink.normalize("HTTP://192.168.1.1:8080/"))
        assertEquals("https://192.168.0.1", SiteLink.normalize("192.168.0.1"))
        assertEquals("http://nas/login", SiteLink.normalize("http://nas/login"))
        assertEquals("https://żółw.pl", SiteLink.normalize("żółw.pl"))
        for (bad in listOf("", "  ", "allegro", "allegro.", "allegro.p", "a b.pl", "javascript:alert(1)", "ftp://a.pl", "file:///etc/passwd",
            "https://bank.pl@zly.pl", "https://bank.pl\\@zly.pl", "https://", "999.1.1.1", "a.pl:99999", "a.pl:x", "https://" + "a".repeat(600) + ".pl"))
            assertNull(SiteLink.normalize(bad), bad)
        assertEquals("allegro.pl", SiteLink.host("https://allegro.pl:444/x"))
    }

    @Test
    fun accountKeepsTitleLinkAndIcon() {
        val icon = picture(64, 64, "png")
        val card = assertNotNull(login.withSite("  Panel\nserwera\u202E ", "sinusoide.pl/panel", icon))
        val back = assertNotNull(AccountCard.parse(card.toJson()))
        assertEquals("Panel serwera", back.title)
        assertEquals("https://sinusoide.pl/panel", back.site)
        assertContentEquals(icon, back.iconBytes())
        assertEquals("tajne", back.password)
        assertEquals(card.icon, card.withoutFile().icon)
        val plain = assertNotNull(login.withSite("", "", null))
        assertEquals(login, plain)
        assertEquals(login.toJson(), plain.toJson())
        assertNull(AccountCard(title = "Sam tytuł", site = "a.pl").clean())
    }

    @Test
    fun onlySmallRealPicturesPass() {
        fun kept(b: ByteArray) = assertNotNull(login.copy(icon = Base64.encode(b)).clean()).icon.isNotEmpty()
        assertTrue(kept(picture(128, 128, "png")))
        assertTrue(!kept(picture(129, 20, "png")))
        assertTrue(!kept("<svg onload=x>".repeat(4).encodeToByteArray()))
        assertTrue(!kept(picture(64, 64, "png") + ByteArray(AccountCard.MAX_ICON)))
        assertTrue(!kept(ByteArray(0)))
        val huge = picture(8, 8, "png").also { it[16] = 0x7F }
        assertTrue(!kept(huge))
        assertEquals("", assertNotNull(login.copy(icon = "@@@").clean()).icon)
        repeat(3000) { seed ->
            val r = Random(seed)
            val noise = r.nextBytes(r.nextInt(80))
            if (noise.size > 3) { noise[0] = 0xFF.toByte(); noise[1] = 0xD8.toByte(); noise[2] = 0xFF.toByte() }
            PictureCheck.size(noise)
        }
    }

    @Test
    fun previewSurvivesAndIsTamed() {
        val photo = picture(480, 252, "jpg")
        val icon = picture(64, 64, "png")
        val p = assertNotNull(SitePreview.of("https://a.pl/x", "Tytuł\n\n" + "t".repeat(300), "Opis", photo, icon))
        val back = assertNotNull(SitePreview.parse(p.toJson()))
        assertEquals(SitePreview.MAX_TITLE, back.title.length)
        assertContentEquals(photo, back.imageBytes())
        assertContentEquals(icon, back.iconBytes())
        assertNull(SitePreview.of("https://a.pl", null, null, picture(1025, 10, "jpg"), icon))
        assertNull(SitePreview.of("", "a", null, null, null))
        assertNull(SitePreview.parse("[]"))
        assertEquals("SitePreview", p.toString())
    }

    @Test
    fun framesKeepTheirNames() {
        val ask = LinkFrame.SiteIconGet("1", "https://a.pl")
        assertTrue(LinkFrame.encode(ask).contains("\"t\":\"site_icon_get\""))
        assertEquals(ask, LinkFrame.decode(LinkFrame.encode(ask)))
        val reply = LinkFrame.SiteIcon("1")
        assertEquals(reply, LinkFrame.decode(LinkFrame.encode(reply)))
    }
}
