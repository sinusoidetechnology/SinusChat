package pl.sinusoide.sinuschat.util

import android.content.Context
import org.json.JSONObject
import pl.sinusoide.sinuschat.crypto.sealedPrefs
import pl.sinusoide.sinuschat.network.ApiClient
import pl.sinusoide.sinuschat.setup.AnonAccount
import pl.sinusoide.sinuschat.setup.SetupActivity

object AnonPqGate {

    private const val PREFS = "anon_pq_gate"
    private const val KEY_MISSING = "missing"
    private const val CHECK_EVERY_MS = 60_000L

    enum class Upgrade { OK, NO_KEY, FAILED }

    @Volatile private var lastCheck = 0L
    @Volatile private var confirmed = false
    @Volatile private var checking = false

    private fun prefs(ctx: Context) = ctx.applicationContext.sealedPrefs(PREFS)

    fun required(ctx: Context): Boolean =
        AnonAccount.isCurrent(ctx) && prefs(ctx).getBoolean(KEY_MISSING, false)

    fun refresh(ctx: Context, onChange: () -> Unit) {
        val app = ctx.applicationContext
        if (!AnonAccount.isCurrent(app) || confirmed) return
        val now = System.currentTimeMillis()
        if (checking || now - lastCheck < CHECK_EVERY_MS) return
        checking = true
        lastCheck = now
        AppExecutor.io {
            try {
                val r = ApiClient.getObject("/api/anon/pq-key", app) ?: return@io
                val before = required(app)
                if (r.optBoolean("present", false)) {
                    confirmed = true
                    prefs(app).edit().putBoolean(KEY_MISSING, false).apply()
                } else {
                    prefs(app).edit().putBoolean(KEY_MISSING, true).apply()
                }
                if (before != required(app)) AppExecutor.main { onChange() }
            } finally {
                checking = false
            }
        }
    }

    fun upgrade(ctx: Context): Upgrade {
        val app = ctx.applicationContext
        val hash = SetupActivity.getUserPhoneHash(app)
        val rk = BackupPrefs.recoveryKey(app)?.takeIf { AnonAccount.accountHash(it) == hash } ?: return Upgrade.NO_KEY
        val sig = AnonAccount.pqSign(rk, "SinusChat login pq bind v1|$hash") ?: return Upgrade.FAILED
        val pqKey = AnonAccount.loginPqPublicKey(rk)
        val r = ApiClient.postWithCode("/api/anon/pq-key", JSONObject()
            .put("loginPqKey", pqKey)
            .put("pqSignature", sig)
            .put("signature", AnonAccount.sign(rk, "SinusChat login pq bind v1|$hash|$pqKey")), app) ?: return Upgrade.FAILED
        if (r.first !in 200..299) return Upgrade.FAILED
        confirmed = true
        prefs(app).edit().putBoolean(KEY_MISSING, false).apply()
        return Upgrade.OK
    }
}
