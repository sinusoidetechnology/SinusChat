package pl.sinusoide.sinuschat.util

import org.junit.Assert.assertEquals
import org.junit.Test

class IconPlacesTest {

    private fun places(html: String) = LinkPreviewHelper.iconPlaces(html, "https://www.a.pl/dir/page")

    @Test
    fun findsIconsInAnyOrderAndPrefersTheLargeOne() {
        assertEquals(
            listOf("https://www.a.pl/touch.png", "https://cdn.a.pl/i.png?x=1&y=2", "https://www.a.pl/dir/fav.ico"),
            places("""<LINK href="//cdn.a.pl/i.png?x=1&amp;y=2" rel='icon'><link rel="shortcut icon" href=fav.ico>
                <link rel="apple-touch-icon" sizes="180x180" href="/touch.png"><link rel="stylesheet" href="/s.css">""")
        )
    }

    @Test
    fun skipsWhatCannotBeDrawn() {
        assertEquals(emptyList<String>(), places("""<link rel="icon" href="/a.svg?v=2"><link rel="icon" type="image/svg+xml" href="/b">
            <link rel="icon" href="data:image/png;base64,AAAA"><link rel="mask-icon" href="/m.png"><link rel="icon">"""))
        assertEquals(emptyList<String>(), places(""))
    }
}
