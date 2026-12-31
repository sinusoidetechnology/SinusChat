package pl.sinusoide.sinuschat.messenger

import android.content.Context
import android.net.Uri
import android.util.Log
import android.webkit.MimeTypeMap
import org.json.JSONObject
import pl.sinusoide.sinuschat.R
import pl.sinusoide.sinuschat.data.MessageEntity
import pl.sinusoide.sinuschat.data.SinusChatDatabase
import pl.sinusoide.sinuschat.util.AppExecutor
import pl.sinusoide.sinuschat.util.FileUploader
import pl.sinusoide.sinuschat.util.ImagePrep
import pl.sinusoide.sinuschat.util.MediaIo
import pl.sinusoide.sinuschat.util.MediaManager
import pl.sinusoide.sinuschat.util.Notes
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

object AttachmentSender {

    private const val TAG = "AttachmentSender"
    private const val MAX_BYTES = FileUploader.MAX_CONTENT
    private const val IMAGE_PREP_MAX = 40L * 1024 * 1024

    enum class Kind { IMAGE, VIDEO, FILE }
    class Item(val uri: Uri, val kind: Kind, val viewOnce: Boolean,
               val mime: String? = null, val keepOriginal: Boolean = false,
               val packed: java.io.File? = null, val name: String? = null,
               val original: Boolean = false)

    class Caption(val text: String, val replyToId: String?, val replyToText: String?)

    class Target(
        val conversationId: String,
        val myHash: String,
        val otherHash: String,
        val secret: ByteArray?,
        val isGroup: Boolean,
        val recipients: Int
    )

    private class State(val conversationId: String) {
        @Volatile var progress: Float? = null
        @Volatile var ready = false
        @Volatile var call: okhttp3.Call? = null
        @Volatile var cancelled = false
    }

    const val LOCATION_PENDING = "location_.png"

    private val states = ConcurrentHashMap<String, State>()
    private val queue = Executors.newFixedThreadPool(3)
    private val local = Executors.newSingleThreadExecutor()

    @Volatile var onLocalChanged: ((conversationId: String) -> Unit)? = null
    @Volatile var onError: ((conversationId: String, message: String) -> Unit)? = null

    fun progressOf(id: String): Float? = states[id]?.progress

    fun isActive(id: String): Boolean = states.containsKey(id)

    fun isPreparing(id: String): Boolean = states[id]?.ready == false

    fun activeIn(conversationId: String): Map<String, Float> =
        states.filter { it.value.conversationId == conversationId }.mapValues { it.value.progress ?: -1f }

    fun send(ctx: Context, target: Target, items: List<Item>, caption: Caption? = null): List<String> {
        if (items.isEmpty()) return emptyList()
        val app = ctx.applicationContext
        val albumId = if (items.count { it.kind == Kind.IMAGE && !it.viewOnce } >= 2)
            UUID.randomUUID().toString() else null
        val now = System.currentTimeMillis()
        val captionAt = if (caption == null) -1 else items.indexOfFirst { !it.viewOnce }
        val jobs = items.mapIndexed { i, item ->
            val withCaption = i == captionAt
            val entity = MessageEntity(
                id = UUID.randomUUID().toString(),
                conversationId = target.conversationId,
                senderHash = target.myHash,
                timestampMs = now + i,
                status = MessageEntity.STATUS_UPLOADING,
                type = MessageEntity.TYPE_ATTACHMENT,
                fileId = "",
                fileKey = null,
                attachmentName = nameFor(app, item, now + i, if (items.size > 1) i + 1 else 0),
                viewOnce = item.viewOnce,
                albumId = if (item.kind == Kind.IMAGE && !item.viewOnce) albumId else null,
                text = if (withCaption) caption!!.text else "",
                replyToId = if (withCaption) caption!!.replyToId else null,
                replyToText = if (withCaption) caption!!.replyToText else null
            )
            states[entity.id] = State(target.conversationId)
            entity to item
        }
        AppExecutor.local { jobs.forEach { dao(app).insert(it.first) } }
        for ((entity, item) in jobs) queue.execute { process(app, target, entity, item.uri, item.kind, item.keepOriginal, item.packed, item.original) }
        return jobs.map { it.first.id }
    }

    fun sizeOf(ctx: Context, uri: Uri): Long {
        MediaIo.localFile(uri)?.let { return if (it.exists()) MediaIo.length(it) else -1L }
        try {
            ctx.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst() && !c.isNull(0)) return c.getLong(0)
            }
        } catch (_: Exception) {}
        return try {
            ctx.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
        } catch (_: Exception) { -1L }
    }

    fun packedDir(ctx: Context): java.io.File = java.io.File(ctx.cacheDir, "upload_packed").apply { mkdirs() }

    fun pack(input: java.io.InputStream, target: java.io.File, totalHint: Long = -1L,
             isCancelled: () -> Boolean, onProgress: ((Float) -> Unit)? = null): Boolean = try {
        MediaIo.sealTemp(target) { out ->
            if (!pl.sinusoide.sinuschat.util.FileCompression.pack(input, out, MAX_BYTES, totalHint, isCancelled, onProgress))
                throw java.io.IOException("plik po spakowaniu jest za duży")
        }
        true
    } catch (e: Exception) {
        Log.w(TAG, "Pakowanie: ${e.message}")
        target.delete()
        false
    }

    fun reserve(ctx: Context, target: Target, name: String, bytes: ByteArray, id: String? = null): MessageEntity {
        val app = ctx.applicationContext
        val entity = MessageEntity(
            id = id ?: UUID.randomUUID().toString(),
            conversationId = target.conversationId,
            senderHash = target.myHash,
            timestampMs = System.currentTimeMillis(),
            status = MessageEntity.STATUS_UPLOADING,
            type = MessageEntity.TYPE_ATTACHMENT,
            fileId = "",
            fileKey = null,
            attachmentName = name
        )
        states[entity.id] = State(entity.conversationId)
        local.execute {
            MediaManager.saveMedia(app, entity.conversationId, entity.id, name, bytes)
            dao(app).insert(entity)
            onLocalChanged?.invoke(entity.conversationId)
        }
        return entity
    }

    fun complete(ctx: Context, target: Target, msg: MessageEntity, name: String, bytes: ByteArray) {
        val app = ctx.applicationContext
        local.execute {
            val st = states[msg.id] ?: return@execute
            if (st.cancelled) return@execute
            val done = msg.copy(attachmentName = name)
            MediaManager.deleteMessageMedia(app, msg.conversationId, msg.id)
            MediaManager.saveMedia(app, msg.conversationId, msg.id, name, bytes)
            dao(app).insert(done)
            onLocalChanged?.invoke(msg.conversationId)
            queue.execute { process(app, target, done, null, Kind.IMAGE) }
        }
    }

    fun abandon(ctx: Context, msg: MessageEntity) {
        val app = ctx.applicationContext
        states.remove(msg.id)?.cancelled = true
        local.execute { discard(app, msg) }
    }

    fun retry(ctx: Context, target: Target, msg: MessageEntity) {
        val app = ctx.applicationContext
        val name = msg.attachmentName ?: return
        if (isActive(msg.id)) return
        if (name == LOCATION_PENDING) { cancel(app, msg); return }
        if (!MediaManager.getMediaFile(app, msg.conversationId, msg.id, name).exists()) {
            cancel(app, msg)
            onError?.invoke(msg.conversationId, app.getString(R.string.upload_error))
            return
        }
        states[msg.id] = State(msg.conversationId)
        AppExecutor.local { dao(app).updateStatus(msg.id, MessageEntity.STATUS_UPLOADING) }
        queue.execute { process(app, target, msg.copy(status = MessageEntity.STATUS_UPLOADING), null, kindOf(name)) }
    }

    fun cancel(ctx: Context, msg: MessageEntity) {
        val app = ctx.applicationContext
        states[msg.id]?.let { it.cancelled = true; it.call?.cancel() }
        AppExecutor.io { discard(app, msg) }
    }

    fun failStale(ctx: Context) {
        try {
            val d = dao(ctx)
            for (m in d.getByStatus(MessageEntity.STATUS_UPLOADING)) {
                if (!isActive(m.id)) d.updateStatus(m.id, MessageEntity.STATUS_FAILED)
            }
        } catch (e: Exception) { Log.w(TAG, "failStale: ${e.message}") }
    }

    private fun process(app: Context, t: Target, msg: MessageEntity, uri: Uri?, kind: Kind,
                        keepOriginal: Boolean = false, packed: java.io.File? = null, original: Boolean = false) {
        val st = states[msg.id] ?: return
        val name = msg.attachmentName ?: "plik"
        var temp: java.io.File? = null
        var packedNow: java.io.File? = packed
        try {
            if (st.cancelled) return
            val source: java.io.File = if (uri != null) {
                if (msg.viewOnce) temp = java.io.File(packedDir(app), msg.id + ".tmp")
                val kept = takeIn(app, msg, name, uri, kind, keepOriginal, original, temp, st)
                dropCopy(app, uri)
                if (kept == null) { fail(app, msg, app.getString(R.string.cant_read_file)); return }
                kept
            } else MediaManager.getMediaFile(app, msg.conversationId, msg.id, name)
            if (!source.exists()) { fail(app, msg, app.getString(R.string.cant_read_file)); return }

            if (uri != null && !msg.viewOnce) {
                pl.sinusoide.sinuschat.util.VideoThumbs.ensure(app, msg.conversationId, msg.id, name)
                onLocalChanged?.invoke(msg.conversationId)
            }
            st.ready = true
            if (st.cancelled) return
            if (Notes.isNotes(t.conversationId)) {
                dao(app).insert(Notes.settled(msg.copy(fileId = Notes.LOCAL, fileKey = null)))
                return
            }

            val payload: java.io.File = when {
                MediaIo.length(source) <= MAX_BYTES -> source
                packedNow != null && packedNow.exists() -> packedNow
                else -> {
                    val out = java.io.File(packedDir(app), msg.id + ".gz")
                    val ok = MediaIo.open(source).use { input -> pack(input, out, isCancelled = { st.cancelled }) }
                    if (!ok) { fail(app, msg, app.getString(R.string.file_too_large_150), keep = false); return }
                    packedNow = out
                    out
                }
            }
            if (st.cancelled) return

            val payloadSize = MediaIo.length(payload)
            val result = FileUploader.uploadEncryptedFileBlocking(app, payload, name, t.recipients,
                onProgress = {
                    st.progress = it
                    pl.sinusoide.sinuschat.util.TransferStats.updateFraction(msg.id, it, payloadSize)
                }, onCall = { st.call = it }, isCancelled = { st.cancelled })
            if (st.cancelled) return
            if (result == null) {
                Log.w(TAG, "Wysyłka ${msg.id.take(8)}: upload nieudany (${payloadSize / 1024} KB)")
                fail(app, msg, app.getString(when (FileUploader.takeRefusal()) {
                    "storage_full" -> R.string.upload_server_full
                    "daily_limit" -> R.string.upload_daily_limit
                    "too_large" -> R.string.file_too_large_150
                    else -> R.string.upload_error
                })); return
            }

            val done = msg.copy(fileId = result.fileId, fileKey = result.fileKey, status = MessageEntity.STATUS_PENDING)
            if (t.isGroup) sendToGroup(app, t, done)
            else MessageRepository.sendNowBlocking(app, done, t.secret ?: run {
                fail(app, msg, app.getString(R.string.no_e2e_key)); return
            }, t.otherHash)
        } catch (e: Exception) {
            Log.e(TAG, "Wysyłka ${msg.id.take(8)}: ${e.message}")
            if (!st.cancelled) fail(app, msg, app.getString(R.string.upload_error))
        } finally {
            states.remove(msg.id)
            pl.sinusoide.sinuschat.util.TransferStats.end(msg.id)
            temp?.delete()
            packedNow?.delete()
            if (st.cancelled) discard(app, msg)
        }
    }

    private fun takeIn(app: Context, msg: MessageEntity, name: String, uri: Uri, kind: Kind, keepOriginal: Boolean,
                       original: Boolean, temp: java.io.File?, st: State): java.io.File? {
        val size = sizeOf(app, uri)
        val image = kind == Kind.IMAGE && !keepOriginal
        val video = kind == Kind.VIDEO && !keepOriginal && pl.sinusoide.sinuschat.util.VideoPrep.canStrip(name)
        val put: ((java.io.OutputStream) -> Unit) -> java.io.File = { write ->
            if (temp != null) temp.also { MediaIo.sealTemp(it, write) }
            else MediaManager.store(app, msg.conversationId, msg.id, name, write)
        }
        if (image && !original && size in 0..IMAGE_PREP_MAX) {
            val raw = MediaIo.open(app, uri)?.use { it.readBytes() } ?: return null
            val ready = ImagePrep.forSending(raw) ?: raw
            return put { it.write(ready) }
        }
        if (!image && !video) return MediaIo.open(app, uri)?.use { input -> put { input.copyTo(it, 256 * 1024) } }
        val work = java.io.File(packedDir(app), msg.id + ".work")
        try {
            MediaIo.open(app, uri)?.use { input -> work.outputStream().use { input.copyTo(it, 256 * 1024) } } ?: return null
            if (image) cleanOriginal(work) else {
                if (!original) shrinkVideo(app, work, st)
                pl.sinusoide.sinuschat.util.VideoPrep.stripInPlace(work) { st.cancelled }
            }
            return put { out -> work.inputStream().use { it.copyTo(out, 256 * 1024) } }
        } finally {
            work.delete()
        }
    }

    private fun cleanOriginal(file: java.io.File) {
        if (ImagePrep.isPortable(file) && ImagePrep.scrubInPlace(file)) return
        if (file.length() > IMAGE_PREP_MAX) return
        ImagePrep.forSending(file.readBytes(), 100)?.let { file.writeBytes(it) }
    }

    private val videoLock = Any()

    private fun shrinkVideo(app: Context, file: java.io.File, st: State): Boolean = synchronized(videoLock) {
        shrinkVideoLocked(app, file, st)
    }

    private fun shrinkVideoLocked(app: Context, file: java.io.File, st: State): Boolean {
        if (!pl.sinusoide.sinuschat.util.VideoCompressor.worthIt(file)) return false
        val small = java.io.File(file.parentFile, file.name + ".small.mp4")
        val started = System.currentTimeMillis()
        val ok = pl.sinusoide.sinuschat.util.VideoCompressor.compress(app, file, small) { st.cancelled }
        try {
            if (!ok || small.length() <= 0L || small.length() >= file.length()) return false
            Log.d(TAG, "Film: ${file.length() / 1024} KB -> ${small.length() / 1024} KB w ${System.currentTimeMillis() - started} ms")
            if (!small.renameTo(file)) {
                small.inputStream().use { input -> file.outputStream().use { input.copyTo(it, 256 * 1024) } }
            }
            return true
        } catch (e: Exception) {
            Log.w(TAG, "Film: ${e.message}")
            return false
        } finally {
            small.delete()
        }
    }

    private fun sendToGroup(app: Context, t: Target, msg: MessageEntity) {
        val meta = JSONObject()
            .put("fileId", msg.fileId)
            .put("fileKey", msg.fileKey)
            .put("fileName", msg.attachmentName)
        msg.albumId?.let { meta.put("albumId", it) }
        if (msg.text.isNotBlank()) {
            meta.put("caption", msg.text)
            msg.replyToId?.let { meta.put("replyToId", it).put("replyToText", msg.replyToText.orEmpty()) }
        }
        if (!msg.viewOnce) msg.attachmentName?.let { name ->
            pl.sinusoide.sinuschat.util.VideoThumbs.ensure(app, msg.conversationId, msg.id, name)
                ?.let { pl.sinusoide.sinuschat.util.VideoThumbs.putInto(meta, it) }
        }
        val sealed = pl.sinusoide.sinuschat.crypto.GroupKeyManager.sealForGroup(
            app, t.conversationId, meta.toString(), "encAttach")
        if (sealed == null) { fail(app, msg, app.getString(R.string.upload_error)); return }
        val payload = GroupRepository.merge(JSONObject()
            .put("senderHash", t.myHash)
            .put("timestamp", msg.timestampMs), sealed)
        val resp = GroupRepository.postGroupEvent(app, t.conversationId, msg.id, "group_attach", payload)
        val ok = resp != null
        val sentTs = GroupRepository.serverTime(resp) ?: msg.timestampMs
        dao(app).insert(msg.copy(
            status = if (ok) MessageEntity.STATUS_SENT else MessageEntity.STATUS_FAILED,
            timestampMs = sentTs))
        if (ok) MessageRepository.publishRead(app, t.conversationId, t.myHash, sentTs)
        if (ok && msg.text.isNotBlank()) GroupRepository.sendCaptionCompanionBlocking(app, msg.copy(timestampMs = sentTs))
    }

    private fun fail(app: Context, msg: MessageEntity, message: String, keep: Boolean = true) {
        val canRetry = keep && !msg.viewOnce && msg.attachmentName != null &&
            MediaManager.getMediaFile(app, msg.conversationId, msg.id, msg.attachmentName).exists()
        if (canRetry) dao(app).updateStatus(msg.id, MessageEntity.STATUS_FAILED) else discard(app, msg)
        onError?.invoke(msg.conversationId, message)
    }

    private fun discard(app: Context, msg: MessageEntity) {
        try {
            dao(app).deleteById(msg.id)
            MediaManager.deleteMessageMedia(app, msg.conversationId, msg.id)
        } catch (_: Exception) {}
        onLocalChanged?.invoke(msg.conversationId)
    }

    fun keyboardDir(ctx: Context): java.io.File = java.io.File(ctx.cacheDir, "keyboard_media")

    fun cameraDir(ctx: Context): java.io.File = java.io.File(ctx.cacheDir, "camera")

    fun dropCopy(ctx: Context, uri: Uri) {
        pl.sinusoide.sinuschat.util.ShareTargets.dropCopy(ctx, uri)
        val file = MediaIo.localFile(uri) ?: return
        val dir = file.canonicalFile.parentFile ?: return
        if (dir == keyboardDir(ctx).canonicalFile || dir == cameraDir(ctx).canonicalFile) file.delete()
    }

    fun typeOf(ctx: Context, uri: Uri): String? =
        MediaIo.localFile(uri)?.let { MimeTypeMap.getSingleton().getMimeTypeFromExtension(it.extension.lowercase()) }
            ?: try { ctx.contentResolver.getType(uri) } catch (_: Exception) { null }

    private fun nameFor(ctx: Context, item: Item, ts: Long, index: Int = 0): String {
        val mime = item.mime ?: typeOf(ctx, item.uri).orEmpty()
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(ts)) +
            (if (index > 0) "_" + index.toString().padStart(2, '0') else "")
        return when (item.kind) {
            Kind.IMAGE -> when {
                mime == "image/png" -> "IMG_$stamp.png"
                mime == "image/gif" -> "IMG_$stamp.gif"
                (item.keepOriginal || item.original) && mime == "image/webp" -> "IMG_$stamp.webp"
                else -> "IMG_$stamp.jpg"
            }
            Kind.VIDEO -> withExtension(item.name ?: displayName(ctx, item.uri) ?: "VID_$stamp", mime, "mp4")
            Kind.FILE -> withExtension(item.name ?: displayName(ctx, item.uri) ?: "plik_$stamp", mime, "bin")
        }
    }

    private fun withExtension(name: String, mime: String, fallback: String): String {
        val clean = name.replace(Regex("[\\\\/:*?\"<>|]"), "_").take(120)
        if (clean.substringAfterLast('.', "").let { it.isNotEmpty() && it.length <= 5 }) return clean
        val ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime) ?: fallback
        return "$clean.$ext"
    }

    fun displayName(ctx: Context, uri: Uri): String? = MediaIo.localFile(uri)?.name ?: try {
        ctx.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0)?.takeIf { n -> n.isNotBlank() } else null
        }
    } catch (_: Exception) { null }

    private fun kindOf(name: String): Kind = when {
        MediaManager.isImage(name) -> Kind.IMAGE
        MediaManager.isVideo(name) -> Kind.VIDEO
        else -> Kind.FILE
    }

    private fun dao(ctx: Context) = SinusChatDatabase.getInstance(ctx).messageDao()
}
