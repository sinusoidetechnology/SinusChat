package pl.sinusoide.sinuschat

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import pl.sinusoide.sinuschat.crypto.DbCrypto
import pl.sinusoide.sinuschat.crypto.DbSwap
import pl.sinusoide.sinuschat.data.MessageEntity
import pl.sinusoide.sinuschat.data.SinusChatDatabase
import java.io.File

@RunWith(AndroidJUnit4::class)
class DbConversionTest {

    private class Apart(base: Context, private val dir: File) : ContextWrapper(base) {
        override fun getApplicationContext(): Context = this
        override fun getDatabasePath(name: String): File = File(dir, name)
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
            super.getSharedPreferences("dbtest_$name", mode)
    }

    private val target: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val dir = File(target.cacheDir, "db_conversion")
    private val ctx = Apart(target, dir)
    private val db = File(dir, SinusChatDatabase.MAIN_NAME)
    private val key = ByteArray(32) { (it * 7 + 3).toByte() }

    @Before
    fun prepare() {
        assumeTrue(target.packageName != "pl.sinusoide.sinuschat")
        dir.deleteRecursively()
        dir.mkdirs()
    }

    @After
    fun clean() {
        dir.deleteRecursively()
        target.deleteSharedPreferences("dbtest_db_key_store")
    }

    private fun message(n: Int) = MessageEntity(id = "m$n", conversationId = "a_b", senderHash = "a", text = "wiadomość $n",
        timestampMs = 1_700_000_000_000L + n)

    private fun plainBase(count: Int) {
        val made = File(dir, "made.db")
        val room = Room.databaseBuilder(ctx, SinusChatDatabase::class.java, "made.db").build()
        for (n in 0 until count / 2) room.messageDao().insert(message(n))
        room.openHelper.writableDatabase.query("PRAGMA wal_checkpoint(TRUNCATE)").use { it.moveToFirst() }
        for (n in count / 2 until count) room.messageDao().insert(message(n))
        for (end in listOf("", "-wal")) File(made.path + end).copyTo(File(db.path + end), overwrite = true)
        room.close()
        for (end in listOf("", "-wal", "-shm")) File(made.path + end).delete()
        assertTrue(File(db.path + "-wal").length() > 0)
    }

    private fun texts(): List<String> {
        val room = SinusChatDatabase.openFile(ctx, SinusChatDatabase.MAIN_NAME, key)
        return try { (0 until 200).mapNotNull { room.messageDao().getById("m$it")?.text } } finally { room.close() }
    }

    @Test
    fun messagesFromTheJournalSurvive() {
        plainBase(200)
        assertEquals(DbSwap.Trouble.NONE, DbCrypto.ensureEncrypted(ctx, key))
        assertTrue(DbCrypto.isDbEncrypted(ctx))
        assertFalse(File(db.path + "-wal").exists())
        assertEquals((0 until 200).map { "wiadomość $it" }, texts())
    }

    @Test
    fun olderVersionIsStillMigrated() {
        plainBase(200)
        SQLiteDatabase.openDatabase(db.path, null, SQLiteDatabase.OPEN_READWRITE).use {
            it.execSQL("ALTER TABLE messages DROP COLUMN preview")
            it.version = 10
        }
        assertEquals(DbSwap.Trouble.NONE, DbCrypto.ensureEncrypted(ctx, key))
        assertEquals(200, texts().size)
    }

    @Test
    fun damagedBaseIsNotTouched() {
        plainBase(200)
        File(db.path + "-wal").delete()
        val bytes = db.readBytes()
        for (i in 4096 until bytes.size) bytes[i] = (i * 31).toByte()
        db.writeBytes(bytes)
        assertEquals(DbSwap.Trouble.DAMAGED, DbCrypto.ensureEncrypted(ctx, key))
        assertArrayEquals(bytes, db.readBytes())
        assertFalse(File(dir, "migration_tmp.db").exists())
    }

    @Test
    fun interruptedOldConversionIsRestored() {
        plainBase(200)
        assertEquals(DbSwap.Trouble.NONE, DbCrypto.ensureEncrypted(ctx, ByteArray(32) { 1 }))
        val lost = db.readBytes()
        plainBase(200)
        SQLiteDatabase.openDatabase(db.path, null, SQLiteDatabase.OPEN_READWRITE).use { d ->
            d.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() }
        }
        db.copyTo(File(db.path + ".plainbak"), overwrite = true)
        db.writeBytes(lost)
        assertEquals(DbSwap.Trouble.NONE, DbCrypto.ensureEncrypted(ctx, key))
        assertFalse(File(db.path + ".plainbak").exists())
        assertEquals(200, texts().size)
    }
}
