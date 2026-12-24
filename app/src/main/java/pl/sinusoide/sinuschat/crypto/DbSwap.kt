package pl.sinusoide.sinuschat.crypto

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption

internal class DbSwap(
    private val db: File,
    private val engine: Engine,
    private val report: (Throwable) -> Unit = {}
) {

    enum class Trouble { NONE, BUSY, LOST, SPACE, DAMAGED }

    interface Engine {
        fun seal(from: File, to: File, pass: ByteArray)
        fun opens(file: File, pass: ByteArray): Boolean
    }

    class DamagedException(message: String, cause: Throwable? = null) : IOException(message, cause)

    private val tmp = File(db.parentFile, "migration_tmp.db")
    private val copy = File(db.path + ".plainbak")
    private val former = File(db.path + ".encbak")

    fun isSealed(): Boolean = db.length() >= HEAD.length && !isPlain(db)

    fun ensure(pass: ByteArray): Trouble {
        try {
            if (isPlain(copy) && !isPlain(db) && !(isSealed() && engine.opens(db, pass))) {
                family(db).forEach { it.delete() }
                move(copy, db)
            }
        } catch (e: Throwable) {
            report(e)
            return Trouble.BUSY
        }
        if (isPlain(db)) {
            val trouble = convert(pass)
            if (trouble != Trouble.NONE) return trouble
        }
        dropLeftovers()
        return Trouble.NONE
    }

    fun dropWithoutKey(): Boolean {
        if (!isSealed() || isPlain(copy)) return false
        family(db).forEach { it.delete() }
        return true
    }

    fun dropAll() {
        family(db).forEach { it.delete() }
        dropLeftovers()
    }

    private fun dropLeftovers() = (family(tmp) + copy + former).forEach { it.delete() }

    private fun convert(pass: ByteArray): Trouble {
        family(tmp).forEach { it.delete() }
        val need = family(db).sumOf { it.length() } + SPARE
        if ((db.parentFile?.usableSpace ?: 0L) < need) return Trouble.SPACE
        return try {
            engine.seal(db, tmp, pass)
            if (tmp.length() < HEAD.length || isPlain(tmp)) throw IOException("nowa baza nie jest zaszyfrowana")
            RandomAccessFile(tmp, "rw").use { it.fd.sync() }
            if (journals(db).any { it.length() > 0L }) throw IOException("stara baza ma jeszcze niezapisane zmiany")
            family(db).drop(1).forEach { it.delete() }
            move(tmp, db)
            Trouble.NONE
        } catch (e: Throwable) {
            report(e)
            family(tmp).forEach { it.delete() }
            when {
                e is DamagedException -> Trouble.DAMAGED
                causes(e).any { it.javaClass.simpleName.contains("Full") } -> Trouble.SPACE
                else -> Trouble.BUSY
            }
        }
    }

    private fun move(from: File, to: File) {
        Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        try { FileChannel.open(to.parentFile!!.toPath(), StandardOpenOption.READ).use { it.force(true) } } catch (_: IOException) {}
    }

    companion object {
        private const val HEAD = "SQLite format 3"
        private const val SPARE = 16L * 1024 * 1024

        fun isPlain(file: File): Boolean {
            if (!file.isFile || file.length() < HEAD.length) return false
            val head = ByteArray(HEAD.length)
            return try {
                file.inputStream().use { java.io.DataInputStream(it).readFully(head) }
                String(head, Charsets.US_ASCII) == HEAD
            } catch (_: IOException) { false }
        }

        fun family(file: File): List<File> = listOf(file) + journals(file) + File(file.path + "-shm")

        private fun journals(file: File) = listOf(File(file.path + "-wal"), File(file.path + "-journal"))

        fun causes(e: Throwable): Sequence<Throwable> = generateSequence(e) { it.cause }
    }
}
