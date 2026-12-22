package pl.sinusoide.sinuschat.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkCleanerTest {

    private fun clean(s: String) = LinkCleaner.clean(null, s, network = false)

    @Test fun youtubeKeepsVideoAndTimeDropsSi() {
        assertEquals("https://youtu.be/dQw4w9WgXcQ?t=42", clean("https://youtu.be/dQw4w9WgXcQ?si=AbCdEf123&t=42"))
        assertEquals("https://www.youtube.com/watch?v=abc", clean("https://www.youtube.com/watch?v=abc&pp=ygUF&feature=shared"))
    }

    @Test fun tiktokDropsWholeQuery() {
        assertEquals("https://www.tiktok.com/@user/video/7300000000000000000",
            clean("https://www.tiktok.com/@user/video/7300000000000000000?is_from_webapp=1&sender_device=pc&_r=1&u_code=xyz"))
    }

    @Test fun instagramAndUtm() {
        assertEquals("https://www.instagram.com/reel/Cxyz/", clean("https://www.instagram.com/reel/Cxyz/?igsh=MWQ1ZGUxMzBkMA=="))
        assertEquals("https://example.com/a?id=5", clean("https://example.com/a?utm_source=x&id=5&fbclid=IwAR0"))
    }

    @Test fun twitterOnlyDropsOnItsHost() {
        assertEquals("https://x.com/user/status/1", clean("https://x.com/user/status/1?s=20&t=abc"))
        assertEquals("https://example.com/?s=search", clean("https://example.com/?s=search"))
    }

    @Test fun textAroundLinksStays() {
        assertEquals("zobacz https://youtu.be/x ok!", clean("zobacz https://youtu.be/x?si=1 ok!"))
        assertEquals("bez linku", clean("bez linku"))
    }

    @Test fun shortTiktokNeedsNetwork() {
        assertTrue(LinkCleaner.needsNetwork("https://vm.tiktok.com/ZMabc123/"))
        assertFalse(LinkCleaner.needsNetwork("https://www.tiktok.com/@a/video/1"))
    }
}
