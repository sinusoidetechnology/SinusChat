package pl.sinusoide.sinuschat.messenger

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.text.method.PasswordTransformationMethod
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.widget.NestedScrollView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import pl.sinusoide.sinuschat.R
import pl.sinusoide.sinuschat.link.AccountCard
import pl.sinusoide.sinuschat.ui.FlowGlass
import pl.sinusoide.sinuschat.ui.PaperSheetDialog
import pl.sinusoide.sinuschat.ui.ThemeColors
import pl.sinusoide.sinuschat.ui.ThemeUi
import pl.sinusoide.sinuschat.util.AppExecutor
import pl.sinusoide.sinuschat.util.MediaManager
import java.io.ByteArrayOutputStream
import java.io.InputStream

class AccountForm private constructor(
    private val activity: Activity,
    private val pick: () -> Unit,
    private val send: (AccountCard) -> Boolean
) {
    private val tc = ThemeColors(activity)
    private val mark = if (tc.flow) 0xE6FFFFFF.toInt() else tc.accent
    private val d = activity.resources.displayMetrics.density
    private val sheet = PaperSheetDialog(activity, R.style.Theme_SinusChat_BottomSheet_Input)

    private var kind = AccountCard.NAME
    private var byKey = false
    private var keyName = ""
    private var keyData: ByteArray? = null
    private var keyError = 0
    private var shown = false

    private val kinds = LinkedHashMap<String, TextView>()
    private val painted = HashMap<TextView, Boolean>()
    private lateinit var loginLabel: TextView
    private lateinit var login: EditText
    private lateinit var password: EditText
    private lateinit var passwordCard: View
    private lateinit var keyCard: LinearLayout
    private lateinit var keyTitle: TextView
    private lateinit var keySize: TextView
    private lateinit var keyRemove: ImageView
    private lateinit var keyHint: TextView
    private lateinit var tabPassword: TextView
    private lateinit var tabKey: TextView
    private lateinit var sendButton: TextView

    private fun px(v: Float) = (v * d).toInt()
    private fun str(id: Int) = activity.getString(id)

    fun onFile(uri: Uri) {
        val app = activity.applicationContext
        AppExecutor.io {
            val name = AttachmentSender.displayName(app, uri) ?: uri.lastPathSegment.orEmpty()
            val data = runCatching { app.contentResolver.openInputStream(uri)?.use { readLimited(it) } }.getOrNull()
            AppExecutor.main {
                if (!sheet.isShowing) { data?.fill(0); return@main }
                keyError = when {
                    data == null -> R.string.cant_read_file
                    data.isEmpty() -> R.string.acct_key_empty
                    data.size > AccountCard.MAX_FILE -> R.string.acct_key_too_big
                    else -> 0
                }
                if (keyError == 0) {
                    keyData?.fill(0)
                    keyData = data
                    keyName = AccountCard.safeName(name)
                } else data?.fill(0)
                render()
            }
        }
    }

    private fun readLimited(input: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8 * 1024)
        while (out.size() <= AccountCard.MAX_FILE) {
            val n = input.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private fun show() {
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(20f), px(12f), px(20f), px(16f))
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        }
        root.addView(View(activity).apply {
            background = GradientDrawable().apply { cornerRadius = 3 * d; setColor(ThemeUi.handle(activity)) }
        }, LinearLayout.LayoutParams(px(36f), px(4f)).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = px(18f) })
        root.addView(head(), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(16f) })
        root.addView(kindGrid(), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(8f) })

        login = input(EditorInfo.IME_ACTION_NEXT, AccountCard.MAX_LOGIN)
        loginLabel = caption("")
        root.addView(card(loginLabel, login), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(14f) })
        root.addView(tabs(), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(12f) })

        password = input(EditorInfo.IME_ACTION_DONE, AccountCard.MAX_PASSWORD).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val eye = icon(R.drawable.ic_visibility, tc.text2, 42f, 10f)
        fun paintEye() {
            val at = password.selectionEnd.coerceAtLeast(0)
            password.transformationMethod = if (shown) null else PasswordTransformationMethod.getInstance()
            password.setSelection(at.coerceAtMost(password.length()))
            eye.setImageResource(if (shown) R.drawable.ic_visibility_off else R.drawable.ic_visibility)
            eye.contentDescription = str(if (shown) R.string.acct_hide else R.string.acct_show)
        }
        eye.setOnClickListener { shown = !shown; paintEye() }
        paintEye()
        passwordCard = card(caption(str(R.string.acct_password)), password, eye)
        root.addView(passwordCard, LinearLayout.LayoutParams(-1, -2))
        root.addView(keyRow(), LinearLayout.LayoutParams(-1, -2))
        keyHint = TextView(activity).apply {
            textSize = 12.5f
            setPadding(px(4f), px(8f), px(4f), 0)
        }
        root.addView(keyHint, LinearLayout.LayoutParams(-1, -2))

        sendButton = TextView(activity).apply {
            text = str(R.string.forward_send_cd)
            textSize = 16f
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            background = ThemeUi.rounded(activity, tc.accent, 26f)
            setPadding(0, px(14f), 0, px(14f))
            setOnClickListener { finish() }
        }
        root.addView(sendButton, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(18f) })
        root.addView(TextView(activity).apply {
            text = str(R.string.cancel)
            textSize = 15f
            setTextColor(tc.text2)
            gravity = Gravity.CENTER
            setPadding(0, px(14f), 0, px(6f))
            setOnClickListener { sheet.dismiss() }
        }, LinearLayout.LayoutParams(-1, -2))

        val watcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) { render() }
        }
        login.addTextChangedListener(watcher)
        password.addTextChangedListener(watcher)
        choose(AccountCard.NAME)

        sheet.setContentView(NestedScrollView(activity).apply { addView(root) })
        if (activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
            sheet.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        sheet.behavior.skipCollapsed = true
        sheet.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        sheet.setOnDismissListener {
            password.text.clear()
            keyData?.fill(0)
            keyData = null
        }
        FlowGlass.show(sheet)
        login.requestFocus()
    }

    private fun head(): View {
        val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        row.addView(ImageView(activity).apply {
            setImageResource(R.drawable.ic_key)
            setColorFilter(mark)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor((mark and 0x00FFFFFF) or 0x26000000)
            }
            setPadding(px(11f), px(11f), px(11f), px(11f))
        }, LinearLayout.LayoutParams(px(46f), px(46f)).apply { marginEnd = px(14f) })
        row.addView(LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(activity).apply {
                text = str(R.string.acct_title)
                textSize = 19f
                setTextColor(tc.text)
                typeface = Typeface.DEFAULT_BOLD
            })
            addView(TextView(activity).apply {
                text = str(R.string.acct_desc)
                textSize = 13f
                setTextColor(tc.text2)
                setPadding(0, px(2f), 0, 0)
            })
        }, LinearLayout.LayoutParams(0, -2, 1f))
        return row
    }

    private fun kindGrid(): View {
        val columns = if (activity.resources.configuration.screenWidthDp >= 560) 4 else 2
        val grid = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        for (part in AccountCard.KINDS.chunked(columns)) {
            val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
            for (k in part) {
                val chip = pill(str(Accounts.kindLabel(k))) { choose(k) }
                kinds[k] = chip
                row.addView(chip, LinearLayout.LayoutParams(0, -2, 1f).apply {
                    if (row.childCount > 0) marginStart = px(8f)
                    bottomMargin = px(8f)
                })
            }
            grid.addView(row, LinearLayout.LayoutParams(-1, -2))
        }
        return grid
    }

    private fun tabs(): View {
        tabPassword = pill(str(R.string.acct_password)) { byKey = false; render() }
        tabKey = pill(str(R.string.acct_key)) { byKey = true; render() }
        return LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            background = ThemeUi.rounded(activity, ThemeUi.inset(activity), 16f)
            setPadding(px(4f), px(4f), px(4f), px(4f))
            addView(tabPassword, LinearLayout.LayoutParams(0, -2, 1f))
            addView(tabKey, LinearLayout.LayoutParams(0, -2, 1f))
        }
    }

    private fun keyRow(): View {
        keyTitle = TextView(activity).apply {
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
        }
        keySize = TextView(activity).apply { textSize = 12.5f; setTextColor(tc.text2) }
        keyRemove = icon(R.drawable.ic_close, tc.text2, 42f, 11f).apply {
            contentDescription = str(R.string.acct_key_remove)
            setOnClickListener {
                keyData?.fill(0)
                keyData = null
                keyName = ""
                keyError = 0
                render()
            }
        }
        keyCard = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = px(64f)
            background = plate(false)
            setPadding(px(16f), px(8f), px(8f), px(8f))
            isFocusable = true
            setOnClickListener { pick() }
            addView(ImageView(activity).apply {
                setImageResource(R.drawable.ic_document)
                setColorFilter(mark)
            }, LinearLayout.LayoutParams(px(24f), px(24f)).apply { marginEnd = px(14f) })
            addView(LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                addView(keyTitle)
                addView(keySize)
            }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(keyRemove)
        }
        return keyCard
    }

    private fun pill(label: String, onClick: () -> Unit) = TextView(activity).apply {
        text = label
        textSize = 13.5f
        gravity = Gravity.CENTER
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        setPadding(px(8f), px(11f), px(8f), px(11f))
        setOnClickListener { onClick() }
    }

    private fun paintPill(v: TextView, on: Boolean, idle: Boolean) {
        if (painted.put(v, on) == on) return
        v.isSelected = on
        v.background = when {
            on -> ThemeUi.rounded(activity, tc.accent, 13f)
            idle -> ThemeUi.rounded(activity, ThemeUi.inset(activity), 13f)
            else -> null
        }
        v.setTextColor(if (on) Color.WHITE else tc.text)
        v.requestLayout()
    }

    private fun icon(res: Int, color: Int, size: Float, pad: Float) = ImageView(activity).apply {
        setImageResource(res)
        setColorFilter(color)
        setPadding(px(pad), px(pad), px(pad), px(pad))
        isFocusable = true
        layoutParams = LinearLayout.LayoutParams(px(size), px(size))
    }

    private fun caption(label: String) = TextView(activity).apply { text = label; textSize = 12f; setTextColor(mark) }

    private fun input(action: Int, limit: Int): EditText = object : EditText(activity) {
        override fun getAutofillType(): Int = View.AUTOFILL_TYPE_NONE
    }.apply {
        textSize = 16f
        setTextColor(tc.text)
        isSingleLine = true
        background = null
        setPadding(0, px(4f), 0, px(4f))
        filters = arrayOf(InputFilter.LengthFilter(limit))
        imeOptions = action or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
    }

    private fun plate(focused: Boolean) = GradientDrawable().apply {
        cornerRadius = 16 * d
        setColor(ThemeUi.card(activity))
        setStroke(px(1.5f), if (focused) mark else 0)
    }

    private fun card(label: TextView, field: EditText, end: View? = null): View {
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = plate(false)
            setPadding(px(16f), px(8f), px(if (end == null) 16f else 8f), px(6f))
        }
        row.addView(LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(label)
            addView(field, LinearLayout.LayoutParams(-1, -2))
        }, LinearLayout.LayoutParams(0, -2, 1f))
        if (end != null) row.addView(end)
        row.setOnClickListener {
            field.requestFocus()
            activity.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                ?.showSoftInput(field, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
        }
        field.setOnFocusChangeListener { _, has ->
            row.background = plate(has)
            row.requestLayout()
        }
        return row
    }

    private fun choose(value: String) {
        kind = value
        val at = login.selectionEnd.coerceAtLeast(0)
        login.inputType = when (value) {
            AccountCard.EMAIL -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
            AccountCard.PHONE -> InputType.TYPE_CLASS_PHONE
            else -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        login.setSelection(at.coerceAtMost(login.length()))
        render()
    }

    private fun render() {
        for ((k, v) in kinds) paintPill(v, k == kind, idle = true)
        paintPill(tabPassword, !byKey, idle = false)
        paintPill(tabKey, byKey, idle = false)
        loginLabel.setText(Accounts.kindLabel(kind))
        login.contentDescription = loginLabel.text
        password.contentDescription = str(R.string.acct_password)
        passwordCard.visibility = if (byKey) View.GONE else View.VISIBLE
        keyCard.visibility = if (byKey) View.VISIBLE else View.GONE
        keyHint.visibility = if (byKey) View.VISIBLE else View.GONE
        val data = keyData
        keyTitle.text = if (data == null) str(R.string.acct_key_choose) else keyName
        keyTitle.setTextColor(if (data == null) mark else tc.text)
        keySize.visibility = if (data == null) View.GONE else View.VISIBLE
        keySize.text = data?.let { MediaManager.formatSize(it.size.toLong()) }.orEmpty()
        keyRemove.visibility = if (data == null) View.GONE else View.VISIBLE
        val hint = if (keyError != 0) keyError else R.string.acct_key_hint
        if (keyHint.tag != hint) {
            keyHint.tag = hint
            keyHint.setText(hint)
            keyHint.setTextColor(if (keyError != 0) 0xFFE5484D.toInt() else tc.text2)
            keyHint.requestLayout()
        }
        val ready = login.text.isNotBlank() && if (byKey) data != null else password.text.isNotEmpty()
        sendButton.isEnabled = ready
        sendButton.alpha = if (ready) 1f else 0.45f
        sheet.setCanceledOnTouchOutside(login.text.isEmpty() && password.text.isEmpty() && data == null)
    }

    private fun finish() {
        val name = login.text.toString()
        val card = (if (byKey) keyData?.let { AccountCard.withFile(kind, name, keyName, it) }
            else AccountCard(kind, name, password.text.toString()).clean()?.takeIf { it.password.isNotEmpty() })
            ?.takeIf { it.login.isNotEmpty() } ?: return
        if (send(card)) sheet.dismiss()
    }

    companion object {
        fun show(activity: Activity, pick: () -> Unit, send: (AccountCard) -> Boolean): AccountForm =
            AccountForm(activity, pick, send).also { it.show() }
    }
}
