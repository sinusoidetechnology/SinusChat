package pl.sinusoide.sinuschat.decoy

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.util.Base64
import android.util.Log
import java.security.MessageDigest
import androidx.sqlite.db.SupportSQLiteDatabase
import pl.sinusoide.sinuschat.crypto.DbKeyManager
import pl.sinusoide.sinuschat.data.SinusChatDatabase

internal object DecoySync {

    private const val TAG = "DecoySync"
    private const val CHUNK = 400
    private const val BASE = "decoy_base"
    private val lock = Any()

    private fun mainDb(ctx: Context): SinusChatDatabase? {
        if (DbKeyManager.isDecoySession() || DbKeyManager.realKey() == null) return null
        val db = SinusChatDatabase.getInstance(ctx)
        return db.takeIf { it.openHelper.databaseName == SinusChatDatabase.MAIN_NAME }
    }

    fun mainToDecoy(ctx: Context, decoyKey: ByteArray, chats: Set<String>): Boolean = synchronized(lock) {
        val main = mainDb(ctx) ?: return false
        val decoy = try { SinusChatDatabase.openFile(ctx, SinusChatDatabase.DECOY_NAME, decoyKey) }
            catch (e: Throwable) { Log.e(TAG, "Otwarcie bazy zmyłki: ${e.message}"); return false }
        try {
            val src = main.openHelper.writableDatabase
            val dst = decoy.openHelper.writableDatabase
            dst.beginTransaction()
            try {
                dst.execSQL("CREATE TABLE IF NOT EXISTS $BASE (id TEXT NOT NULL PRIMARY KEY, h TEXT NOT NULL)")
                dst.delete(BASE, null, null)
                dst.delete("messages", null, null)
                dst.delete("calls", null, null)
                dst.delete("link_previews", null, null)
                for (part in chats.toList().chunked(CHUNK)) {
                    copy(src, dst, "messages", part, base = true)
                    copy(src, dst, "calls", part, base = false)
                }
                dst.setTransactionSuccessful()
            } finally {
                dst.endTransaction()
            }
            true
        } catch (e: Throwable) {
            Log.e(TAG, "Kopia do zmyłki nieudana: ${e.message}")
            false
        } finally {
            runCatching { decoy.close() }
        }
    }

    fun decoyToMain(ctx: Context, decoyKey: ByteArray): Boolean = synchronized(lock) {
        if (!ctx.getDatabasePath(SinusChatDatabase.DECOY_NAME).exists()) return true
        val main = mainDb(ctx) ?: return false
        val decoy = try { SinusChatDatabase.openFile(ctx, SinusChatDatabase.DECOY_NAME, decoyKey) }
            catch (e: Throwable) { Log.e(TAG, "Otwarcie bazy zmyłki: ${e.message}"); return false }
        try {
            val src = decoy.openHelper.writableDatabase
            val dst = main.openHelper.writableDatabase
            val base = HashMap<String, String>()
            val hasBase = src.query("SELECT name FROM sqlite_master WHERE type='table' AND name='$BASE'").use { it.moveToFirst() }
            if (hasBase) src.query("SELECT id, h FROM $BASE").use { c ->
                while (c.moveToNext()) base[c.getString(0)] = c.getString(1)
            }
            dst.beginTransaction()
            try {
                src.query("SELECT * FROM messages").use { c ->
                    val idCol = c.getColumnIndexOrThrow("id")
                    while (c.moveToNext()) {
                        val id = c.getString(idCol)
                        val cv = row(c)
                        val was = base.remove(id)
                        if (was == null || was != digest(cv)) dst.insert("messages", SQLiteDatabase.CONFLICT_REPLACE, cv)
                    }
                }
                src.query("SELECT * FROM calls").use { c ->
                    while (c.moveToNext()) dst.insert("calls", SQLiteDatabase.CONFLICT_IGNORE, row(c))
                }
                for (ids in base.keys.toList().chunked(CHUNK)) {
                    dst.delete("messages", "id IN (${ids.joinToString(",") { "?" }})", ids.toTypedArray<Any?>())
                }
                dst.setTransactionSuccessful()
            } finally {
                dst.endTransaction()
            }
            true
        } catch (e: Throwable) {
            Log.e(TAG, "Scalanie zmyłki nieudane: ${e.message}")
            false
        } finally {
            runCatching { decoy.close() }
        }
    }

    private fun copy(src: SupportSQLiteDatabase, dst: SupportSQLiteDatabase, table: String, ids: List<String>, base: Boolean) {
        if (ids.isEmpty()) return
        val marks = ids.joinToString(",") { "?" }
        src.query("SELECT * FROM $table WHERE conversationId IN ($marks)", ids.toTypedArray<Any?>()).use { c ->
            while (c.moveToNext()) {
                val cv = row(c)
                dst.insert(table, SQLiteDatabase.CONFLICT_REPLACE, cv)
                if (base) dst.insert(BASE, SQLiteDatabase.CONFLICT_REPLACE, ContentValues(2).apply {
                    put("id", cv.getAsString("id"))
                    put("h", digest(cv))
                })
            }
        }
    }

    private fun digest(cv: ContentValues): String {
        val md = MessageDigest.getInstance("SHA-256")
        for (k in cv.keySet().sorted()) {
            val v = cv.get(k) ?: continue
            md.update(k.toByteArray(Charsets.UTF_8))
            md.update(0)
            when (v) {
                is ByteArray -> { md.update(2); md.update(v) }
                else -> { md.update(3); md.update(v.toString().toByteArray(Charsets.UTF_8)) }
            }
            md.update(0)
        }
        return Base64.encodeToString(md.digest(), Base64.NO_WRAP)
    }

    private fun row(c: Cursor): ContentValues {
        val cv = ContentValues(c.columnCount)
        for (i in 0 until c.columnCount) {
            val n = c.getColumnName(i)
            when (c.getType(i)) {
                Cursor.FIELD_TYPE_NULL -> cv.putNull(n)
                Cursor.FIELD_TYPE_INTEGER -> cv.put(n, c.getLong(i))
                Cursor.FIELD_TYPE_FLOAT -> cv.put(n, c.getDouble(i))
                Cursor.FIELD_TYPE_BLOB -> cv.put(n, c.getBlob(i))
                else -> cv.put(n, c.getString(i))
            }
        }
        return cv
    }
}
