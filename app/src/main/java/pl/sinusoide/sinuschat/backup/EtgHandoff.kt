package pl.sinusoide.sinuschat.backup

import android.content.Context
import android.net.Uri
import android.util.Log

object EtgHandoff {

    const val PACKAGE = "org.etg.migration"
    private val URI: Uri = Uri.parse("content://$PACKAGE.sinuschat/backup")

    @Volatile private var tried = false

    fun available(ctx: Context): Boolean = try {
        ctx.packageManager.resolveContentProvider("$PACKAGE.sinuschat", 0) != null
    } catch (_: Exception) { false }

    fun label(ctx: Context): String = try {
        val pm = ctx.packageManager
        pm.getApplicationInfo(PACKAGE, 0).loadLabel(pm).toString()
    } catch (_: Exception) { "ETG" }

    fun pullOnce(ctx: Context): Boolean {
        val app = ctx.applicationContext
        if (ExternalBackup.pendingRestore(app) != null) return false
        if (tried) return false
        tried = true
        if (!available(app)) return false
        val waiting = try {
            app.contentResolver.query(URI, null, null, null, null)?.use { it.moveToFirst() } == true
        } catch (e: Exception) {
            Log.w(TAG, "zapytanie: ${e.javaClass.simpleName}")
            false
        }
        if (!waiting) return false
        return try {
            ExternalBackup.stage(app, URI, forRestore = true, source = label(app))
            true
        } catch (e: Throwable) {
            Log.w(TAG, "kopia: ${e.javaClass.simpleName}")
            false
        }
    }

    fun consumed(ctx: Context) {
        val app = ctx.applicationContext
        if (!available(app)) return
        try { app.contentResolver.delete(URI, null, null) } catch (e: Exception) {
            Log.w(TAG, "usuwanie: ${e.javaClass.simpleName}")
        }
    }

    private const val TAG = "EtgHandoff"
}
