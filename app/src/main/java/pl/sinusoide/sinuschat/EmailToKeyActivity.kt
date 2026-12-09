package pl.sinusoide.sinuschat

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.CountDownTimer
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import org.json.JSONObject
import pl.sinusoide.sinuschat.network.ApiClient
import pl.sinusoide.sinuschat.setup.AnonAccount
import pl.sinusoide.sinuschat.setup.SetupActivity
import pl.sinusoide.sinuschat.ui.CodeInputView
import pl.sinusoide.sinuschat.ui.IconDrawView
import pl.sinusoide.sinuschat.ui.ThemeUi
import pl.sinusoide.sinuschat.util.AccountMove
import pl.sinusoide.sinuschat.util.AppExecutor
import pl.sinusoide.sinuschat.util.BackupPrefs
import pl.sinusoide.sinuschat.util.LocaleManager
import pl.sinusoide.sinuschat.util.LoginLock
import pl.sinusoide.sinuschat.util.RecoveryKey
import pl.sinusoide.sinuschat.util.ThemeManager
import java.net.URLEncoder

class EmailToKeyActivity : AppCompatActivity() {

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleManager.wrap(newBase))
    }

    private val dp by lazy { resources.displayMetrics.density }
    private var cPrimary = 0
    private var cSecondary = 0
    private var cAccent = 0
    private var cDanger = 0
    private lateinit var body: LinearLayout
    private var busy = false
    private var done = false
    private var ticket = ""
    private var resendTimer: CountDownTimer? = null
    private val email by lazy { SetupActivity.getUserEmail(this) }

    private val kitLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (BackupPrefs.recoveryKey(this) != null) verifyWords()
    }

    private val verifyLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        if (r.resultCode != RESULT_OK) return@registerForActivityResult
        val typed = r.data?.getStringExtra(RecoveryKeyActivity.EXTRA_KEY)?.let { RecoveryKey.fromStorage(it) }
        val mine = BackupPrefs.recoveryKey(this)
        if (typed == null || mine == null || !typed.matches(mine.id)) return@registerForActivityResult
        showCode()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        ThemeManager.applyTheme(this)
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        supportActionBar?.hide()
        if (AnonAccount.isCurrent(this) || email.isBlank()) { finish(); return }

        cPrimary = ThemeUi.textPrimary(this)
        cSecondary = ThemeUi.attrOrNull(this, R.attr.sinuschat_text_secondary) ?: 0xFF7F91A4.toInt()
        cAccent = ThemeUi.accent(this)
        cDanger = androidx.core.content.ContextCompat.getColor(this, R.color.sinuschat_error)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { if (!busy) leave() }
        })

        val root = FrameLayout(this)
        val scroll = ScrollView(this).apply { isFillViewport = true; clipToPadding = false }
        body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding((24 * dp).toInt(), (16 * dp).toInt(), (24 * dp).toInt(), (24 * dp).toInt())
        }
        scroll.addView(body, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
        root.addView(scroll, FrameLayout.LayoutParams(-1, -1))
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
                or WindowInsetsCompat.Type.ime())
            scroll.setPadding(b.left, b.top + (12 * dp).toInt(), b.right, b.bottom)
            insets
        }
        setContentView(root)
        showIntro()
    }

    private fun leave() {
        if (done) setResult(RESULT_OK)
        finish()
    }

    private fun icon() = ImageView(this).apply {
        setImageResource(R.drawable.ic_key)
        imageTintList = android.content.res.ColorStateList.valueOf(IconDrawView.ink(this@EmailToKeyActivity))
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun addIcon() {
        body.addView(icon(), LinearLayout.LayoutParams((96 * dp).toInt(), (96 * dp).toInt()).apply {
            topMargin = (28 * dp).toInt(); bottomMargin = (24 * dp).toInt()
        })
    }

    private fun animateIn() {
        for (i in 0 until body.childCount) {
            val c = body.getChildAt(i)
            if (c.visibility != View.VISIBLE) continue
            c.alpha = 0f; c.translationY = 18 * dp
            c.animate().alpha(1f).translationY(0f).setStartDelay(40L + i * 40L).setDuration(300)
                .setInterpolator(DecelerateInterpolator()).start()
        }
    }

    private fun showIntro() {
        body.removeAllViews()
        addIcon()
        body.addView(text(getString(R.string.to_key_title), 24f, cPrimary, true))
        body.addView(text(getString(R.string.to_key_desc), 15f, cSecondary, false).apply {
            setPadding(0, (10 * dp).toInt(), 0, 0)
        })
        body.addView(text(getString(R.string.to_key_warn), 14f, cDanger, true).apply {
            val ph = (14 * dp).toInt(); val pv = (10 * dp).toInt(); setPadding(ph, pv, ph, pv)
            background = GradientDrawable().apply {
                cornerRadius = 14 * dp
                setColor((cDanger and 0x00FFFFFF) or 0x22000000)
            }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = (16 * dp).toInt() })
        body.addView(button(getString(R.string.to_key_next), true) { startKeyStep() },
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = (22 * dp).toInt() })
        body.addView(button(getString(R.string.cancel), false) { leave() },
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = (6 * dp).toInt() })
        animateIn()
    }

    private fun startKeyStep() {
        if (BackupPrefs.recoveryKey(this) == null) {
            kitLauncher.launch(RecoveryKeyActivity.kitIntent(this).putExtra(RecoveryKeyActivity.EXTRA_SKIP_LOCK, true))
        } else verifyWords()
    }

    private fun verifyWords() {
        val key = BackupPrefs.recoveryKey(this) ?: return
        verifyLauncher.launch(RecoveryKeyActivity.enterIntent(this, key.id))
    }

    private lateinit var codeInput: CodeInputView
    private lateinit var codeError: TextView
    private lateinit var resend: TextView
    private lateinit var progress: ProgressBar

    private fun showCode() {
        body.removeAllViews()
        addIcon()
        body.addView(text(getString(R.string.to_key_code_title), 22f, cPrimary, true))
        body.addView(text(getString(R.string.to_key_code_desc, email), 15f, cSecondary, false).apply {
            setPadding(0, (10 * dp).toInt(), 0, (18 * dp).toInt())
        })
        codeInput = CodeInputView(this)
        body.addView(codeInput, LinearLayout.LayoutParams(-1, -2))
        codeError = text("", 13.5f, cDanger, false).apply {
            visibility = View.GONE
            setPadding(0, (10 * dp).toInt(), 0, 0)
        }
        body.addView(codeError)
        progress = ProgressBar(this).apply {
            isIndeterminate = true
            indeterminateTintList = android.content.res.ColorStateList.valueOf(cAccent)
            visibility = View.GONE
        }
        body.addView(progress, LinearLayout.LayoutParams((32 * dp).toInt(), (32 * dp).toInt()).apply { topMargin = (12 * dp).toInt() })
        resend = text(getString(R.string.resend_code), 14f, cAccent, true).apply {
            setPadding(0, (14 * dp).toInt(), 0, (6 * dp).toInt())
            setOnClickListener { if (!busy) sendCode() }
        }
        body.addView(resend)
        body.addView(button(getString(R.string.cancel), false) { if (!busy) leave() },
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = (14 * dp).toInt() })
        codeInput.onEdit = { if (codeError.visibility == View.VISIBLE) codeError.visibility = View.GONE }
        codeInput.onComplete = { verifyCode(it) }
        codeInput.onFullCode = { verifyCode(it) }
        animateIn()
        sendCode()
        codeInput.post { codeInput.focus() }
    }

    private fun showCodeError(msg: String) {
        codeError.text = msg
        codeError.visibility = View.VISIBLE
    }

    private fun postForm(action: String, form: String): JSONObject? = try {
        val r = ApiClient.rawPost(this, "${AppConfig.AUTH_URL}?action=$action", form.toByteArray(),
            "application/x-www-form-urlencoded")?.second?.toString(Charsets.UTF_8) ?: ""
        runCatching { JSONObject(r) }.getOrNull()
    } catch (_: Exception) { null }

    private fun sendCode() {
        busy = true
        progress.visibility = View.VISIBLE
        resend.isClickable = false
        AppExecutor.io {
            val json = postForm("send", "action=send&purpose=login&lang=" + LocaleManager.getEffective(this) +
                "&email=" + URLEncoder.encode(email, "UTF-8"))
            val ok = json?.optBoolean("success", false) == true
            if (ok) json?.optString("ticket")?.takeIf { it.isNotEmpty() }?.let { ticket = it }
            AppExecutor.main {
                if (isFinishing || isDestroyed) return@main
                busy = false
                progress.visibility = View.GONE
                if (!ok) showCodeError(json?.optString("error")?.takeIf { it.isNotEmpty() }
                    ?: getString(if (json == null) R.string.error_connection else R.string.code_send_failed))
                cooldown()
            }
        }
    }

    private fun cooldown() {
        resendTimer?.cancel()
        resend.isClickable = false
        resend.setTextColor(ThemeUi.textMuted(this))
        resendTimer = object : CountDownTimer(60_000L, 1000) {
            override fun onTick(ms: Long) {
                val s = ms / 1000
                resend.text = getString(R.string.resend_timer_format, s / 60, s % 60)
            }
            override fun onFinish() {
                resend.text = getString(R.string.resend_code)
                resend.isClickable = true
                resend.setTextColor(cAccent)
            }
        }.start()
    }

    private fun requestVerify(code: String): JSONObject? {
        if (ticket.isNotEmpty()) {
            try {
                val b = JSONObject().put("email", email).put("code", code).put("ticket", ticket).toString()
                val r = ApiClient.rawPost(this, "${AppConfig.API_BASE}/api/auth/verify", b.toByteArray(Charsets.UTF_8),
                    "application/json; charset=utf-8")
                if (r != null && r.first == 200) return JSONObject(r.second?.toString(Charsets.UTF_8) ?: "")
            } catch (_: Exception) {}
        }
        return postForm("verify", "action=verify&email=" + URLEncoder.encode(email, "UTF-8") + "&code=" + code +
            (if (ticket.isNotEmpty()) "&ticket=" + URLEncoder.encode(ticket, "UTF-8") else ""))
    }

    private fun verifyCode(code: String) {
        if (code.length != CodeInputView.LENGTH || busy) return
        busy = true
        codeInput.setLocked(true)
        progress.visibility = View.VISIBLE
        codeError.visibility = View.GONE
        AppExecutor.io {
            val json = requestVerify(code)
            val proof = json?.takeIf { it.optBoolean("success", false) }?.optString("authProof")?.takeIf { it.isNotEmpty() }
            AppExecutor.main {
                if (isFinishing || isDestroyed) return@main
                if (proof == null) {
                    busy = false
                    progress.visibility = View.GONE
                    codeInput.setLocked(false)
                    if (json == null) showCodeError(getString(R.string.error_connection))
                    else {
                        codeInput.showError()
                        showCodeError(json.optString("error").ifEmpty { getString(R.string.wrong_code) })
                    }
                    return@main
                }
                codeInput.showSuccess()
                convert(proof)
            }
        }
    }

    private fun convert(emailProof: String) {
        busy = true
        progress.visibility = View.VISIBLE
        val app = applicationContext
        AppExecutor.io {
            val rk = BackupPrefs.recoveryKey(app)
            val oldHash = SetupActivity.getUserPhoneHash(app)
            var resp: JSONObject? = null
            var ok = false
            if (rk != null && oldHash.isNotEmpty()) {
                val newHash = AnonAccount.accountHash(rk)
                val text = "SinusChat to key v1|$oldHash|$newHash"
                val pq = AnonAccount.pqSign(rk, text)
                if (pq != null) {
                    val r = ApiClient.postWithCode("/api/user/to-key", JSONObject()
                        .put("newHash", newHash)
                        .put("loginKey", AnonAccount.loginPublicKey(rk))
                        .put("loginPqKey", AnonAccount.loginPqPublicKey(rk))
                        .put("signature", AnonAccount.sign(rk, text))
                        .put("pqSignature", pq)
                        .put("emailProof", emailProof), app)
                    resp = r?.second?.let { runCatching { JSONObject(it) }.getOrNull() }
                    ok = r != null && r.first in 200..299 && resp?.optBoolean("ok", false) == true
                    if (ok) {
                        val contacts = try { AccountMove.moveLocally(app, oldHash, newHash) } catch (_: Exception) { emptyList() }
                        resp?.optString("token")?.takeIf { it.isNotEmpty() }?.let { ApiClient.saveToken(app, it) }
                        SetupActivity.updateEmailAndHash(app, AnonAccount.idFor(rk), newHash)
                        LoginLock.adopt(app, 0)
                        pl.sinusoide.sinuschat.network.WebSocketManager.forceReconnect()
                        AppExecutor.io {
                            AccountMove.announceMove(app, oldHash, newHash, contacts)
                            try { pl.sinusoide.sinuschat.crypto.ProfileCrypto.ensureSynced(app) } catch (_: Exception) {}
                        }
                    }
                }
            }
            AppExecutor.main {
                if (isFinishing || isDestroyed) return@main
                busy = false
                progress.visibility = View.GONE
                if (ok) {
                    done = true
                    resendTimer?.cancel()
                    showDone()
                } else {
                    codeInput.setLocked(false)
                    codeInput.clear()
                    showCodeError(resp?.optString("error")?.takeIf { it.isNotEmpty() } ?: getString(R.string.to_key_failed))
                }
            }
        }
    }

    private fun showDone() {
        body.removeAllViews()
        addIcon()
        body.addView(text(getString(R.string.to_key_done_title), 22f, cPrimary, true))
        body.addView(text(getString(R.string.to_key_done_desc), 15f, cSecondary, false).apply {
            setPadding(0, (10 * dp).toInt(), 0, 0)
        })
        body.addView(button(getString(R.string.to_key_done), true) { leave() },
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = (22 * dp).toInt() })
        animateIn()
    }

    override fun onDestroy() {
        resendTimer?.cancel()
        super.onDestroy()
    }

    private fun text(value: CharSequence, size: Float, color: Int, bold: Boolean) = TextView(this).apply {
        text = value; textSize = size; setTextColor(color)
        gravity = Gravity.CENTER
        if (bold) typeface = Typeface.DEFAULT_BOLD
        setLineSpacing(2 * dp, 1f)
    }

    private fun button(label: String, primary: Boolean, onClick: () -> Unit) = TextView(this).apply {
        text = label; textSize = 16f; gravity = Gravity.CENTER
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(if (primary) Color.WHITE else cPrimary)
        val pv = (15 * dp).toInt(); setPadding((20 * dp).toInt(), pv, (20 * dp).toInt(), pv)
        background = android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(if (primary) 0x40FFFFFF else (cPrimary and 0x00FFFFFF) or 0x22000000),
            GradientDrawable().apply {
                cornerRadius = 26 * dp
                setColor(if (primary) cAccent else Color.TRANSPARENT)
            }, null)
        isClickable = true
        setOnClickListener { onClick() }
    }
}
