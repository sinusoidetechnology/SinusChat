package pl.sinusoide.sinuschat.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import pl.sinusoide.sinuschat.crypto.DbKeyManager
import pl.sinusoide.sinuschat.crypto.MediaVault
import pl.sinusoide.sinuschat.data.SinusChatDatabase
import java.io.File
import java.io.OutputStream

object MediaManager {

    private const val TAG = "MediaManager"
    private const val MEDIA_DIR = "media"
    private const val CLOSED = "closed"
    const val NO_MEDIA = ".nomedia"
    private const val VOICE = "voice_"
    private val unsafe = Regex("[^A-Za-z0-9_-]")

    data class MediaFile(
        val file: File,
        val messageId: String,
        val sizeBytes: Long,
        val lastModified: Long
    ) {
        val name: String get() = file.name
        val ext: String get() = file.extension.lowercase()
        val isImage: Boolean get() = ext in listOf("jpg", "jpeg", "png", "webp", "gif")
        val isVideo: Boolean get() = ext in listOf("mp4", "mov", "avi", "mkv")
    }

    fun root(context: Context): File = File(context.filesDir, MEDIA_DIR)

    fun safeId(id: String): String = id.replace(unsafe, "_")

    fun voiceCacheFile(context: Context, messageId: String): File =
        if (Notes.isNote(messageId)) getMediaFile(context, Notes.ID, messageId, "voice.ogg")
        else File(context.cacheDir, VOICE + safeId(messageId) + ".ogg")

    fun isVoiceCache(file: File): Boolean = file.isFile && file.name.startsWith(VOICE) && file.name.endsWith(".ogg")

    fun voiceId(file: File): String = file.nameWithoutExtension.removePrefix(VOICE)

    fun keepVoice(context: Context, conversationId: String, messageId: String, from: File): Boolean = try {
        val room = MediaVault.room(context, conversationId) ?: throw MediaIo.LockedException()
        MediaIo.sealTo(voiceCacheFile(context, messageId), room) { MediaIo.copy(from, it) }
        true
    } catch (e: Exception) {
        Log.w(TAG, "Głosówka nie zapisana: ${e.message}")
        false
    }

    fun dirs(root: File, context: Context, conversationId: String): List<File> =
        MediaVault.rooms(context, conversationId).map { File(root, it.dir) } + File(root, MediaVault.safe(conversationId))

    fun find(root: File, context: Context, conversationId: String, name: String): File? =
        dirs(root, context, conversationId).firstNotNullOfOrNull { d -> File(d, name).takeIf { it.isFile } }

    private fun storedName(messageId: String, fileName: String): String {
        val ext = fileName.substringAfterLast('.', "dat")
            .filter { it.isLetterOrDigit() }.take(10).ifEmpty { "dat" }
        return safeId(messageId) + "." + ext
    }

    fun getMediaFile(context: Context, conversationId: String, messageId: String, fileName: String): File {
        val name = storedName(messageId, fileName)
        find(root(context), context, conversationId, name)?.let { return it }
        return File(File(root(context), MediaVault.room(context, conversationId)?.dir ?: CLOSED), name)
    }

    fun relocated(context: Context, file: File): File? {
        val dir = file.parentFile ?: return null
        if (dir.parentFile != root(context) || MediaVault.isSealedDir(dir.name)) return null
        return find(root(context), context, dir.name, file.name)
    }

    fun isDownloaded(context: Context, conversationId: String, messageId: String, fileName: String): Boolean =
        getMediaFile(context, conversationId, messageId, fileName).exists()

    fun store(context: Context, conversationId: String, messageId: String, fileName: String, write: (OutputStream) -> Unit): File {
        val room = MediaVault.room(context, conversationId) ?: throw MediaIo.LockedException()
        val name = storedName(messageId, fileName)
        val target = File(File(root(context), room.dir), name)
        MediaIo.sealTo(target, room, write)
        for (d in dirs(root(context), context, conversationId)) File(d, name).let { if (it != target) it.delete() }
        return target
    }

    fun saveMedia(context: Context, conversationId: String, messageId: String, fileName: String, data: ByteArray): File? = try {
        store(context, conversationId, messageId, fileName) { it.write(data) }
    } catch (e: Exception) {
        Log.e(TAG, "Failed to save media", e)
        null
    }

    fun importFile(context: Context, conversationId: String, messageId: String, fileName: String, from: File): File? = try {
        store(context, conversationId, messageId, fileName) { MediaIo.copy(from, it) }
    } catch (e: Exception) {
        Log.e(TAG, "Failed to import media", e)
        null
    }

    fun loadBitmap(context: Context, conversationId: String, messageId: String, fileName: String): Bitmap? {
        val file = getMediaFile(context, conversationId, messageId, fileName)
        val maxDim = 1080
        return decodeFile(file, maxDim * 2)?.let { scaleToMaxDim(it, maxDim) }
    }

    private fun scaleToMaxDim(bmp: Bitmap, maxDim: Int): Bitmap {
        val longer = maxOf(bmp.width, bmp.height)
        if (longer <= maxDim) return bmp
        val ratio = maxDim.toFloat() / longer
        val w = (bmp.width * ratio).toInt().coerceAtLeast(1)
        val h = (bmp.height * ratio).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bmp, w, h, true)
    }

    private fun decodeFile(file: File, maxDim: Int): Bitmap? {
        if (!file.exists()) return null
        return try {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            MediaIo.decode(file, opts)
            var sampleSize = 1
            while (opts.outWidth / sampleSize > maxDim || opts.outHeight / sampleSize > maxDim) {
                sampleSize *= 2
            }
            MediaIo.decode(file, BitmapFactory.Options().apply { inSampleSize = sampleSize })
        } catch (e: Exception) {
            Log.e(TAG, "Failed to load bitmap from file", e)
            null
        }
    }

    fun loadBitmapFromFile(file: File, maxDim: Int = 1080): Bitmap? = decodeFile(file, maxDim)

    fun loadBitmapFromBytes(bytes: ByteArray, maxDim: Int = 2048): Bitmap? {
        if (bytes.isEmpty()) return null
        return try {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            var sampleSize = 1
            while (opts.outWidth / sampleSize > maxDim || opts.outHeight / sampleSize > maxDim) {
                sampleSize *= 2
            }
            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to load bitmap from bytes", e)
            null
        }
    }

    fun isImage(fileName: String): Boolean {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        return ext in listOf("jpg", "jpeg", "png", "webp", "gif")
    }

    fun isVideo(fileName: String): Boolean {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        return ext in listOf("mp4", "mov", "avi", "mkv", "3gp", "webm", "m4v")
    }

    fun isStored(file: File): Boolean = file.isFile && file.name != NO_MEDIA && !file.name.endsWith(".part") &&
        !file.name.endsWith(".unpack") && !file.name.endsWith(".got")

    fun listMedia(context: Context, conversationId: String): List<MediaFile> =
        dirs(root(context), context, conversationId)
            .flatMap { d -> d.listFiles()?.filter { isStored(it) }.orEmpty() }
            .distinctBy { it.name }
            .map { f ->
                MediaFile(
                    file = f,
                    messageId = f.nameWithoutExtension,
                    sizeBytes = MediaIo.length(f),
                    lastModified = f.lastModified()
                )
            }
            .sortedByDescending { it.lastModified }

    fun getTotalSize(context: Context, conversationId: String): Long {
        return listMedia(context, conversationId).sumOf { it.sizeBytes }
    }

    fun deleteMessageMedia(context: Context, conversationId: String, messageId: String): Boolean {
        VideoThumbs.delete(context, conversationId, messageId)
        val id = safeId(messageId)
        var deleted = false
        for (dir in dirs(root(context), context, conversationId)) dir.listFiles()?.forEach { f ->
            if (f.nameWithoutExtension == id && f.delete()) deleted = true
        }
        return deleted
    }

    fun clearConversationMedia(context: Context, conversationId: String) {
        VideoThumbs.clearConversation(context, conversationId)
        for (dir in dirs(root(context), context, conversationId)) if (dir.exists()) dir.deleteRecursively()
    }

    fun owners(context: Context): Map<String, String> {
        val conversations = try {
            SinusChatDatabase.getInstance(context).messageDao().getConversationIds()
        } catch (e: Exception) {
            Log.w(TAG, "owners: ${e.message}")
            emptyList()
        }
        val out = HashMap<String, String>()
        for (conv in conversations) {
            out[MediaVault.safe(conv)] = conv
            for (r in MediaVault.rooms(context, conv)) out[r.dir] = conv
        }
        return out
    }

    fun purgeOrphans(context: Context, minAgeMs: Long = 10 * 60_000L): Long {
        if (DbKeyManager.isDecoySession() || DbKeyManager.needsPinUnlock(context)) return 0L
        val root = root(context)
        val ids = try {
            SinusChatDatabase.getInstance(context).messageDao().getAllIds().mapTo(HashSet()) { safeId(it) }
        } catch (e: Exception) {
            Log.w(TAG, "purgeOrphans: database unavailable, skipping", e)
            return 0L
        }
        val cutoff = System.currentTimeMillis() - minAgeMs
        VideoThumbs.purgeOrphans(context, ids, cutoff)
        var freed = 0L
        root.listFiles()?.forEach { dir ->
            if (!dir.isDirectory) return@forEach
            dir.listFiles()?.forEach { f ->
                if (f.isFile && f.name != NO_MEDIA &&
                    f.nameWithoutExtension !in ids && f.lastModified() < cutoff) {
                    val len = f.length()
                    if (f.delete()) freed += len
                }
            }
            val left = dir.listFiles()?.filter { it.name != NO_MEDIA }.orEmpty()
            if (left.isEmpty()) dir.deleteRecursively()
        }
        context.cacheDir.listFiles { f -> isVoiceCache(f) }?.forEach { f ->
            if (voiceId(f) !in ids && f.lastModified() < cutoff) {
                val len = f.length()
                if (f.delete()) freed += len
            }
        }
        if (freed > 0) Log.d(TAG, "purgeOrphans: freed $freed bytes")
        return freed
    }

    fun formatSize(bytes: Long): String {
        return when {
            bytes >= 1_073_741_824 -> "%.1f GB".format(bytes / 1_073_741_824.0)
            bytes >= 1_048_576 -> "%.1f MB".format(bytes / 1_048_576.0)
            bytes >= 1024 -> "%.0f KB".format(bytes / 1024.0)
            else -> "$bytes B"
        }
    }
}
