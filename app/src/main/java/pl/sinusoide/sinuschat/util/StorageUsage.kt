package pl.sinusoide.sinuschat.util

import android.content.Context
import java.io.File

object StorageUsage {

    data class LargeFile(
        val conversationId: String,
        val file: File,
        val bytes: Long
    )

    private fun mediaRoot(context: Context) = File(context.filesDir, "media")

    private fun media(context: Context): Map<String, List<File>> {
        val owners = MediaManager.owners(context)
        val all = !pl.sinusoide.sinuschat.crypto.DbKeyManager.isDecoySession()
        val out = LinkedHashMap<String, ArrayList<File>>()
        mediaRoot(context).listFiles { f -> f.isDirectory }?.forEach { dir ->
            val conv = owners[dir.name] ?: if (all) dir.name else return@forEach
            dir.listFiles()?.filterTo(out.getOrPut(conv) { ArrayList() }) { MediaManager.isStored(it) }
        }
        return out
    }

    fun filesLargerThan(context: Context, thresholdBytes: Long = 5L * 1024 * 1024): List<LargeFile> =
        media(context).flatMap { (conv, files) ->
            files.filter { it.length() >= thresholdBytes }.map { LargeFile(conv, it, it.length()) }
        }.sortedByDescending { it.bytes }

    enum class Kind { IMAGE, VIDEO, VOICE, DOCUMENT }

    data class KindUsage(val kind: Kind, val count: Int, val bytes: Long)

    data class ConvDetail(val conversationId: String, val bytes: Long, val count: Int)

    data class Snapshot(
        val totalBytes: Long,
        val kinds: List<KindUsage>,
        val conversations: List<ConvDetail>,
        val cacheBytes: Long
    )

    private val imageExt = setOf("jpg", "jpeg", "png", "webp", "gif", "heic", "heif", "bmp")
    private val videoExt = setOf("mp4", "mov", "avi", "mkv", "webm", "3gp")
    private val voiceExt = setOf("ogg", "opus", "m4a", "aac", "mp3", "wav", "amr")

    fun kindOf(file: File): Kind {
        val ext = file.extension.lowercase()
        return when (ext) {
            in imageExt -> Kind.IMAGE
            in videoExt -> Kind.VIDEO
            in voiceExt -> Kind.VOICE
            else -> Kind.DOCUMENT
        }
    }

    fun snapshot(context: Context): Snapshot {
        val kindBytes = LongArray(Kind.values().size)
        val kindCount = IntArray(Kind.values().size)
        val convs = mutableListOf<ConvDetail>()
        for ((conv, files) in media(context)) {
            var bytes = 0L; var count = 0
            for (f in files) {
                val len = f.length()
                val k = kindOf(f).ordinal
                kindBytes[k] += len; kindCount[k]++
                bytes += len; count++
            }
            if (count > 0) convs.add(ConvDetail(conv, bytes, count))
        }
        val kinds = Kind.values().map { KindUsage(it, kindCount[it.ordinal], kindBytes[it.ordinal]) }
        return Snapshot(
            totalBytes = kindBytes.sum(),
            kinds = kinds,
            conversations = convs.sortedByDescending { it.bytes },
            cacheBytes = cacheBytes(context)
        )
    }

    private fun clearableCacheFiles(context: Context, minAgeMs: Long): List<File> {
        val cutoff = System.currentTimeMillis() - minAgeMs
        return context.cacheDir.walkTopDown()
            .filter { it.isFile }
            .filter { !it.name.startsWith("voice_") }
            .filter { it.lastModified() < cutoff }
            .toList()
    }

    fun cacheBytes(context: Context): Long =
        try { clearableCacheFiles(context, 0L).sumOf { it.length() } } catch (_: Exception) { 0L }

    fun clearCache(context: Context): Long {
        var freed = 0L
        try {
            for (f in clearableCacheFiles(context, 5 * 60_000L)) {
                val len = f.length()
                if (f.delete()) freed += len
            }
            context.cacheDir.walkBottomUp()
                .filter { it.isDirectory && it != context.cacheDir && it.list()?.isEmpty() == true }
                .forEach { it.delete() }
        } catch (_: Exception) {}
        return freed
    }

    fun deviceFreeBytes(context: Context): Long =
        context.filesDir.freeSpace

    fun deviceTotalBytes(context: Context): Long =
        context.filesDir.totalSpace

    fun formatSize(bytes: Long): String {
        if (bytes < 1024) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024) return String.format("%.0f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024) return String.format("%.1f MB", mb)
        val gb = mb / 1024.0
        return String.format("%.1f GB", gb)
    }
}
