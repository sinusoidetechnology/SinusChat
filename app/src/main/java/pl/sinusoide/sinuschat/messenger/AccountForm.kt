package pl.sinusoide.sinuschat.messenger

import android.app.Activity
import android.graphics.BitmapFactory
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
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.widget.NestedScrollView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.google.android.material.bottomsheet.BottomSheetBehavior
import pl.sinusoide.sinuschat.R
import pl.sinusoide.sinuschat.link.AccountCard
import pl.sinusoide.sinuschat.link.SiteLink
import pl.sinusoide.sinuschat.ui.FlowGlass
import pl.sinusoide.sinuschat.ui.PaperSheetDialog
import pl.sinusoide.sinuschat.ui.SineProgressRing
import pl.sinusoide.sinuschat.ui.ThemeColors
import pl.sinusoide.sinuschat.ui.ThemeUi
import pl.sinusoide.sinuschat.util.AppExecutor
import pl.sinusoide.sinuschat.util.LinkPreviewHelper
import pl.sinusoide.sinuschat.util.MediaManager
import pl.sinusoide.sinuschat.util.SitePictures
import java.io.ByteArrayOutputStream
import java.io.InputStream

class AccountForm private constructor(
    private val activity: Activity,
    private val pick: () -> Unit,
    private val pickImage: () -> Unit,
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

    private enum class IconState { OFFER, LOADING, DONE, FAILED, OWN }

    private var iconState = IconState.OFFER
    private var iconFor = ""
    private var iconData: ByteArray? = null
    private var iconPainted: Any? = null
    private var ownBad = false

    private val kinds = LinkedHashMap<String, TextView>()
    private val painted = HashMap<TextView, Boolean>()
    private lateinit var loginLabel: TextView
    private lateinit var login: EditText
    private lateinit var password: EditText
    private lateinit var title: EditText
    private lateinit var site: EditText
    private lateinit var siteHint: TextView
    private lateinit var iconCard: LinearLayout
    private lateinit var iconImage: ImageView
    private lateinit var iconRing: SineProgressRing
    private lateinit var iconTitle: TextView
    private lateinit var iconNote: TextView
    private lateinit var iconRemove: ImageView
    private lateinit var ownCard: LinearLayout
    private lateinit var ownNote: TextView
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

    fun onImage(uri: Uri) {
        val app = activity.applicationContext
        AppExecutor.io {
            val target = Glide.with(app).asBitmap().load(uri).skipMemoryCache(true).diskCacheStrategy(DiskCacheStrategy.NONE)
                .centerCrop().submit(SitePictures.OWN_SIDE, SitePictures.OWN_SIDE)
            val data = runCatching { SitePictures.own(target.get()) }.getOrNull()
            Glide.with(app).clear(target)
            AppExecutor.main {
                if (!sheet.isShowing) return@main
                ownBad = data == null
                if (data != null) {
                    iconData = data
                    iconState = IconState.OWN
                }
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

        title = input(EditorInfo.IME_ACTION_NEXT, AccountCard.MAX_TITLE).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            contentDescription = str(R.string.acct_label)
        }
        root.addView(card(caption(activity.getString(R.string.acct_optional, str(R.string.acct_label))), title),
            LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(10f) })
        site = input(EditorInfo.IME_ACTION_NEXT, SiteLink.MAX).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            contentDescription = str(R.string.acct_site)
        }
        root.addView(card(caption(activity.getString(R.string.acct_optional, str(R.string.acct_site))), site), LinearLayout.LayoutParams(-1, -2))
        siteHint = TextView(activity).apply {
            setText(R.string.acct_site_bad)
            textSize = 12.5f
            setTextColor(tc.text2)
            setPadding(px(4f), px(8f), px(4f), 0)
            visibility = View.GONE
        }
        root.addView(siteHint, LinearLayout.LayoutParams(-1, -2))
        root.addView(iconRow(), LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(8f) })
        root.addView(ownRow(), LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(8f) })
        root.addView(View(activity), LinearLayout.LayoutParams(-1, px(14f)))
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
        title.addTextChangedListener(watcher)
        site.addTextChangedListener(watcher)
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

    private fun link(): String? = SiteLink.normalize(site.text.toString())

    private fun iconRow(): View {
        iconImage = ImageView(activity).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.TRANSPARENT) }
        }
        iconRing = SineProgressRing(activity).apply {
            color = mark
            disc = 0
            showCancel = false
            isClickable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            progress = { null }
        }
        iconTitle = TextView(activity).apply {
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
        }
        iconNote = TextView(activity).apply { textSize = 12.5f; setTextColor(tc.text2) }
        iconRemove = icon(R.drawable.ic_close, tc.text2, 42f, 11f).apply {
            contentDescription = str(R.string.acct_icon_remove)
            setOnClickListener {
                iconData = null
                iconState = IconState.OFFER
                ownBad = false
                render()
            }
        }
        iconCard = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = px(64f)
            background = plate(false)
            setPadding(px(14f), px(8f), px(8f), px(8f))
            visibility = View.GONE
            isFocusable = true
            addView(FrameLayout(activity).apply {
                addView(iconImage, FrameLayout.LayoutParams(px(34f), px(34f), Gravity.CENTER))
                addView(iconRing, FrameLayout.LayoutParams(-1, -1))
            }, LinearLayout.LayoutParams(px(34f), px(34f)).apply { marginEnd = px(12f) })
            addView(LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                addView(iconTitle)
                addView(iconNote)
            }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(iconRemove)
        }
        return iconCard
    }

    private fun ownRow(): View {
        ownNote = TextView(activity).apply { textSize = 12.5f; setTextColor(tc.text2) }
        ownCard = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = px(64f)
            background = plate(false)
            setPadding(px(14f), px(8f), px(14f), px(8f))
            isFocusable = true
            setOnClickListener { pickImage() }
            addView(ImageView(activity).apply {
                setImageResource(R.drawable.ic_image)
                setColorFilter(mark)
                setPadding(px(4f), px(4f), px(4f), px(4f))
            }, LinearLayout.LayoutParams(px(34f), px(34f)).apply { marginEnd = px(12f) })
            addView(LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(activity).apply {
                    text = str(R.string.acct_image_pick)
                    textSize = 15f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(mark)
                })
                addView(ownNote)
            }, LinearLayout.LayoutParams(0, -2, 1f))
        }
        return ownCard
    }

    private fun fetchIcon() {
        val url = link() ?: return
        if (iconState != IconState.OFFER && iconState != IconState.FAILED) return
        LinkPreviewHelper.askAndFetchIcon(activity, url, onStart = {
            iconFor = url
            iconState = IconState.LOADING
            ownBad = false
            render()
        }) { data ->
            if (!sheet.isShowing || iconFor != url || iconState != IconState.LOADING) return@askAndFetchIcon
            iconData = data
            iconState = if (data != null) IconState.DONE else IconState.FAILED
            render()
        }
    }

    private fun renderSite() {
        val url = link()
        val own = iconState == IconState.OWN
        if (own) Unit
        else if (url == null || SiteLink.host(url) != SiteLink.host(iconFor)) {
            iconData = null
            iconState = IconState.OFFER
        } else iconFor = url
        siteHint.visibility = if (url == null && site.text.isNotBlank()) View.VISIBLE else View.GONE
        val offered = own || url != null && LinkPreviewHelper.isPreviewable(url)
        ownCard.visibility = if (own || iconState == IconState.DONE) View.GONE else View.VISIBLE
        ownNote.setText(if (ownBad) R.string.acct_image_bad else R.string.acct_image_note)
        ownNote.setTextColor(if (ownBad) 0xFFE5484D.toInt() else tc.text2)
        if (offered && iconCard.visibility != View.VISIBLE) {
            iconCard.alpha = 0f
            iconCard.animate().alpha(1f).setDuration(180).start()
        }
        iconCard.visibility = if (offered) View.VISIBLE else View.GONE
        if (!offered) return
        val host = if (own || url == null) "" else SiteLink.host(url)
        val now = Triple(iconState, host, iconData)
        if (iconPainted == now) return
        iconPainted = now
        val data = iconData
        val inset = if (own) 0 else px(4f)
        iconImage.setPadding(inset, inset, inset, inset)
        iconImage.clipToOutline = own
        iconRing.visibility = if (iconState == IconState.LOADING) View.VISIBLE else View.GONE
        iconImage.visibility = if (iconState == IconState.LOADING) View.GONE else View.VISIBLE
        if (data != null) {
            iconImage.clearColorFilter()
            iconImage.setImageBitmap(BitmapFactory.decodeByteArray(data, 0, data.size))
        } else {
            iconImage.setImageResource(R.drawable.ic_language)
            iconImage.setColorFilter(mark)
        }
        iconTitle.setText(when (iconState) {
            IconState.OFFER -> R.string.acct_icon_get
            IconState.LOADING -> R.string.acct_icon_loading
            IconState.DONE -> R.string.acct_icon_done
            IconState.FAILED -> R.string.acct_icon_failed
            IconState.OWN -> R.string.acct_image_done
        })
        iconTitle.setTextColor(if (iconState == IconState.OFFER) mark else tc.text)
        iconNote.text = when (iconState) {
            IconState.OFFER -> str(R.string.acct_icon_note)
            IconState.FAILED -> str(R.string.link_preview_retry)
            else -> host
        }
        iconNote.visibility = if (own) View.GONE else View.VISIBLE
        iconRemove.contentDescription = str(if (own) R.string.acct_image_remove else R.string.acct_icon_remove)
        iconRemove.visibility = if (own || iconState == IconState.DONE) View.VISIBLE else View.GONE
        if (iconState == IconState.OFFER || iconState == IconState.FAILED) iconCard.setOnClickListener { fetchIcon() }
        else {
            iconCard.setOnClickListener(null)
            iconCard.isClickable = false
        }
        iconCard.requestLayout()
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
        renderSite()
        val ready = login.text.isNotBlank() && (site.text.isBlank() || link() != null) &&
            if (byKey) data != null else password.text.isNotEmpty()
        sendButton.isEnabled = ready
        sendButton.alpha = if (ready) 1f else 0.45f
        sheet.setCanceledOnTouchOutside(login.text.isEmpty() && password.text.isEmpty() && data == null &&
            title.text.isEmpty() && site.text.isEmpty() && iconData == null)
    }

    private fun finish() {
        val name = login.text.toString()
        val card = (if (byKey) keyData?.let { AccountCard.withFile(kind, name, keyName, it) }
            else AccountCard(kind, name, password.text.toString()).clean()?.takeIf { it.password.isNotEmpty() })
            ?.takeIf { it.login.isNotEmpty() }
            ?.withSite(title.text.toString(), site.text.toString(), iconData) ?: return
        if (send(card)) sheet.dismiss()
    }

    companion object {
        fun show(activity: Activity, pick: () -> Unit, pickImage: () -> Unit, send: (AccountCard) -> Boolean): AccountForm =
            AccountForm(activity, pick, pickImage, send).also { it.show() }
    }
}
