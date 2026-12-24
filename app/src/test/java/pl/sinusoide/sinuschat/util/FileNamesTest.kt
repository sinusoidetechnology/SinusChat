package pl.sinusoide.sinuschat.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FileNamesTest {

    @Test
    fun ordinaryNamesStay() {
        for (n in listOf("umowa.pdf", "Zdjęcie z wakacji (2).jpg", "привіт.docx", "照片.png", "a.b.c.tar.gz"))
            assertEquals(n, FileNames.clean(n))
    }

    @Test
    fun pathsCannotEscape() {
        for (n in listOf("../../shared_prefs/x.xml", "..\\..\\x", "/data/data/a", "C:\\Windows\\a.exe", "a/../b", "....//x")) {
            val c = FileNames.clean(n)
            assertFalse(c, c.contains('/') || c.contains('\\') || c.contains(':') || c.startsWith("."))
        }
    }

    @Test
    fun hiddenDirectionMarksAreReplaced() {
        assertEquals("raport_gpj.exe", FileNames.clean("raport\u202Egpj.exe"))
        assertEquals("a_b_c.txt", FileNames.clean("a\u200Fb\u2066c.txt"))
        assertEquals("a_b.txt", FileNames.clean("a\u0000b.txt"))
    }

    @Test
    fun emptyAndLongNames() {
        for (n in listOf(null, "", "   ", "...", ". .")) assertEquals("plik", FileNames.clean(n))
        val long = FileNames.clean("x".repeat(500) + ".pdf")
        assertTrue(long.length <= 120 && long.endsWith(".pdf"))
    }
}
