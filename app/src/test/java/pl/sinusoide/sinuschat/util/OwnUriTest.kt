package pl.sinusoide.sinuschat.util

import org.junit.Assert.assertEquals
import org.junit.Test

class OwnUriTest {

    private val pkg = "pl.sinusoide.sinuschat"

    @Test
    fun ownAddressesAreRecognised() {
        for (a in listOf("$pkg.media", "$pkg.fileprovider", pkg, "0@$pkg.media", "10@$pkg.fileprovider", "a@0@$pkg.media"))
            assertEquals(a, true, OwnUri.isOwn(a, pkg))
        for (a in listOf(null, "", "com.android.providers.media.documents", "${pkg}x.media", "pl.sinusoide", "$pkg.media@inna.apka"))
            assertEquals("$a", false, OwnUri.isOwn(a, pkg))
    }

    @Test
    fun onlySealedLinksCannotBeGuessed() {
        assertEquals(false, OwnUri.isGuessable("$pkg.media", pkg))
        assertEquals(false, OwnUri.isGuessable("0@$pkg.media", pkg))
        assertEquals(true, OwnUri.isGuessable("$pkg.fileprovider", pkg))
        assertEquals(true, OwnUri.isGuessable("0@$pkg.fileprovider", pkg))
        assertEquals(false, OwnUri.isGuessable("inna.apka.pliki", pkg))
    }
}
