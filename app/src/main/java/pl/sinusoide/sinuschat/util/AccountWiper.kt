package pl.sinusoide.sinuschat.util

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.util.Log
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import pl.sinusoide.sinuschat.bt.BtService
import pl.sinusoide.sinuschat.crypto.DbKeyManager
import pl.sinusoide.sinuschat.crypto.SealedPrefs
import pl.sinusoide.sinuschat.crypto.SecurePrefs
import pl.sinusoide.sinuschat.crypto.SignalStore
import pl.sinusoide.sinuschat.data.SinusChatDatabase
import pl.sinusoide.sinuschat.messenger.MessageListenerService
import pl.sinusoide.sinuschat.network.ApiClient
import pl.sinusoide.sinuschat.network.WebSocketManager
import pl.sinusoide.sinuschat.pclink.PcLinkServer
import pl.sinusoide.sinuschat.setup.SetupActivity
import java.io.File
import java.security.KeyStore
import java.util.concurrent.TimeUnit

object AccountWiper {

    private const val TAG = "AccountWiper"
    private const val SERVER_WAIT_S = 5L

    fun wipeAndRestart(context: Context) {
        val app = context.applicationContext
        stopWork(app)
        eraseLocal(app)
        RestartActivity.restartInto(app, Intent(app, SetupActivity::class.java), wipeDb = true)
    }

    fun panic(activity: Activity) {
        val app = activity.applicationContext
        val farewell = try { farewell(app) } catch (_: Throwable) { null }
        stopWork(app)
        dropKeys(app)
        activity.finishAffinity()
        Thread({
            eraseLocal(app)
            try { farewell?.execute()?.close() } catch (_: Throwable) {}
            android.os.Process.killProcess(android.os.Process.myPid())
        }, "wipe").start()
    }

    private fun farewell(app: Context): okhttp3.Call? {
        val token = ApiClient.getToken(app) ?: return null
        val request = Request.Builder().url("${ApiClient.BASE_URL}/api/conversations/wipe")
            .header("Authorization", "Bearer $token")
            .post("{}".toRequestBody("application/json".toMediaType()))
            .build()
        return ApiClient.httpClient(app).newBuilder().callTimeout(SERVER_WAIT_S, TimeUnit.SECONDS).build().newCall(request)
    }

    private fun stopWork(app: Context) {
        quiet { MessageListenerService.stop(app) }
        quiet { app.stopService(Intent(app, BtService::class.java)) }
        quiet { PcLinkServer.shutdown() }
        quiet { ChatBubbles.clear(app) }
        quiet { ShareTargets.clear(app) }
        quiet { androidx.core.app.NotificationManagerCompat.from(app).cancelAll() }
        quiet { WebSocketManager.reset() }
        quiet { ApiClient.resetSession() }
    }

    private fun dropKeys(app: Context) {
        quiet { DbKeyManager.wipe(app) }
        quiet {
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            for (alias in ks.aliases().toList()) quiet { ks.deleteEntry(alias) }
        }
    }

    private fun eraseLocal(app: Context) {
        quiet { SinusChatDatabase.reset() }
        quiet { SignalStore.wipe(app) }
        quiet { SealedPrefs.wipe(app) }
        dropKeys(app)
        SecurePrefs.forgetAll()
        LastPreviews.clear()
        for (name in app.databaseList()) quiet { app.deleteDatabase(name) }
        File(app.dataDir, "shared_prefs").listFiles()?.forEach { f ->
            quiet { app.deleteSharedPreferences(f.name.removeSuffix(".bak").removeSuffix(".xml")) }
            f.delete()
        }
        File(app.dataDir, "app_webview").deleteRecursively()
        app.cacheDir?.deleteRecursively()
        app.externalCacheDir?.deleteRecursively()
        app.filesDir.listFiles()?.filter { !isModel(it) }?.forEach { it.deleteRecursively() }
    }

    private fun isModel(f: File) = f.isFile && f.name.contains(".litertlm")

    private inline fun quiet(block: () -> Unit) {
        try { block() } catch (e: Throwable) { Log.w(TAG, "${e.javaClass.simpleName}: ${e.message}") }
    }
}
