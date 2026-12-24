package pl.sinusoide.sinuschat.util

import android.content.Context
import android.util.Log
import pl.sinusoide.sinuschat.crypto.DbKeyManager
import pl.sinusoide.sinuschat.crypto.MediaVault
import pl.sinusoide.sinuschat.crypto.ProfileCrypto
import pl.sinusoide.sinuschat.crypto.SealedFile
import pl.sinusoide.sinuschat.data.SinusChatDatabase
import java.io.File
import java.io.FileInputStream
import java.io.OutputStream
import java.util.concurrent.Executors

object MediaUpkeep {

    private const val TAG = "MediaUpkeep"
    private const val SPARE = 64L * 1024 * 1024
    private const val SLACK_MS = 2_000L
    private const val CAMERA_MS = 10 * 60_000L

    private val tempFiles = listOf("rec_", "vo_", "cropped_avatar_", "avatar-save-", "voice_pc_", "key_", "sinia_img_", "migration_")
    private val tempDirs = listOf("camera", "upload_packed", "upload_enc", "download_enc", "keyboard_media", "shared_in",
        "avatar", "forward", ModelArtifacts.DIR)
    private val halves = listOf(".part", ".got", ".unpack")

    private val worker = Executors.newSingleThreadExecutor { r ->
        Thread(r, "media-upkeep").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
    }

    fun start(ctx: Context, startedAt: Long = System.currentTimeMillis()) {
        val app = ctx.applicationContext
        run("porządki") { dropLeftovers(app, startedAt - SLACK_MS) }
        run("zdjęcia profilowe") {
            ProfileCrypto.sealAvatars(app)
            AvatarHelper.getLocalAvatarPath(app)?.let { MediaIo.sealDeviceInPlace(File(it)) }
        }
        run("tła czatów") { ChatTheme.sealPictures(app) }
        unlocked(app)
    }

    fun dropAll(ctx: Context) {
        val app = ctx.applicationContext
        roots(app).forEach { it.deleteRecursively() }
        app.cacheDir.listFiles { f -> MediaManager.isVoiceCache(f) }?.forEach { it.delete() }
        MediaVault.forget()
        LastPreviews.clear()
    }

    fun unlocked(ctx: Context) {
        val app = ctx.applicationContext
        run("pliki z czatów") { sealOldMedia(app) }
    }

    private fun run(what: String, block: () -> Unit) {
        worker.execute { try { block() } catch (e: Throwable) { Log.w(TAG, "$what: ${e.javaClass.simpleName} ${e.message}") } }
    }

    private fun dropLeftovers(app: Context, before: Long) {
        fun drop(f: File, limit: Long = before) { if (f.isFile && f.lastModified() < limit) f.delete() }
        fun half(f: File) = halves.any { f.name.endsWith(it) }
        app.cacheDir.listFiles()?.forEach { f ->
            when {
                f.isDirectory && f.name in tempDirs -> f.walkBottomUp().forEach { drop(it, if (f.name == "camera") before - CAMERA_MS else before) }
                f.isFile && (half(f) || tempFiles.any { f.name.startsWith(it) }) -> drop(f)
            }
        }
        File(app.cacheDir, "image_manager_disk_cache").deleteRecursively()
        File(app.filesDir, ModelArtifacts.DIR).deleteRecursively()
        for (root in roots(app)) root.listFiles()?.forEach { dir -> dir.listFiles()?.filter { half(it) }?.forEach { drop(it) } }
    }

    private fun roots(app: Context) = listOf(MediaManager.root(app), VideoThumbs.root(app))

    private fun sealOldMedia(app: Context) {
        if (DbKeyManager.realKey() == null) return
        val old = roots(app).flatMap { r -> r.listFiles { d -> d.isDirectory && !MediaVault.isSealedDir(d.name) }.orEmpty().toList() }
        val voices = app.cacheDir.listFiles { f -> MediaManager.isVoiceCache(f) && !SealedFile.isSealed(f) }.orEmpty()
        if (old.isEmpty() && voices.isEmpty()) return
        val dao = SinusChatDatabase.getInstance(app).messageDao()
        val owners = MediaManager.owners(app)
        val ids by lazy { dao.getAllIds().associateBy { MediaManager.safeId(it) } }
        fun conversationOf(name: String): String? = ids[name]?.let { dao.getById(it) }?.conversationId
        var moved = 0
        var left = 0
        var lost = 0
        for (dir in old) {
            for (f in dir.listFiles().orEmpty()) {
                if (DbKeyManager.realKey() == null) return
                if (!MediaManager.isStored(f)) { if (f.name == MediaManager.NO_MEDIA) f.delete(); continue }
                val conv = owners[dir.name] ?: conversationOf(f.nameWithoutExtension)
                if (conv == null) { lost++; continue }
                if (try { rehome(app, dir.parentFile!!, conv, f) } catch (e: Exception) { warn(e) }) moved++ else left++
            }
            dir.delete()
        }
        for (v in voices) {
            if (DbKeyManager.realKey() == null) return
            val conv = conversationOf(MediaManager.voiceId(v))
            if (conv == null) { lost++; continue }
            if (try { sealInPlace(app, conv, v) } catch (e: Exception) { warn(e) }) moved++ else left++
        }
        if (lost > 0) MediaManager.purgeOrphans(app)
        Log.w(TAG, "Zaszyfrowane starsze pliki: $moved, na później: $left, bez wiadomości: $lost")
    }

    private fun warn(e: Exception): Boolean {
        Log.w(TAG, "Plik zostaje na później: ${e.javaClass.simpleName} ${e.message}")
        return false
    }

    private fun pour(from: File, to: OutputStream) = FileInputStream(from).use { it.copyTo(to, 256 * 1024) }

    private fun rehome(app: Context, root: File, conv: String, from: File): Boolean {
        val room = MediaVault.room(app, conv) ?: throw MediaIo.LockedException()
        val to = File(File(root, room.dir), from.name)
        if (SealedFile.isSealed(from)) {
            to.parentFile?.mkdirs()
            return if (to.isFile) from.delete() else from.renameTo(to)
        }
        if (!to.isFile) {
            if (root.usableSpace < from.length() + SPARE) return false
            val at = from.lastModified()
            MediaIo.sealTo(to, room) { pour(from, it) }
            if (!MediaIo.isWhole(to) || MediaIo.length(to) != from.length()) { to.delete(); return !from.exists() }
            to.setLastModified(at)
        }
        if (!from.delete() && !from.exists()) to.delete()
        return true
    }

    private fun sealInPlace(app: Context, conv: String, file: File): Boolean {
        val room = MediaVault.room(app, conv) ?: throw MediaIo.LockedException()
        if (file.parentFile!!.usableSpace < file.length() + SPARE) return false
        val at = file.lastModified()
        MediaIo.sealTo(file, room) { pour(file, it) }
        file.setLastModified(at)
        return true
    }
}
