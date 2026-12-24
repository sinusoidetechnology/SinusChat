package pl.sinusoide.sinuschat

import android.content.Context
import android.provider.OpenableColumns
import android.system.Os
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import pl.sinusoide.sinuschat.crypto.DbKeyManager
import pl.sinusoide.sinuschat.crypto.PinTie
import pl.sinusoide.sinuschat.crypto.SealedFile
import pl.sinusoide.sinuschat.data.MessageEntity
import pl.sinusoide.sinuschat.data.SinusChatDatabase
import pl.sinusoide.sinuschat.decoy.Decoy
import pl.sinusoide.sinuschat.setup.SetupActivity
import pl.sinusoide.sinuschat.util.BackupArchive
import pl.sinusoide.sinuschat.util.BackupManager
import pl.sinusoide.sinuschat.util.BackupRestore
import pl.sinusoide.sinuschat.util.MediaIo
import pl.sinusoide.sinuschat.util.MediaManager
import pl.sinusoide.sinuschat.util.RecoveryKey
import pl.sinusoide.sinuschat.util.SealedProvider
import java.io.File
import java.security.MessageDigest
import kotlin.random.Random

@RunWith(AndroidJUnit4::class)
class SealedStorageTest {

    private val ctx: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val dir = File(ctx.cacheDir, "sealed_test")
    private val sizes = listOf(0, 1, 15, 65_535, 65_536, 65_537, 131_072, 1_000_003)

    @Before
    fun onlyInTestApp() = assumeTrue(ctx.packageName != "pl.sinusoide.sinuschat")

    @After
    fun clean() { dir.deleteRecursively() }

    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    private fun sealed(size: Int): Pair<File, ByteArray> {
        val data = Random.nextBytes(size)
        val file = File(dir, "f$size.bin")
        MediaIo.sealForDevice(file) { it.write(data) }
        return file to data
    }

    @Test
    fun pinKeyIsStable() {
        val a = PinTie.mac("a".toByteArray())
        assertNotNull(a)
        assertArrayEquals(a, PinTie.mac("a".toByteArray()))
        assertFalse(a!!.contentEquals(PinTie.mac("b".toByteArray())))
    }

    @Test
    fun secretOpensOnlyWithItsPin() {
        val secret = Random.nextBytes(32)
        val start = System.currentTimeMillis()
        val wrapped = DbKeyManager.wrapWithPin(secret, "482913")
        assertTrue(DbKeyManager.isTied(wrapped))
        assertArrayEquals(secret, DbKeyManager.unwrapWithPin(wrapped, "482913"))
        assertNull(DbKeyManager.unwrapWithPin(wrapped, "482914"))
        assertNull(DbKeyManager.unwrapWithPin(wrapped.removePrefix("t1."), "482913"))
        Log.i("SEALTEST", "cztery operacje na PIN-ie ${System.currentTimeMillis() - start} ms")
    }

    @Test
    fun filesReadBack() {
        for (size in sizes) {
            val (file, data) = sealed(size)
            assertTrue(SealedFile.isSealed(file))
            assertEquals(size.toLong(), MediaIo.length(file))
            assertArrayEquals(data, MediaIo.readBytes(file))
        }
    }

    @Test
    fun otherAppsReadPlainContent() {
        for (size in sizes) {
            val (file, data) = sealed(size)
            val uri = SealedProvider.uriFor(ctx, file, "../umowa $size.pdf")
            assertEquals("application/pdf", ctx.contentResolver.getType(uri))
            ctx.contentResolver.query(uri, null, null, null, null)!!.use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("_umowa $size.pdf", c.getString(c.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)))
                assertEquals(size.toLong(), c.getLong(c.getColumnIndexOrThrow(OpenableColumns.SIZE)))
            }
            assertArrayEquals(data, ctx.contentResolver.openInputStream(uri)!!.use { it.readBytes() })
            if (size > 100) ctx.contentResolver.openFileDescriptor(uri, "r")!!.use { fd ->
                assertEquals(size.toLong(), fd.statSize)
                repeat(20) {
                    val from = Random.nextInt(size - 50)
                    val part = ByteArray(50)
                    assertEquals(50, Os.pread(fd.fileDescriptor, part, 0, 50, from.toLong()))
                    assertArrayEquals(data.copyOfRange(from, from + 50), part)
                }
            }
        }
    }

    private fun looksRandom(file: File): Boolean {
        val seen = IntArray(256)
        val data = file.readBytes()
        for (b in data) seen[b.toInt() and 0xFF]++
        val even = data.size / 256.0
        return data.size % 4096 == 0 && data.size >= 40_000 && seen.all { it > even * 0.6 && it < even * 1.4 }
    }

    @Test
    fun secondDatabaseTellsNothing() {
        assumeTrue(!Decoy.isConfigured(ctx))
        val file = ctx.getDatabasePath(SinusChatDatabase.DECOY_NAME)
        val former = ctx.getDatabasePath("sinuschat_decoy.db")
        ctx.deleteDatabase(file.name)
        Decoy.keepStandIn(ctx)
        assertTrue(looksRandom(file))
        val salt = file.readBytes().copyOf(16)
        val before = sha(file.readBytes())
        Decoy.keepStandIn(ctx)
        assertEquals(before, sha(file.readBytes()))
        Decoy.keepStandIn(ctx, refresh = true)
        assertTrue(before != sha(file.readBytes()) && looksRandom(file))
        assertArrayEquals(salt, file.readBytes().copyOf(16))
        val key = Random.nextBytes(32)
        val row = MessageEntity("probe", "conv", "f".repeat(64), "x".repeat(60_000), 1L)
        SinusChatDatabase.openFile(ctx, former.name, key).run { messageDao().insert(row); close() }
        assertTrue(looksRandom(former))
        Decoy.adoptFormerNames(ctx)
        assertFalse(former.exists())
        SinusChatDatabase.openFile(ctx, file.name, key).run { assertEquals(row.text, messageDao().getById("probe")?.text); close() }
        ctx.deleteDatabase(file.name)
        Decoy.keepStandIn(ctx)
        assertTrue(File(ctx.filesDir, "pending").isDirectory && looksRandom(file))
    }

    private fun mediaNow(): Map<String, String> {
        val owners = MediaManager.owners(ctx)
        return MediaManager.root(ctx).listFiles().orEmpty().flatMap { d ->
            d.listFiles().orEmpty().filter { MediaManager.isStored(it) }.map { "${owners[d.name]}/${it.name}" to sha(MediaIo.readBytes(it)) }
        }.toMap()
    }

    @Test
    fun backupBringsEverythingBack() {
        val dao = SinusChatDatabase.getInstance(ctx).messageDao()
        val before = dao.getAllSync().filter { it.expiresAtMs == null }
        val media = mediaNow()
        assumeTrue(before.isNotEmpty() && media.isNotEmpty())
        val key = RecoveryKey.generate()
        dir.mkdirs()
        val copy = File(dir, "kopia.scb")
        val stats = copy.outputStream().use { BackupManager.create(ctx, it, key, true) }
        assertEquals(before.size, stats.messages)
        val packed = HashMap<String, String>()
        BackupManager.open(copy.inputStream(), key).use { a ->
            while (true) {
                val e = a.next() ?: break
                if (e.type == BackupArchive.FILE) packed[e.name.removePrefix("media/")] = sha(a.readBytes())
            }
        }
        val ids = before.mapTo(HashSet()) { MediaManager.safeId(it.id) }
        val expected = media.filterKeys { it.substringAfterLast('/').substringBeforeLast('.') in ids }
        assertEquals(expected, packed)
        for (m in before) dao.deleteById(m.id)
        MediaManager.root(ctx).deleteRecursively()
        val result = BackupRestore.restore(ctx, BackupManager.open(copy.inputStream(), key), SetupActivity.getUserPhoneHash(ctx))
        assertEquals(before.size, result.messages)
        assertEquals(before.associateBy { it.id }.mapValues { it.value.text to it.value.timestampMs },
            dao.getAllSync().filter { it.expiresAtMs == null }.associateBy { it.id }.mapValues { it.value.text to it.value.timestampMs })
        assertEquals(expected, mediaNow())
        for (d in MediaManager.root(ctx).listFiles().orEmpty()) for (f in d.listFiles().orEmpty()) assertTrue(SealedFile.isSealed(f))
        Log.i("SEALTEST", "kopia: ${before.size} wiadomosci, ${packed.size} plikow, ${copy.length()} B")
    }
}
