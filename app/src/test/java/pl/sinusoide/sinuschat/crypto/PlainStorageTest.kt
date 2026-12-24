package pl.sinusoide.sinuschat.crypto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class PlainStorageTest {

    private val root = File("src/main/java/pl/sinusoide/sinuschat")
    private val sources = root.walkTopDown().filter { it.extension == "kt" }.associateWith { it.readText() }

    @Test
    fun onlyKnownFilesOpenPlainSettings() {
        val allowed = setOf("DbKeyManager.kt", "ThemeManager.kt", "LocaleManager.kt", "SecurePrefs.kt", "SealedPrefs.kt")
        val found = sources.filterValues { "getSharedPreferences(" in it || "getPreferences(" in it }.keys.map { it.name }.toSet()
        assertEquals(allowed, found)
    }

    @Test
    fun everySealedNameIsListed() {
        val call = Regex("""sealedPrefs\((\w+|"[^"]+")\)""")
        var seen = 0
        for ((file, text) in sources) {
            for (m in call.findAll(text)) {
                val arg = m.groupValues[1]
                if (arg == "name") continue
                val name = if (arg.startsWith("\"")) arg.trim('"')
                    else Regex("""val $arg\s*=\s*"([^"]+)"""").find(text)?.groupValues?.get(1)
                assertTrue("${file.name}: nie znam nazwy $arg", name != null)
                assertTrue("${file.name}: $name nie jest na liście", name in SealedPrefs.NAMES)
                seen++
            }
        }
        assertTrue(seen > 150)
        assertEquals(SealedPrefs.NAMES.size, SealedPrefs.NAMES.toSet().size)
        assertTrue(SealedPrefs.PLAIN.none { it in SealedPrefs.NAMES })
    }
}
