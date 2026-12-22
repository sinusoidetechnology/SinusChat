package pl.sinusoide.sinuschat

import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.LeadingMarginSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import okhttp3.Request
import pl.sinusoide.sinuschat.network.ApiClient
import pl.sinusoide.sinuschat.ui.SineProgressRing
import pl.sinusoide.sinuschat.ui.ThemeUi
import pl.sinusoide.sinuschat.util.AppExecutor
import pl.sinusoide.sinuschat.util.LocaleManager
import pl.sinusoide.sinuschat.util.PrivacySettings
import pl.sinusoide.sinuschat.util.SafeEngine
import pl.sinusoide.sinuschat.util.ThemeManager
import java.io.File
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.TimeUnit

class DocumentsActivity : AppCompatActivity() {

    enum class Doc(val key: String, val title: Int, val icon: Int) {
        TERMS("regulamin", R.string.docs_terms, R.drawable.ic_document),
        PRIVACY("prywatnosc", R.string.docs_privacy, R.drawable.ic_shield),
        DATA("dane", R.string.docs_data, R.drawable.ic_lock),
        LICENSE("licencja", R.string.docs_license, R.drawable.ic_key),
        AI("modele-ai", R.string.docs_ai, R.drawable.ic_lightbulb)
    }

    companion object {
        private const val EXTRA_DOC = "doc"
        private const val EXTRA_OSS = "oss"
        private const val BASE = "https://sinusoide.pl/assets/docs/"

        fun open(ctx: Context) = ctx.startActivity(Intent(ctx, DocumentsActivity::class.java))
        private fun openDoc(ctx: Context, doc: Doc) =
            ctx.startActivity(Intent(ctx, DocumentsActivity::class.java).putExtra(EXTRA_DOC, doc.name))
        private fun openOss(ctx: Context) =
            ctx.startActivity(Intent(ctx, DocumentsActivity::class.java).putExtra(EXTRA_OSS, true))
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleManager.wrap(newBase))
    }

    private val dp by lazy { resources.displayMetrics.density }
    private var cPrimary = 0
    private var cSecondary = 0
    private var cAccent = 0
    private var cCard = 0
    private lateinit var body: LinearLayout
    private lateinit var titleView: TextView

    private val lang by lazy { if (LocaleManager.getEffective(this) == "pl") "pl" else "en" }

    override fun onCreate(savedInstanceState: Bundle?) {
        ThemeManager.applyTheme(this)
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        supportActionBar?.hide()
        PrivacySettings.applyAntyView(this)

        cPrimary = ThemeUi.textPrimary(this)
        cSecondary = ThemeUi.textSecondary(this)
        cAccent = ThemeUi.accent(this)
        cCard = ThemeUi.card(this)

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((6 * dp).toInt(), (6 * dp).toInt(), (16 * dp).toInt(), (6 * dp).toInt())
        }
        bar.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_back); setColorFilter(cPrimary)
            val p = (10 * dp).toInt(); setPadding(p, p, p, p)
            background = ContextCompat.getDrawable(this@DocumentsActivity, R.drawable.bg_menu_ripple)
            contentDescription = getString(R.string.back)
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams((44 * dp).toInt(), (44 * dp).toInt()))
        titleView = TextView(this).apply {
            textSize = 19f; setTextColor(cPrimary); typeface = Typeface.DEFAULT_BOLD
            maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding((8 * dp).toInt(), 0, 0, 0)
        }
        bar.addView(titleView, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(bar)

        val scroll = ScrollView(this).apply { clipToPadding = false; isFillViewport = true }
        body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((16 * dp).toInt(), (8 * dp).toInt(), (16 * dp).toInt(), (24 * dp).toInt())
        }
        scroll.addView(body)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            bar.setPadding(b.left + (6 * dp).toInt(), b.top + (6 * dp).toInt(), b.right + (16 * dp).toInt(), (6 * dp).toInt())
            scroll.setPadding(b.left, 0, b.right, b.bottom)
            insets
        }
        setContentView(root)

        val doc = intent.getStringExtra(EXTRA_DOC)?.let { runCatching { Doc.valueOf(it) }.getOrNull() }
        when {
            doc != null -> showDoc(doc)
            intent.getBooleanExtra(EXTRA_OSS, false) -> showOss()
            else -> showList()
        }
    }

    private fun showList() {
        titleView.text = getString(R.string.docs_title)
        body.addView(TextView(this).apply {
            text = getString(R.string.docs_live_note)
            textSize = 13f; setTextColor(cSecondary)
            setPadding((6 * dp).toInt(), (4 * dp).toInt(), (6 * dp).toInt(), (14 * dp).toInt())
        })
        val card = card()
        Doc.values().forEachIndexed { i, d ->
            if (i > 0) card.addView(divider())
            card.addView(row(d.icon, getString(d.title)) { openDoc(this, d) })
        }
        card.addView(divider())
        card.addView(row(R.drawable.ic_code, getString(R.string.oss_title)) { openOss(this) })
        body.addView(card)
        body.addView(TextView(this).apply {
            text = getString(R.string.docs_open_site)
            textSize = 13.5f; setTextColor(cAccent); gravity = Gravity.CENTER
            val p = (12 * dp).toInt(); setPadding(p, p, p, p)
            background = ContextCompat.getDrawable(this@DocumentsActivity, R.drawable.bg_menu_ripple)
            setOnClickListener { SafeEngine.openLink(this@DocumentsActivity, "${AppConfig.DOCS_URL}?lang=$lang") }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = (12 * dp).toInt() })
    }

    private fun cacheFile(doc: Doc) = File(File(filesDir, "docs").apply { mkdirs() }, "${doc.key}-$lang.txt")

    private fun showDoc(doc: Doc) {
        titleView.text = getString(doc.title)
        val text = TextView(this).apply {
            textSize = 15f; setTextColor(cPrimary)
            setLineSpacing(0f, 1.25f)
            setTextIsSelectable(true)
            setPadding((6 * dp).toInt(), 0, (6 * dp).toInt(), 0)
        }
        val status = TextView(this).apply {
            textSize = 12.5f; setTextColor(cSecondary)
            setPadding((6 * dp).toInt(), (4 * dp).toInt(), (6 * dp).toInt(), (12 * dp).toInt())
        }
        val loader = SineProgressRing(this).apply {
            color = cAccent; disc = 0; showCancel = false; isClickable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val loaderBox = FrameLayout(this).apply {
            addView(loader, FrameLayout.LayoutParams((44 * dp).toInt(), (44 * dp).toInt(), Gravity.CENTER))
        }
        body.addView(status)
        body.addView(loaderBox, LinearLayout.LayoutParams(-1, (120 * dp).toInt()))
        body.addView(text)

        val cache = cacheFile(doc)
        val cached = cache.takeIf { it.exists() && it.length() > 0 }?.readText()
        if (cached != null) {
            loaderBox.visibility = View.GONE
            text.text = render(cached)
            status.text = getString(R.string.docs_checking)
        } else status.text = getString(R.string.docs_loading)

        val app = applicationContext
        AppExecutor.io {
            val fresh = fetch(app, "$BASE${doc.key}-$lang.txt")
            if (fresh != null && fresh != cached) try { cache.writeText(fresh) } catch (_: Exception) {}
            AppExecutor.main {
                if (isFinishing || isDestroyed) return@main
                loaderBox.visibility = View.GONE
                when {
                    fresh != null -> {
                        if (fresh != cached) text.text = render(fresh)
                        status.text = getString(R.string.docs_updated_now)
                    }
                    cached != null -> status.text = getString(R.string.docs_offline,
                        DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(cache.lastModified())))
                    else -> {
                        status.text = getString(R.string.docs_failed)
                        text.text = ""
                    }
                }
            }
        }
    }

    private fun fetch(ctx: Context, url: String): String? = try {
        val tor = PrivacySettings.isTorEnabled(ctx)
        val client = ApiClient.httpClient(ctx).newBuilder()
            .callTimeout(if (tor) 60 else 20, TimeUnit.SECONDS).build()
        val req = Request.Builder().url(url).header("Cache-Control", "no-cache").build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) null
            else {
                val type = resp.header("Content-Type").orEmpty()
                val body = resp.body?.string()
                if (body == null || body.length > 400_000 || type.contains("html", true) || body.isBlank()) null else body
            }
        }
    } catch (_: Exception) { null }

    private fun render(raw: String): CharSequence {
        val lines = raw.replace("\r\n", "\n").split('\n')
        val out = SpannableStringBuilder()
        val bullet = (18 * dp).toInt()
        var i = 0
        fun para() { if (out.isNotEmpty() && !out.endsWith("\n\n")) out.append(if (out.endsWith("\n")) "\n" else "\n\n") }
        while (i < lines.size) {
            val line = lines[i].trimEnd()
            val next = lines.getOrNull(i + 1)?.trim().orEmpty()
            when {
                line.isBlank() -> {}
                next.length >= 3 && next.all { it == '=' } -> { i++ }
                next.length >= 3 && next.all { it == '-' } -> {
                    para()
                    val s = out.length
                    out.append(line.trim())
                    out.setSpan(StyleSpan(Typeface.BOLD), s, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    out.setSpan(RelativeSizeSpan(1.12f), s, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    out.setSpan(ForegroundColorSpan(cAccent), s, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    i++
                }
                line.trimStart().startsWith("! ") -> {
                    para()
                    val s = out.length
                    out.append(line.trimStart().removePrefix("! ").trim())
                    out.setSpan(StyleSpan(Typeface.BOLD), s, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    out.setSpan(LeadingMarginSpan.Standard(bullet / 2), s, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                line.trimStart().startsWith("- ") -> {
                    if (out.isNotEmpty() && !out.endsWith("\n")) out.append("\n")
                    if (out.isNotEmpty() && !out.endsWith("\n\n") && i > 0 && lines[i - 1].isBlank() &&
                        !(lines.getOrNull(i - 2)?.trimStart()?.startsWith("- ") ?: false)) out.append("\n")
                    val s = out.length
                    out.append("•  ").append(line.trimStart().removePrefix("- ").trim())
                    out.setSpan(LeadingMarginSpan.Standard(bullet / 2, bullet + bullet / 2), s, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                else -> {
                    para()
                    out.append(line.trim())
                }
            }
            i++
        }
        return out
    }

    private class Oss(val name: String, val author: String, val license: String, val url: String)

    private val oss = listOf(
        Oss("libsignal", "Signal Messenger", "AGPL-3.0", "https://github.com/signalapp/libsignal"),
        Oss("WebRTC", "The WebRTC project authors", "BSD-3-Clause", "https://webrtc.org"),
        Oss("Tor", "The Tor Project", "BSD-3-Clause", "https://www.torproject.org"),
        Oss("tor-android, jtorctl", "Guardian Project", "BSD-3-Clause", "https://github.com/guardianproject/tor-android"),
        Oss("Tor GeoIP (IPFire Location)", "IPFire", "CC BY-SA 4.0", "https://location.ipfire.org"),
        Oss("SQLCipher", "Zetetic LLC", "BSD-3-Clause", "https://www.zetetic.net/sqlcipher"),
        Oss("Bouncy Castle", "Legion of the Bouncy Castle", "MIT (Bouncy Castle Licence)", "https://www.bouncycastle.org"),
        Oss("Conscrypt", "Google", "Apache-2.0", "https://github.com/google/conscrypt"),
        Oss("Tink", "Google", "Apache-2.0", "https://github.com/tink-crypto/tink-java"),
        Oss("OkHttp, Okio", "Square", "Apache-2.0", "https://square.github.io/okhttp"),
        Oss("Glide", "Bump Technologies", "BSD, Apache-2.0", "https://github.com/bumptech/glide"),
        Oss("ZXing", "ZXing authors", "Apache-2.0", "https://github.com/zxing/zxing"),
        Oss("ZXing Android Embedded", "JourneyApps", "Apache-2.0", "https://github.com/journeyapps/zxing-android-embedded"),
        Oss("libphonenumber", "Google", "Apache-2.0", "https://github.com/google/libphonenumber"),
        Oss("UnifiedPush connector", "UnifiedPush", "Apache-2.0", "https://unifiedpush.org"),
        Oss("TranslateKit", "DuckDuckGo", "Apache-2.0", "https://github.com/duckduckgo"),
        Oss("LiteRT-LM", "Google AI Edge", "Apache-2.0", "https://github.com/google-ai-edge/LiteRT-LM"),
        Oss("Firebase Cloud Messaging SDK", "Google", "Apache-2.0", "https://github.com/firebase/firebase-android-sdk"),
        Oss("AndroidX (Core, AppCompat, Activity, Fragment, RecyclerView, ViewPager2, Room, SQLite, Lifecycle, WorkManager, Biometric, Security, Media3)", "The Android Open Source Project", "Apache-2.0", "https://developer.android.com/jetpack/androidx"),
        Oss("Material Components", "Google", "Apache-2.0", "https://github.com/material-components/material-components-android"),
        Oss("Material Symbols", "Google", "Apache-2.0", "https://github.com/google/material-design-icons"),
        Oss("Sora", "Jonathan Barnbrook, Julián Moncada", "SIL OFL 1.1", "https://github.com/sora-xor/sora-font"),
        Oss("Kotlin, kotlinx.serialization", "JetBrains", "Apache-2.0", "https://kotlinlang.org"),
        Oss("desugar_jdk_libs", "Google", "GPL-2.0 with Classpath Exception", "https://github.com/google/desugar_jdk_libs")
    )

    private fun showOss() {
        titleView.text = getString(R.string.oss_title)
        body.addView(TextView(this).apply {
            text = getString(R.string.oss_desc)
            textSize = 13f; setTextColor(cSecondary)
            setPadding((6 * dp).toInt(), (4 * dp).toInt(), (6 * dp).toInt(), (14 * dp).toInt())
        })
        val card = card()
        oss.forEachIndexed { i, o ->
            if (i > 0) card.addView(divider(16))
            card.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding((16 * dp).toInt(), (12 * dp).toInt(), (16 * dp).toInt(), (12 * dp).toInt())
                background = ContextCompat.getDrawable(this@DocumentsActivity, R.drawable.bg_menu_ripple)
                isClickable = true
                setOnClickListener { SafeEngine.openLink(this@DocumentsActivity, o.url) }
                addView(TextView(context).apply { text = o.name; textSize = 15f; setTextColor(cPrimary) })
                addView(TextView(context).apply {
                    text = "${o.author}  ·  ${o.license}"
                    textSize = 12.5f; setTextColor(cSecondary)
                    setPadding(0, (2 * dp).toInt(), 0, 0)
                })
            })
        }
        body.addView(card)
    }

    private fun row(icon: Int, title: String, onClick: () -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding((14 * dp).toInt(), (12 * dp).toInt(), (12 * dp).toInt(), (12 * dp).toInt())
        background = ContextCompat.getDrawable(this@DocumentsActivity, R.drawable.bg_menu_ripple)
        isClickable = true
        setOnClickListener { onClick() }
        addView(ImageView(context).apply {
            setImageResource(icon); setColorFilter(cAccent)
            background = GradientDrawable().apply { cornerRadius = 12 * dp; setColor((cAccent and 0x00FFFFFF) or 0x24000000) }
            val p = (9 * dp).toInt(); setPadding(p, p, p, p)
        }, LinearLayout.LayoutParams((40 * dp).toInt(), (40 * dp).toInt()).apply { marginEnd = (14 * dp).toInt() })
        addView(TextView(context).apply { text = title; textSize = 15.5f; setTextColor(cPrimary) },
            LinearLayout.LayoutParams(0, -2, 1f))
        addView(ImageView(context).apply {
            setImageResource(R.drawable.ic_chevron_right); setColorFilter((cSecondary and 0x00FFFFFF) or 0xAA000000.toInt())
        }, LinearLayout.LayoutParams((20 * dp).toInt(), (20 * dp).toInt()))
    }

    private fun card() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = ThemeUi.rounded(context, cCard, 18f)
        clipToOutline = true
    }

    private fun divider(startDp: Int = 68) = View(this).apply {
        setBackgroundColor(ThemeUi.divider(context))
        layoutParams = LinearLayout.LayoutParams(-1, (1 * dp).toInt().coerceAtLeast(1)).apply {
            marginStart = (startDp * dp).toInt()
        }
    }
}
