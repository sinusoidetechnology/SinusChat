package pl.sinusoide.sinuschat.crypto

import android.content.Context
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.util.Log
import net.zetetic.database.DatabaseErrorHandler
import net.zetetic.database.sqlcipher.SQLiteDatabase
import net.zetetic.database.sqlcipher.SQLiteNotADatabaseException
import pl.sinusoide.sinuschat.data.SinusChatDatabase
import java.io.File
import java.io.IOException

object DbCrypto {

    private const val TAG = "DbCrypto"

    private fun dbFile(ctx: Context) = ctx.getDatabasePath(SinusChatDatabase.MAIN_NAME)

    fun dbExists(context: Context): Boolean = dbFile(context).exists()

    fun isDbEncrypted(context: Context): Boolean = swap(context).isSealed()

    internal fun ensureEncrypted(context: Context, dbKey: ByteArray): DbSwap.Trouble {
        if (DbSwap.isPlain(dbFile(context))) SinusChatDatabase.reset()
        var error: String? = null
        val trouble = swap(context) { e ->
            Log.e(TAG, "Szyfrowanie bazy nieudane", e)
            error = e.message ?: e.toString()
        }.ensure(DbKeyManager.passphrase(dbKey).toByteArray(Charsets.UTF_8))
        val note = if (trouble == DbSwap.Trouble.NONE) null else error ?: trouble.name
        if (note != DbKeyManager.getMigrationError(context)) DbKeyManager.setMigrationError(context, note)
        return trouble
    }

    internal fun dropWithoutKey(context: Context) {
        if (swap(context).dropWithoutKey()) Log.w(TAG, "Zaszyfrowana baza bez klucza usunięta")
    }

    internal fun dropAll(context: Context) {
        SinusChatDatabase.reset()
        swap(context).dropAll()
    }

    private fun swap(context: Context, report: (Throwable) -> Unit = {}) = DbSwap(dbFile(context), Cipher, report)

    private object Cipher : DbSwap.Engine {

        private val keepFile = DatabaseErrorHandler { _, _ -> }

        private fun open(file: File, pass: ByteArray?, flags: Int): SQLiteDatabase {
            System.loadLibrary("sqlcipher")
            return SQLiteDatabase.openDatabase(file.path, pass, null, flags, keepFile, null)
        }

        private fun text(db: SQLiteDatabase, sql: String): String =
            db.rawQuery(sql, null as Array<String>?).use { if (it.moveToFirst()) it.getString(0).orEmpty() else "" }

        private fun healthy(db: SQLiteDatabase) = text(db, "PRAGMA quick_check(1)") == "ok"

        private fun shape(db: SQLiteDatabase): List<String> {
            val out = mutableListOf("version ${text(db, "PRAGMA user_version")}")
            val tables = mutableListOf<String>()
            db.rawQuery("SELECT type, name, ifnull(sql, '') FROM sqlite_master WHERE name NOT LIKE 'sqlite_%' ORDER BY type, name",
                null as Array<String>?).use {
                while (it.moveToNext()) {
                    out += "${it.getString(0)} ${it.getString(1)} ${it.getString(2)}"
                    if (it.getString(0) == "table") tables += it.getString(1)
                }
            }
            for (t in tables) out += "$t ${text(db, "SELECT count(*) FROM \"$t\"")}"
            return out
        }

        private fun healthyWithoutWriting(file: File): Boolean? = try {
            open(file, null, SQLiteDatabase.OPEN_READONLY).use { healthy(it) }
        } catch (e: Exception) {
            if (isUnreadable(e)) false else null
        }

        override fun seal(from: File, to: File, pass: ByteArray) {
            val checked = healthyWithoutWriting(from)
            if (checked == false) throw DbSwap.DamagedException("stara baza jest uszkodzona")
            if (!to.exists() && !to.createNewFile()) throw IOException("nie da się utworzyć nowej bazy")
            val before = try {
                open(from, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
                    if (checked == null && !healthy(db)) throw DbSwap.DamagedException("stara baza jest uszkodzona")
                    if (text(db, "PRAGMA wal_checkpoint(TRUNCATE)") != "0") throw IOException("stara baza jest zajęta")
                    if (text(db, "PRAGMA journal_mode=DELETE") != "delete") throw IOException("stara baza nie zamyka dziennika")
                    val shape = shape(db)
                    val version = text(db, "PRAGMA user_version").toInt()
                    db.execSQL("ATTACH DATABASE '${to.path}' AS encrypted KEY '${String(pass, Charsets.UTF_8)}'")
                    text(db, "SELECT sqlcipher_export('encrypted')")
                    db.execSQL("PRAGMA encrypted.user_version = $version")
                    db.execSQL("DETACH DATABASE encrypted")
                    shape
                }
            } catch (e: DbSwap.DamagedException) {
                throw e
            } catch (e: Exception) {
                throw if (isUnreadable(e)) DbSwap.DamagedException("stara baza jest uszkodzona", e) else e
            }
            open(to, pass, SQLiteDatabase.OPEN_READONLY).use { db ->
                if (!healthy(db) || shape(db) != before) throw IOException("nowa baza różni się od starej")
            }
        }

        override fun opens(file: File, pass: ByteArray): Boolean = try {
            open(file, pass, SQLiteDatabase.OPEN_READONLY).use { text(it, "SELECT count(*) FROM sqlite_master").isNotEmpty() }
        } catch (e: Exception) {
            if (isUnreadable(e)) false else throw e
        }

        private fun isUnreadable(e: Throwable) = DbSwap.causes(e).any {
            it is SQLiteDatabaseCorruptException || it is SQLiteNotADatabaseException || "not a database" in it.message.orEmpty()
        }
    }
}
