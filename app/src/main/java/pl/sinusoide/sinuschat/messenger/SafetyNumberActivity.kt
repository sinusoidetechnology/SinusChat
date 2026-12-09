package pl.sinusoide.sinuschat.messenger
import pl.sinusoide.sinuschat.util.optStringOrNull

import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import pl.sinusoide.sinuschat.R
import pl.sinusoide.sinuschat.network.ApiClient
import pl.sinusoide.sinuschat.util.AppExecutor
import pl.sinusoide.sinuschat.util.PopupHelper
import pl.sinusoide.sinuschat.util.SecurityUtils
import pl.sinusoide.sinuschat.util.ThemeManager
import androidx.activity.enableEdgeToEdge

class SafetyNumberActivity : AppCompatActivity() {
    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(pl.sinusoide.sinuschat.util.LocaleManager.wrap(newBase))
    }

    private val dp by lazy { resources.displayMetrics.density }
    private var myHash = ""
    private var otherHash = ""
    private var otherName = ""
    private var otherKeyCache: String? = null

    private lateinit var qrImage: ImageView
    private lateinit var numbersGrid: LinearLayout
    private lateinit var verifyButton: TextView
    private lateinit var verifiedBadge: LinearLayout
    private lateinit var lockedNote: TextView
    private lateinit var scanHint: TextView
    private lateinit var qrTile: LinearLayout
    private lateinit var card: LinearLayout
    private lateinit var descText: TextView

    private var myFlatDigits: String? = null
    private var myGroups: List<String> = emptyList()
    private var isVerified = false
    private val green by lazy { androidx.core.content.ContextCompat.getColor(this, R.color.sinuschat_success) }

    private val scanLauncher = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode != RESULT_OK) return@registerForActivityResult
        val scanned = result.data?.getStringExtra("qr_result")?.trim() ?: return@registerForActivityResult
        compareScanned(scanned)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        ThemeManager.applyTheme(this)
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        myHash = intent.getStringExtra("myHash") ?: ""
        otherHash = intent.getStringExtra("otherUserHash") ?: ""
        otherName = intent.getStringExtra("otherUserName") ?: getString(R.string.caller_unknown)

        val bg = resolveThemeColor(R.attr.sinuschat_background)
        val scroll = android.widget.ScrollView(this).apply {
            setBackgroundColor(bg); fitsSystemWindows = true
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((16*dp).toInt(), 0, (16*dp).toInt(), (24*dp).toInt())
        }
        scroll.addView(root)

        root.addView(header(getString(R.string.safety_number_title)))

        card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = roundRect(pl.sinusoide.sinuschat.ui.ThemeUi.accent(this@SafetyNumberActivity), 28f)
            setPadding((24*dp).toInt(), (28*dp).toInt(), (24*dp).toInt(), (24*dp).toInt())
        }
        val cardLp = LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = (12*dp).toInt(); marginStart = (4*dp).toInt(); marginEnd = (4*dp).toInt()
        }

        qrTile = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = roundRect(0xFFFFFFFF.toInt(), 20f)
            setPadding((20*dp).toInt(), (20*dp).toInt(), (20*dp).toInt(), (16*dp).toInt())
        }
        qrImage = ImageView(this)
        qrTile.addView(qrImage, LinearLayout.LayoutParams((200*dp).toInt(), (200*dp).toInt()))
        qrTile.isClickable = true
        qrTile.setOnClickListener { openScanner() }
        scanHint = TextView(this).apply {
            text = getString(R.string.safety_tap_to_scan)
            textSize = 15f; setTextColor(0xFF666666.toInt())
            gravity = Gravity.CENTER
            setPadding(0, (12*dp).toInt(), 0, 0)
        }
        qrTile.addView(scanHint)
        card.addView(qrTile, LinearLayout.LayoutParams((240*dp).toInt(), -2).apply {
            topMargin = (8*dp).toInt()
        })

        numbersGrid = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        card.addView(numbersGrid, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = (24*dp).toInt(); bottomMargin = (20*dp).toInt()
        })

        verifyButton = TextView(this).apply {
            text = getString(R.string.safety_verify_manual)
            textSize = 16f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(0xFF2A2A2A.toInt())
            gravity = Gravity.CENTER
            background = roundRect(0xFFFFFFFF.toInt(), 40f)
            setPadding(0, (16*dp).toInt(), 0, (16*dp).toInt())
            isClickable = true
            setOnClickListener { manualEntry() }
        }
        card.addView(verifyButton, LinearLayout.LayoutParams(-1, -2))

        verifiedBadge = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = roundRect(green, 40f)
            setPadding((16*dp).toInt(), (14*dp).toInt(), (16*dp).toInt(), (14*dp).toInt())
            visibility = View.GONE
            addView(ImageView(this@SafetyNumberActivity).apply {
                setImageResource(R.drawable.ic_check); setColorFilter(0xFFFFFFFF.toInt())
            }, LinearLayout.LayoutParams((22*dp).toInt(), (22*dp).toInt()).apply { marginEnd = (10*dp).toInt() })
            addView(TextView(this@SafetyNumberActivity).apply {
                text = getString(R.string.safety_verified_badge)
                textSize = 16f; setTextColor(0xFFFFFFFF.toInt())
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            })
        }
        card.addView(verifiedBadge, LinearLayout.LayoutParams(-1, -2))

        lockedNote = TextView(this).apply {
            text = getString(R.string.safety_verified_locked)
            textSize = 13f; setTextColor(0xE6FFFFFF.toInt())
            gravity = Gravity.CENTER
            setLineSpacing(2 * dp, 1f)
            setPadding((4*dp).toInt(), (12*dp).toInt(), (4*dp).toInt(), 0)
            visibility = View.GONE
        }
        card.addView(lockedNote, LinearLayout.LayoutParams(-1, -2))

        root.addView(card, cardLp)

        if (ThemeManager.isFlow(this)) {
            val glass = pl.sinusoide.sinuschat.ui.FlowGlass
            card.background = pl.sinusoide.sinuschat.ui.GlassDrawable(dp,
                pl.sinusoide.sinuschat.ui.ThemeUi.accent(this), false, 28 * dp, null, emphasis = false)
            card.setTag(R.id.flow_glass_keep, true)
            qrTile.foreground = pl.sinusoide.sinuschat.ui.GlassDrawable(dp, null, false, 20 * dp, null, rimOnly = true)
            glass.pressable(qrTile, 0.96f)
            verifyButton.setTextColor(0xFFFFFFFF.toInt())
            glass.glass(verifyButton, 40f)
        }

        descText = TextView(this).apply {
            text = getString(R.string.safety_desc, otherName)
            textSize = 15f; setTextColor(pl.sinusoide.sinuschat.ui.ThemeUi.textSecondary(this@SafetyNumberActivity))
            gravity = Gravity.CENTER
            setLineSpacing((4*dp), 1f)
            setPadding((12*dp).toInt(), (24*dp).toInt(), (12*dp).toInt(), 0)
        }
        root.addView(descText)

        setContentView(scroll)
        loadSafetyNumber()
    }

    private fun loadSafetyNumber() {
        if (myHash.isEmpty() || otherHash.isEmpty()) return
        AppExecutor.io {
            val safety = SecurityUtils.loadSafety(this, myHash, otherHash)
            if (safety == null) {
                runOnUiThread { PopupHelper.showError(this, getString(R.string.safety_pq_missing)) }
                return@io
            }
            val otherKey = safety.otherKey
            otherKeyCache = otherKey

            val groups = safety.rows
            myGroups = groups.flatMap { it.trim().split(Regex("\\s+")) }
            val flatDigits = groups.joinToString(" ").replace("  ", " ")
            myFlatDigits = flatDigits
            val qrBmp = StyledQr.generate(flatDigits, (200 * dp).toInt())
            val stored = SecurityUtils.verifiedKey(this, otherHash)
            val verified = stored == otherKey

            runOnUiThread {
                qrImage.setImageBitmap(qrBmp)
                renderNumbers(groups)
                setVerifiedState(verified)
            }
        }
    }

    private fun renderNumbers(rows: List<String>) {
        numbersGrid.removeAllViews()
        for (row in rows) {
            val rowLayout = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
            }
            for (group in row.trim().split(Regex("\\s+"))) {
                rowLayout.addView(TextView(this).apply {
                    text = group
                    textSize = 22f
                    setTextColor(0xFFFFFFFF.toInt())
                    typeface = android.graphics.Typeface.MONOSPACE
                    gravity = Gravity.CENTER
                    maxLines = 1
                    setPadding(0, (5*dp).toInt(), 0, (5*dp).toInt())
                }, LinearLayout.LayoutParams(0, -2, 1f))
            }
            numbersGrid.addView(rowLayout, LinearLayout.LayoutParams(-1, -2))
        }
    }

    private fun setVerifiedState(verified: Boolean) {
        isVerified = verified
        verifyButton.visibility = if (verified) View.GONE else View.VISIBLE
        verifiedBadge.visibility = if (verified) View.VISIBLE else View.GONE
        lockedNote.visibility = if (verified) View.VISIBLE else View.GONE
        scanHint.visibility = if (verified) View.GONE else View.VISIBLE
        qrTile.isClickable = !verified
        card.foreground = if (verified) android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = 28 * dp
            setStroke((3 * dp).toInt(), green)
        } else null
    }

    private fun markVerified() {
        val key = otherKeyCache ?: return
        SecurityUtils.setVerified(this, otherHash, key)
        setVerifiedState(true)
        PopupHelper.showSuccess(this, getString(R.string.safety_match))
    }

    private fun manualEntry() {
        if (isVerified || myGroups.size != 12) return
        val primary = pl.sinusoide.sinuschat.ui.ThemeUi.textPrimary(this)
        val secondary = pl.sinusoide.sinuschat.ui.ThemeUi.textSecondary(this)
        val accent = pl.sinusoide.sinuschat.ui.ThemeUi.accent(this)
        val red = androidx.core.content.ContextCompat.getColor(this, R.color.sinuschat_error)
        val sheet = com.google.android.material.bottomsheet.BottomSheetDialog(this, R.style.Theme_SinusChat_BottomSheet)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundRect(pl.sinusoide.sinuschat.ui.ThemeUi.sheet(this@SafetyNumberActivity), 24f)
            setPadding((22*dp).toInt(), (22*dp).toInt(), (22*dp).toInt(), (22*dp).toInt())
        }
        root.addView(TextView(this).apply {
            text = getString(R.string.safety_manual_title); textSize = 19f; setTextColor(primary)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        })
        root.addView(TextView(this).apply {
            text = getString(R.string.safety_manual_hint, otherName); textSize = 14f; setTextColor(secondary)
            setLineSpacing(2 * dp, 1f)
            setPadding(0, (6*dp).toInt(), 0, (14*dp).toInt())
        })
        val cells = ArrayList<TextView>()
        val grid = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundRect(pl.sinusoide.sinuschat.ui.ThemeUi.inset(this@SafetyNumberActivity), 16f)
            setPadding((6*dp).toInt(), (10*dp).toInt(), (6*dp).toInt(), (10*dp).toInt())
        }
        for (r in 0 until 4) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (c in 0 until 3) {
                val cell = TextView(this).apply {
                    textSize = 19f; typeface = android.graphics.Typeface.MONOSPACE
                    gravity = Gravity.CENTER; maxLines = 1
                    setPadding(0, (4*dp).toInt(), 0, (4*dp).toInt())
                }
                cells += cell
                row.addView(cell, LinearLayout.LayoutParams(0, -2, 1f))
            }
            grid.addView(row, LinearLayout.LayoutParams(-1, -2))
        }
        root.addView(grid, LinearLayout.LayoutParams(-1, -2))
        val progress = TextView(this).apply {
            textSize = 14f; setTextColor(secondary); gravity = Gravity.CENTER
            setPadding(0, (14*dp).toInt(), 0, (8*dp).toInt())
        }
        root.addView(progress, LinearLayout.LayoutParams(-1, -2))
        val input = android.widget.EditText(this).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            filters = arrayOf(android.text.InputFilter.LengthFilter(5))
            textSize = 26f; setTextColor(primary)
            typeface = android.graphics.Typeface.MONOSPACE
            letterSpacing = 0.25f
            gravity = Gravity.CENTER
            background = roundRect(pl.sinusoide.sinuschat.ui.ThemeUi.inset(this@SafetyNumberActivity), 16f)
            setPadding((16*dp).toInt(), (12*dp).toInt(), (16*dp).toInt(), (12*dp).toInt())
            setHintTextColor(pl.sinusoide.sinuschat.ui.ThemeUi.textMuted(context))
            hint = "00000"
        }
        root.addView(input, LinearLayout.LayoutParams(-1, -2))
        val error = TextView(this).apply {
            textSize = 13.5f; setTextColor(red); gravity = Gravity.CENTER
            setPadding(0, (8*dp).toInt(), 0, 0)
            text = getString(R.string.safety_manual_wrong)
            visibility = View.INVISIBLE
        }
        root.addView(error, LinearLayout.LayoutParams(-1, -2))

        var index = 0
        fun refresh() {
            cells.forEachIndexed { i, cell ->
                when {
                    i < index -> { cell.text = myGroups[i]; cell.setTextColor(green) }
                    i == index -> { cell.text = "_____"; cell.setTextColor(accent) }
                    else -> { cell.text = "-----"; cell.setTextColor(secondary) }
                }
            }
            progress.text = getString(R.string.safety_manual_group, index + 1, myGroups.size)
        }
        refresh()
        input.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                val typed = s?.toString().orEmpty()
                if (typed.isNotEmpty()) error.visibility = View.INVISIBLE
                if (typed.length < 5) return
                if (typed == myGroups[index]) {
                    index++
                    input.post { input.setText("") }
                    if (index >= myGroups.size) {
                        sheet.dismiss()
                        markVerified()
                        return
                    }
                    refresh()
                } else {
                    error.visibility = View.VISIBLE
                    input.animate().translationX(10 * dp).setDuration(50).withEndAction {
                        input.animate().translationX(-10 * dp).setDuration(50).withEndAction {
                            input.animate().translationX(0f).setDuration(50).start()
                        }.start()
                    }.start()
                    input.post { input.setText("") }
                }
            }
        })
        sheet.setContentView(root)
        sheet.behavior.state = com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED
        sheet.behavior.skipCollapsed = true
        sheet.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE or
            android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        sheet.setOnShowListener { input.requestFocus() }
        sheet.show()
    }

    private fun openScanner() {
        if (myFlatDigits == null || isVerified) return
        scanLauncher.launch(Intent(this, QrScanActivity::class.java))
    }

    private fun compareScanned(scanned: String) {
        val mine = myFlatDigits ?: return
        val a = mine.filter { it.isDigit() }
        val b = scanned.filter { it.isDigit() }
        if (b.isEmpty()) {
            PopupHelper.showError(this, getString(R.string.safety_scan_invalid))
            return
        }
        if (a == b) {
            markVerified()
        } else {
            PopupHelper.showError(this, getString(R.string.safety_mismatch))
        }
    }

    private fun header(title: String): View {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (12*dp).toInt(), 0, (12*dp).toInt())
        }
        bar.addView(android.widget.ImageButton(this).apply {
            setImageResource(R.drawable.ic_back)
            setBackgroundResource(0); setColorFilter(pl.sinusoide.sinuschat.ui.ThemeUi.textPrimary(this@SafetyNumberActivity))
            setPadding((10*dp).toInt(), (10*dp).toInt(), (10*dp).toInt(), (10*dp).toInt())
            setOnClickListener { finish() }
            pl.sinusoide.sinuschat.ui.FlowGlass.glass(this, 22f, oval = true)
        }, LinearLayout.LayoutParams((44*dp).toInt(), (44*dp).toInt()))
        bar.addView(TextView(this).apply {
            text = title; textSize = 20f; setTextColor(pl.sinusoide.sinuschat.ui.ThemeUi.textPrimary(this@SafetyNumberActivity))
            setPadding((8*dp).toInt(), 0, 0, 0)
        })
        return bar
    }

    private fun roundRect(color: Int, radiusDp: Float): android.graphics.drawable.GradientDrawable {
        return android.graphics.drawable.GradientDrawable().apply {
            setColor(color)
            cornerRadius = radiusDp * dp
        }
    }

    private fun resolveThemeColor(attr: Int): Int {
        val tv = android.util.TypedValue()
        theme.resolveAttribute(attr, tv, true)
        return if (tv.resourceId != 0) androidx.core.content.ContextCompat.getColor(this, tv.resourceId) else tv.data
    }
}