package pl.sinusoide.sinuschat.util

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import pl.sinusoide.sinuschat.R
import pl.sinusoide.sinuschat.crypto.DbKeyManager
import pl.sinusoide.sinuschat.crypto.sealedPrefs
import pl.sinusoide.sinuschat.setup.AnonAccount

object KeyPdf {

    private const val TAG = "KeyPdf"
    private const val PREFS = "sinuschat_backup"
    private const val KEY = "key_pdf"
    private const val FLAGS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

    private fun prefs(ctx: Context) = ctx.applicationContext.sealedPrefs(PREFS)

    private fun known(ctx: Context): Set<String> = prefs(ctx).getStringSet(KEY, null).orEmpty()

    private fun keep(ctx: Context, uris: Set<String>) = prefs(ctx).edit().putStringSet(KEY, uris).apply()

    private fun onPhone(uri: Uri): Boolean {
        val id = try { DocumentsContract.getDocumentId(uri) } catch (_: Exception) { return false }
        return when (uri.authority) {
            "com.android.providers.downloads.documents", "com.android.providers.media.documents" -> true
            "com.android.externalstorage.documents" -> id.startsWith("primary:") || id.startsWith("home:")
            else -> false
        }
    }

    fun saved(ctx: Context, uri: Uri): Boolean {
        if (!onPhone(uri)) return false
        try { ctx.contentResolver.takePersistableUriPermission(uri, FLAGS) }
        catch (e: SecurityException) { Log.w(TAG, "Bez stałego dostępu do pliku"); return true }
        keep(ctx, known(ctx) + uri.toString())
        return true
    }

    fun left(ctx: Context): List<Uri> {
        if (DbKeyManager.isDecoySession()) return emptyList()
        val all = known(ctx)
        val here = all.filter { exists(ctx, Uri.parse(it)) }
        if (here.size != all.size) keep(ctx, here.toSet())
        return here.map { Uri.parse(it) }
    }

    fun delete(ctx: Context): Boolean {
        for (uri in left(ctx)) {
            try { DocumentsContract.deleteDocument(ctx.contentResolver, uri) }
            catch (e: Exception) { Log.w(TAG, "Usuwanie: ${e.javaClass.simpleName}") }
            if (exists(ctx, uri)) continue
            try { ctx.contentResolver.releasePersistableUriPermission(uri, FLAGS) } catch (_: SecurityException) {}
        }
        return left(ctx).isEmpty()
    }

    private fun exists(ctx: Context, uri: Uri): Boolean = try {
        ctx.contentResolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID), null, null, null)
            ?.use { it.moveToFirst() } ?: false
    } catch (_: Exception) { false }

    fun warning(ctx: Context): Int =
        if (AnonAccount.isCurrent(ctx)) R.string.key_pdf_text_account else R.string.key_pdf_text
}
