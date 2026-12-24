package pl.sinusoide.sinuschat.crypto

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlin.experimental.xor

class DbSwapTest {

    private class SQLiteFullException : RuntimeException("database or disk is full")

    private class FakeEngine : DbSwap.Engine {
        var failure: Throwable? = null
        var leavesJournal = false
        var sealed = 0

        override fun seal(from: File, to: File, pass: ByteArray) {
            sealed++
            to.writeBytes(byteArrayOf(1, 2, 3))
            failure?.let { throw it }
            val wal = File(from.path + "-wal")
            to.writeBytes(cipher(from.readBytes() + (if (wal.exists()) wal.readBytes() else ByteArray(0)), pass))
            if (!leavesJournal) wal.delete()
        }

        override fun opens(file: File, pass: ByteArray): Boolean = plain(file, pass).startsWith(HEAD)
    }

    private lateinit var dir: File
    private lateinit var db: File
    private lateinit var wal: File
    private lateinit var copy: File
    private val engine = FakeEngine()
    private val pass = "klucz".toByteArray()

    @Before
    fun open() {
        dir = Files.createTempDirectory("dbswap").toFile()
        db = File(dir, "chat.db")
        wal = File(dir, "chat.db-wal")
        copy = File(dir, "chat.db.plainbak")
    }

    @After
    fun close() { dir.deleteRecursively() }

    private fun swap() = DbSwap(db, engine)

    @Test
    fun plainBaseWithPendingChangesKeepsEverything() {
        db.writeText("$HEAD stare ")
        wal.writeText("nowe")
        assertEquals(DbSwap.Trouble.NONE, swap().ensure(pass))
        assertEquals("$HEAD stare nowe", plain(db, pass))
        assertTrue(swap().isSealed())
        assertEquals(listOf("chat.db"), dir.list()!!.sorted())
    }

    @Test
    fun failureLeavesOldBaseUntouched() {
        db.writeText("$HEAD stare ")
        wal.writeText("nowe")
        for ((error, trouble) in listOf(
            IOException("zajęta") to DbSwap.Trouble.BUSY,
            DbSwap.DamagedException("uszkodzona") to DbSwap.Trouble.DAMAGED,
            SQLiteFullException() to DbSwap.Trouble.SPACE,
            IOException("zapis", SQLiteFullException()) to DbSwap.Trouble.SPACE
        )) {
            engine.failure = error
            assertEquals(trouble, swap().ensure(pass))
            assertEquals("$HEAD stare ", db.readText())
            assertEquals("nowe", wal.readText())
            assertEquals(listOf("chat.db", "chat.db-wal"), dir.list()!!.sorted())
        }
        engine.failure = null
        assertEquals(DbSwap.Trouble.NONE, swap().ensure(pass))
        assertEquals("$HEAD stare nowe", plain(db, pass))
    }

    @Test
    fun unmergedJournalStopsTheSwap() {
        db.writeText("$HEAD stare ")
        wal.writeText("nowe")
        engine.leavesJournal = true
        assertEquals(DbSwap.Trouble.BUSY, swap().ensure(pass))
        assertEquals("$HEAD stare ", db.readText())
        assertEquals("nowe", wal.readText())
    }

    @Test
    fun sealedBaseIsLeftAlone() {
        val content = cipher("$HEAD dane".toByteArray(), pass)
        db.writeBytes(content)
        wal.writeText("dziennik")
        assertEquals(DbSwap.Trouble.NONE, swap().ensure(pass))
        assertArrayEquals(content, db.readBytes())
        assertEquals("dziennik", wal.readText())
        assertEquals(0, engine.sealed)
    }

    @Test
    fun interruptedOldSwapComesBackFromThePlainCopy() {
        db.writeBytes(cipher("$HEAD dane".toByteArray(), "zgubiony".toByteArray()))
        copy.writeText("$HEAD dane")
        assertFalse(swap().dropWithoutKey())
        assertEquals(DbSwap.Trouble.NONE, swap().ensure(pass))
        assertEquals("$HEAD dane", plain(db, pass))
        assertFalse(copy.exists())
    }

    @Test
    fun missingBaseComesBackFromThePlainCopy() {
        copy.writeText("$HEAD dane")
        assertEquals(DbSwap.Trouble.NONE, swap().ensure(pass))
        assertEquals("$HEAD dane", plain(db, pass))
    }

    @Test
    fun finishedOldSwapDropsThePlainCopy() {
        val content = cipher("$HEAD nowsze dane".toByteArray(), pass)
        db.writeBytes(content)
        copy.writeText("$HEAD dane")
        assertEquals(DbSwap.Trouble.NONE, swap().ensure(pass))
        assertArrayEquals(content, db.readBytes())
        assertFalse(copy.exists())
    }

    @Test
    fun sealedBaseWithoutKeyIsDropped() {
        assertFalse(swap().dropWithoutKey())
        db.writeText("$HEAD dane")
        assertFalse(swap().dropWithoutKey())
        assertTrue(db.exists())
        db.writeBytes(cipher("$HEAD dane".toByteArray(), "zgubiony".toByteArray()))
        wal.writeText("dziennik")
        assertTrue(swap().dropWithoutKey())
        assertTrue(dir.list()!!.isEmpty())
    }

    @Test
    fun nothingToDoWithoutABase() {
        assertEquals(DbSwap.Trouble.NONE, swap().ensure(pass))
        assertTrue(dir.list()!!.isEmpty())
        assertFalse(swap().isSealed())
    }

    private companion object {
        const val HEAD = "SQLite format 3"

        fun cipher(data: ByteArray, pass: ByteArray) = ByteArray(data.size) { data[it] xor (pass[it % pass.size].toInt() or 0x80).toByte() }

        fun plain(file: File, pass: ByteArray) = String(cipher(file.readBytes(), pass), Charsets.UTF_8)
    }
}
