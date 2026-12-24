package pl.sinusoide.sinuschat

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.Base64
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import pl.sinusoide.sinuschat.crypto.SealedFile
import pl.sinusoide.sinuschat.data.MessageEntity
import pl.sinusoide.sinuschat.data.SinusChatDatabase
import pl.sinusoide.sinuschat.link.LinkAuthorization
import pl.sinusoide.sinuschat.link.LinkChannel
import pl.sinusoide.sinuschat.link.LinkConnection
import pl.sinusoide.sinuschat.link.LinkCrypto
import pl.sinusoide.sinuschat.link.LinkFrame
import pl.sinusoide.sinuschat.link.LinkHandshake
import pl.sinusoide.sinuschat.link.LinkIdentity
import pl.sinusoide.sinuschat.link.LinkMode
import pl.sinusoide.sinuschat.messenger.AttachmentDownloader
import pl.sinusoide.sinuschat.pclink.PcLinkMedia
import pl.sinusoide.sinuschat.pclink.PcLinkVoice
import pl.sinusoide.sinuschat.util.FileUploader
import pl.sinusoide.sinuschat.util.MediaIo
import pl.sinusoide.sinuschat.util.MediaManager
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

@RunWith(AndroidJUnit4::class)
class SealedTransferTest {

    private val ctx: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val dir = File(ctx.cacheDir, "transfer_test")
    private val conv = "test_" + UUID.randomUUID().toString().replace("-", "")
    private val made = ArrayList<String>()
    private val frames = LinkedBlockingQueue<LinkFrame>()
    private val open = ArrayList<LinkConnection>()
    private val dao get() = SinusChatDatabase.getInstance(ctx).messageDao()

    private val photo by lazy {
        val bmp = Bitmap.createBitmap(1600, 1000, Bitmap.Config.ARGB_8888)
        val paint = Paint()
        Canvas(bmp).let { c -> for (i in 0 until 400) { paint.color = Random.nextInt() or Color.BLACK; c.drawCircle(Random.nextInt(1600).toFloat(), Random.nextInt(1000).toFloat(), 60f, paint) } }
        ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
    }

    private val voice by lazy {
        val pcm = ByteArray(48_000 * 2 * 2)
        for (i in 0 until pcm.size / 2) {
            val v = (sin(2 * PI * 440 * i / 48_000) * 9_000).toInt()
            pcm[i * 2] = v.toByte()
            pcm[i * 2 + 1] = (v shr 8).toByte()
        }
        val out = File(dir, "ton.ogg")
        assertTrue(PcLinkVoice.encodeOgg(PcLinkVoice.Pcm(pcm, 0, pcm.size, 48_000), out))
        MediaIo.readBytes(out)
    }

    @Before
    fun onlyInTestApp() {
        assumeTrue(ctx.packageName != "pl.sinusoide.sinuschat")
        dir.mkdirs()
        if (pl.sinusoide.sinuschat.util.PrivacySettings.isTorEnabled(ctx)) {
            val ready = CountDownLatch(1)
            pl.sinusoide.sinuschat.tor.TorManager.onReady { ready.countDown() }
            ready.await(60, TimeUnit.SECONDS)
        }
    }

    @After
    fun clean() {
        open.forEach { it.close(LinkFrame.BYE_PAUSED) }
        for (id in made) {
            dao.deleteById(id)
            MediaManager.voiceCacheFile(ctx, id).delete()
        }
        MediaManager.clearConversationMedia(ctx, conv)
        dir.deleteRecursively()
    }

    private fun sealed(name: String, data: ByteArray) = File(dir, name).also { f -> MediaIo.sealTemp(f) { it.write(data) } }

    private fun message(type: String, name: String, fileId: String = "", key: String? = null): MessageEntity {
        val m = MessageEntity(UUID.randomUUID().toString(), conv, "f".repeat(64), "", System.currentTimeMillis(),
            MessageEntity.STATUS_READ, type, fileId, key, name)
        made += m.id
        dao.insert(m)
        return m
    }

    @Test
    fun receivedPhotoIsSealed() {
        val up = FileUploader.uploadEncryptedFileBlocking(ctx, sealed("src.jpg", photo), "obraz.jpg", 1)
        assertNotNull("wysyłka nieudana", up)
        val msg = message(MessageEntity.TYPE_ATTACHMENT, "obraz.jpg", up!!.fileId, up.fileKey)
        val got = AtomicReference<File?>()
        val done = CountDownLatch(1)
        AttachmentDownloader.fetch(ctx, msg) { got.set(it); done.countDown() }
        assertTrue(done.await(60, TimeUnit.SECONDS))
        val file = got.get()
        assertNotNull("pobranie nieudane", file)
        assertTrue(SealedFile.isSealed(file!!))
        assertArrayEquals(photo, MediaIo.readBytes(file))
        assertEquals(listOf(file.name), file.parentFile!!.list()!!.toList())
        assertNotNull(MediaManager.loadBitmap(ctx, conv, msg.id, "obraz.jpg"))
    }

    @Test
    fun receivedVoiceIsSealedAndReused() {
        val up = FileUploader.uploadVoiceBlocking(ctx, sealed("src.ogg", voice), 1)
        assertNotNull("wysyłka nieudana", up)
        val msg = message(MessageEntity.TYPE_VOICE, "2s", up!!.first, up.second)
        val first = FileUploader.fetchVoiceBlocking(ctx, up.first, up.second, conv, msg.id)
        assertNotNull("pobranie nieudane", first)
        assertTrue(SealedFile.isSealed(first!!))
        assertArrayEquals(voice, MediaIo.readBytes(first))
        Thread.sleep(1500)
        val missing = File(dir, "drugi.ogg")
        assertTrue("serwer dalej ma plik", !FileUploader.downloadVoiceToFile(ctx, up.first, up.second, missing, MediaIo::sealTemp))
        assertEquals(first, FileUploader.fetchVoiceBlocking(ctx, up.first, up.second, conv, msg.id))
        assertArrayEquals(voice, MediaIo.readBytes(first))
    }

    private fun link(): LinkConnection {
        val token = LinkCrypto.randomBytes(LinkHandshake.PSK_BYTES)
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
            val accepted = AtomicReference<Pair<Socket, LinkChannel>>()
            val t = thread {
                val s = server.accept()
                accepted.set(s to LinkHandshake.accept(s, LinkIdentity.generate(), { listOf(token) }) { _, _ -> LinkAuthorization.Accept(token) })
            }
            val socket = Socket(server.inetAddress, server.localPort)
            val pc = LinkHandshake.connect(socket, LinkIdentity.generate(), LinkMode.Pair(token))
            t.join(10_000)
            val quiet = object : LinkConnection.Listener {
                override fun onFrame(connection: LinkConnection, frame: LinkFrame) = Unit
                override fun onClosed(connection: LinkConnection, error: Throwable?) = Unit
            }
            val collect = object : LinkConnection.Listener {
                override fun onFrame(connection: LinkConnection, frame: LinkFrame) { frames.put(frame) }
                override fun onClosed(connection: LinkConnection, error: Throwable?) = Unit
            }
            open += LinkConnection(socket, pc, collect).also { it.start() }
            return LinkConnection(accepted.get().first, accepted.get().second, quiet).also { it.start(); open += it }
        }
    }

    private fun ask(phone: LinkConnection, msg: String, kind: String): ByteArray {
        val req = UUID.randomUUID().toString()
        PcLinkMedia.request(ctx, phone, LinkFrame.MediaRequest(req, conv, msg, kind))
        val out = ByteArrayOutputStream()
        var size = -1L
        while (true) {
            when (val f = frames.poll(40, TimeUnit.SECONDS)) {
                is LinkFrame.MediaStart -> size = f.size
                is LinkFrame.MediaChunk -> out.write(Base64.decode(f.data, Base64.NO_WRAP))
                is LinkFrame.MediaEnd -> { assertEquals(size, out.size().toLong()); return out.toByteArray() }
                is LinkFrame.MediaError -> throw AssertionError("$kind: ${f.error}")
                null -> throw AssertionError("$kind: brak odpowiedzi")
                else -> Unit
            }
        }
    }

    @Test
    fun computerGetsPlainMedia() {
        val phone = link()
        val doc = Random.nextBytes(700_000)
        val image = message(MessageEntity.TYPE_ATTACHMENT, "obraz.jpg")
        val file = message(MessageEntity.TYPE_ATTACHMENT, "umowa.pdf")
        val sound = message(MessageEntity.TYPE_VOICE, "2s", "nie-ma-na-serwerze", "x")
        assertNotNull(MediaManager.saveMedia(ctx, conv, image.id, "obraz.jpg", photo))
        assertNotNull(MediaManager.saveMedia(ctx, conv, file.id, "umowa.pdf", doc))
        assertTrue(MediaManager.keepVoice(ctx, conv, sound.id, sealed("glos.ogg", voice)))
        assertArrayEquals(photo, ask(phone, image.id, LinkFrame.MEDIA_FILE))
        assertArrayEquals(doc, ask(phone, file.id, LinkFrame.MEDIA_FILE))
        val thumb = ask(phone, image.id, LinkFrame.MEDIA_THUMB)
        val small = BitmapFactory.decodeByteArray(thumb, 0, thumb.size)
        assertEquals(1.6f, small.width.toFloat() / small.height, 0.02f)
        val wav = ask(phone, sound.id, LinkFrame.MEDIA_VOICE)
        assertEquals("RIFF", String(wav, 0, 4))
        Log.i("SEALTEST", "do komputera: miniatura ${small.width}x${small.height}, glos ${wav.size} B")
        if (pl.sinusoide.sinuschat.util.AvatarHelper.getLocalAvatarPath(ctx) != null) {
            val me = ask(phone, LinkFrame.AVATAR_ME, LinkFrame.MEDIA_AVATAR)
            assertNotNull(BitmapFactory.decodeByteArray(me, 0, me.size))
        }
    }

    @Test
    fun uploadFromComputerIsSealed() {
        val data = Random.nextBytes(500_000)
        val req = UUID.randomUUID().toString()
        PcLinkMedia.uploadStart(ctx, LinkFrame.UploadStart(req, "b", "../raport.pdf", "application/pdf", data.size.toLong()))
        data.toList().chunked(LinkFrame.CHUNK_BYTES).forEachIndexed { i, part ->
            PcLinkMedia.uploadChunk(LinkFrame.UploadChunk(req, i, Base64.encodeToString(part.toByteArray(), Base64.NO_WRAP)))
        }
        PcLinkMedia.uploadEnd(LinkFrame.UploadEnd(req))
        val staged = PcLinkMedia.takeStaged(req, LinkFrame.MAX_UPLOAD_BYTES)
        assertNotNull(staged)
        try {
            assertTrue(SealedFile.isSealed(staged!!))
            assertArrayEquals(data, MediaIo.readBytes(staged))
        } finally {
            staged?.delete()
        }
    }
}
