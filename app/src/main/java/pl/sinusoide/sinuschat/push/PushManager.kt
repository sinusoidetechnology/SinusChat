package pl.sinusoide.sinuschat.push

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import org.unifiedpush.android.connector.UnifiedPush
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.messaging.FirebaseMessaging
import org.json.JSONObject
import pl.sinusoide.sinuschat.BuildConfig
import pl.sinusoide.sinuschat.network.ApiClient
import pl.sinusoide.sinuschat.util.AppExecutor
import pl.sinusoide.sinuschat.util.NotificationPrefs
import pl.sinusoide.sinuschat.util.NotificationPrefs.PushMode

object PushManager {

    private const val TAG = "PushManager"

    fun isFcmBuilt(): Boolean =
        BuildConfig.FCM_API_KEY.isNotEmpty() && BuildConfig.FCM_APP_ID.isNotEmpty() &&
            BuildConfig.FCM_PROJECT_ID.isNotEmpty() && BuildConfig.FCM_SENDER_ID.isNotEmpty()

    fun hasPlayServices(ctx: Context): Boolean = try {
        GoogleApiAvailability.getInstance()
            .isGooglePlayServicesAvailable(ctx) == ConnectionResult.SUCCESS
    } catch (_: Throwable) { false }

    fun initIfFcm(ctx: Context) {
        if (NotificationPrefs.pushMode(ctx) == PushMode.FCM) ensureFirebase(ctx)
    }

    private fun ensureFirebase(ctx: Context): Boolean {
        if (!isFcmBuilt()) return false
        return try {
            if (FirebaseApp.getApps(ctx).isEmpty()) {
                FirebaseApp.initializeApp(ctx.applicationContext, FirebaseOptions.Builder()
                    .setApiKey(BuildConfig.FCM_API_KEY)
                    .setApplicationId(BuildConfig.FCM_APP_ID)
                    .setProjectId(BuildConfig.FCM_PROJECT_ID)
                    .setGcmSenderId(BuildConfig.FCM_SENDER_ID)
                    .build())
            }
            true
        } catch (e: Exception) { Log.w(TAG, "Firebase init: ${e.message}"); false }
    }

    fun serverSupportsFcm(ctx: Context): Boolean =
        ApiClient.getObject("/api/push/config", ctx)?.optBoolean("fcm", false) == true

    enum class Result { OK, NOT_BUILT, NO_PLAY_SERVICES, SERVER_UNAVAILABLE, FAILED, NO_DISTRIBUTOR, DISTRIBUTOR_STOPPED }

    private const val UP_TIMEOUT_MS = 30_000L
    private val main = Handler(Looper.getMainLooper())
    private var upPending: ((Result) -> Unit)? = null
    private val upTimeout = Runnable { finishUp(Result.FAILED) }

    fun hasDistributor(ctx: Context): Boolean =
        try { UnifiedPush.getDistributors(ctx.applicationContext).isNotEmpty() } catch (_: Throwable) { false }

    fun upDistributorName(ctx: Context): String? =
        try { UnifiedPush.getAckDistributor(ctx.applicationContext)?.let { appLabel(ctx, it) } } catch (_: Throwable) { null }

    fun appLabel(ctx: Context, pkg: String): String = try {
        val pm = ctx.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    } catch (_: Throwable) { pkg }

    fun savedDistributor(ctx: Context): String? =
        try { UnifiedPush.getSavedDistributor(ctx.applicationContext) } catch (_: Throwable) { null }

    private fun isStopped(ctx: Context, pkg: String): Boolean = try {
        ctx.packageManager.getApplicationInfo(pkg, 0).flags and android.content.pm.ApplicationInfo.FLAG_STOPPED != 0
    } catch (_: Throwable) { false }

    private fun finishUp(result: Result) {
        main.removeCallbacks(upTimeout)
        val cb = upPending ?: return
        upPending = null
        cb(result)
    }

    fun pickDistributor(activity: Activity, done: (Result) -> Unit) {
        val app = activity.applicationContext
        if (!hasDistributor(app)) { done(Result.NO_DISTRIBUTOR); return }
        try {
            UnifiedPush.tryUseCurrentOrDefaultDistributor(activity) { ok ->
                main.post {
                    val pkg = savedDistributor(app)
                    done(when {
                        !ok -> Result.NO_DISTRIBUTOR
                        pkg != null && isStopped(app, pkg) -> Result.DISTRIBUTOR_STOPPED
                        else -> Result.OK
                    })
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "UP distributor: ${e.message}")
            done(Result.FAILED)
        }
    }

    fun enableUnified(activity: Activity, done: (Result) -> Unit) {
        val app = activity.applicationContext
        if (!hasDistributor(app)) { done(Result.NO_DISTRIBUTOR); return }
        AppExecutor.io {
            val vapid = ApiClient.getObject("/api/push/config", app)?.optString("vapid").orEmpty()
                .takeIf { it.length in 80..100 }
            AppExecutor.main {
                if (vapid == null) { done(Result.SERVER_UNAVAILABLE); return@main }
                upPrefs(app).edit().putString("vapid", vapid).apply()
                pickDistributor(activity) { picked ->
                    if (picked != Result.OK) { done(picked); return@pickDistributor }
                    finishUp(Result.FAILED)
                    upPending = done
                    main.postDelayed(upTimeout, UP_TIMEOUT_MS)
                    try { UnifiedPush.register(app, vapid = vapid) }
                    catch (e: Exception) { Log.w(TAG, "UP register: ${e.message}"); finishUp(Result.FAILED) }
                }
            }
        }
    }

    fun onUpEndpoint(ctx: Context, url: String, pubKey: String?, auth: String?) {
        val app = ctx.applicationContext
        val wanted = upPending != null || NotificationPrefs.pushMode(app) == PushMode.UNIFIED
        if (!wanted) { stopUnified(app); return }
        if (pubKey.isNullOrEmpty() || auth.isNullOrEmpty()) { main.post { finishUp(Result.FAILED) }; return }
        AppExecutor.io {
            val ok = registerWebPush(app, url, pubKey, auth)
            AppExecutor.main {
                if (ok && NotificationPrefs.pushMode(app) != PushMode.UNIFIED) {
                    val wasFcm = NotificationPrefs.pushMode(app) == PushMode.FCM
                    NotificationPrefs.setPushMode(app, PushMode.UNIFIED)
                    if (wasFcm) stopFcm(app)
                    pl.sinusoide.sinuschat.messenger.MessageListenerService.modeChanged(app)
                }
                finishUp(if (ok) Result.OK else Result.FAILED)
            }
        }
    }

    fun onUpLost(ctx: Context, why: String) {
        val app = ctx.applicationContext
        pl.sinusoide.sinuschat.util.LinkLog.addThrottled(app, "up", why)
        main.post {
            if (upPending != null) { finishUp(Result.FAILED); return@post }
            if (NotificationPrefs.pushMode(app) != PushMode.UNIFIED) return@post
            NotificationPrefs.setPushMode(app, PushMode.NO_GOOGLE)
            AppExecutor.io { registerWithServer(app, PushMode.NO_GOOGLE, null) }
            pl.sinusoide.sinuschat.messenger.MessageListenerService.modeChanged(app)
        }
    }

    private fun stopUnified(app: Context) {
        try { UnifiedPush.unregister(app) } catch (e: Throwable) { Log.w(TAG, "UP unregister: ${e.message}") }
    }

    private fun stopFcm(app: Context) {
        if (FirebaseApp.getApps(app).isEmpty()) return
        try {
            val fm = FirebaseMessaging.getInstance()
            fm.isAutoInitEnabled = false
            fm.deleteToken()
        } catch (e: Exception) { Log.w(TAG, "deleteToken: ${e.message}") }
    }

    private fun upPrefs(ctx: Context) = ctx.getSharedPreferences("sinuschat_unifiedpush", Context.MODE_PRIVATE)

    fun enableFcm(ctx: Context, done: (Result) -> Unit) {
        val app = ctx.applicationContext
        if (!isFcmBuilt()) { done(Result.NOT_BUILT); return }
        if (!hasPlayServices(app)) { done(Result.NO_PLAY_SERVICES); return }
        AppExecutor.io {
            if (!serverSupportsFcm(app)) { AppExecutor.main { done(Result.SERVER_UNAVAILABLE) }; return@io }
            AppExecutor.main {
                if (!ensureFirebase(app)) { done(Result.FAILED); return@main }
                val fm = FirebaseMessaging.getInstance()
                fm.isAutoInitEnabled = true
                fm.token.addOnCompleteListener { task ->
                    val token = if (task.isSuccessful) task.result else null
                    if (token.isNullOrEmpty()) {
                        Log.w(TAG, "Brak tokenu FCM", task.exception)
                        fm.isAutoInitEnabled = false
                        done(Result.FAILED); return@addOnCompleteListener
                    }
                    AppExecutor.io {
                        val ok = registerWithServer(app, PushMode.FCM, token)
                        AppExecutor.main {
                            if (ok) {
                                val wasUp = NotificationPrefs.pushMode(app) == PushMode.UNIFIED
                                NotificationPrefs.setPushMode(app, PushMode.FCM)
                                if (wasUp) stopUnified(app)
                                done(Result.OK)
                            } else {
                                fm.isAutoInitEnabled = false
                                done(Result.FAILED)
                            }
                        }
                    }
                }
            }
        }
    }

    fun disableFcm(ctx: Context, done: (Boolean) -> Unit) {
        val app = ctx.applicationContext
        val wasUp = NotificationPrefs.pushMode(app) == PushMode.UNIFIED
        NotificationPrefs.setPushMode(app, PushMode.NO_GOOGLE)
        if (wasUp) stopUnified(app)
        AppExecutor.io {
            val ok = registerWithServer(app, PushMode.NO_GOOGLE, null)
            AppExecutor.main {
                stopFcm(app)
                done(ok)
            }
        }
    }

    fun syncOnStart(ctx: Context) {
        val app = ctx.applicationContext
        if (!ApiClient.isAuthenticated(app)) return
        when (NotificationPrefs.pushMode(app)) {
            PushMode.NO_GOOGLE -> if (syncedKey(app) != "ntfy") AppExecutor.io { registerWithServer(app, PushMode.NO_GOOGLE, null) }
            PushMode.UNIFIED -> AppExecutor.io {
                val vapid = upPrefs(app).getString("vapid", null) ?: run {
                    val config = ApiClient.getObject("/api/push/config", app) ?: return@io
                    val fresh = config.optString("vapid").takeIf { it.length in 80..100 }
                    if (fresh == null) { onUpLost(app, "serwer bez UnifiedPush"); return@io }
                    upPrefs(app).edit().putString("vapid", fresh).apply()
                    fresh
                }
                AppExecutor.main {
                    val distributor = try { UnifiedPush.getAckDistributor(app) ?: UnifiedPush.getSavedDistributor(app) }
                        catch (_: Throwable) { null }
                    if (distributor == null) { onUpLost(app, "brak dystrybutora UnifiedPush"); return@main }
                    try { UnifiedPush.register(app, vapid = vapid) } catch (e: Exception) { Log.w(TAG, "UP register: ${e.message}") }
                }
            }
            PushMode.FCM -> AppExecutor.main {
                if (!ensureFirebase(app)) return@main
                FirebaseMessaging.getInstance().token.addOnSuccessListener { token ->
                    if (!token.isNullOrEmpty() && syncedKey(app) != fcmKey(token))
                        AppExecutor.io { registerWithServer(app, PushMode.FCM, token) }
                }
            }
        }
    }

    fun retryUnified(ctx: Context) {
        val app = ctx.applicationContext
        if (NotificationPrefs.pushMode(app) != PushMode.UNIFIED || syncedKey(app).startsWith("up:")) return
        syncOnStart(app)
    }

    fun onNewToken(ctx: Context, token: String) {
        val app = ctx.applicationContext
        if (NotificationPrefs.pushMode(app) != PushMode.FCM) return
        AppExecutor.io { registerWithServer(app, PushMode.FCM, token) }
    }

    private fun registerWebPush(ctx: Context, url: String, pubKey: String, auth: String): Boolean {
        val key = "up:" + (url + pubKey + auth).hashCode()
        if (syncedKey(ctx) == key && NotificationPrefs.pushMode(ctx) == PushMode.UNIFIED) return true
        val body = JSONObject().put("mode", "webpush").put("endpoint", url).put("p256dh", pubKey).put("auth", auth)
        val ok = ApiClient.post("/api/user/push", body, ctx)?.optBoolean("ok", false) == true
        ctx.getSharedPreferences(SYNC_PREFS, Context.MODE_PRIVATE).edit().putString("synced", if (ok) key else "").apply()
        return ok
    }

    private fun registerWithServer(ctx: Context, mode: PushMode, token: String?): Boolean {
        val body = JSONObject().put("mode", if (mode == PushMode.FCM) "fcm" else "ntfy")
        if (token != null) body.put("token", token)
        val ok = ApiClient.post("/api/user/push", body, ctx)?.optBoolean("ok", false) == true
        ctx.getSharedPreferences(SYNC_PREFS, Context.MODE_PRIVATE).edit()
            .putString("synced", if (ok) (if (token != null) fcmKey(token) else "ntfy") else "").apply()
        return ok
    }

    private const val SYNC_PREFS = "sinuschat_push_sync"
    private fun syncedKey(ctx: Context) = ctx.getSharedPreferences(SYNC_PREFS, Context.MODE_PRIVATE).getString("synced", "") ?: ""
    private fun fcmKey(token: String) = "fcm:" + token.hashCode()
}
