package pl.sinusoide.sinuschat.messenger

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.widget.NestedScrollView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import pl.sinusoide.sinuschat.R
import pl.sinusoide.sinuschat.link.GeoPoint
import pl.sinusoide.sinuschat.ui.FlowGlass
import pl.sinusoide.sinuschat.ui.PaperSheetDialog
import pl.sinusoide.sinuschat.ui.ThemeColors
import pl.sinusoide.sinuschat.ui.ThemeUi

object LocationSheet {

    fun show(activity: Activity, onDevice: () -> Unit, onTyped: (GeoPoint) -> Boolean) {
        val tc = ThemeColors(activity)
        val mark = if (tc.flow) 0xE6FFFFFF.toInt() else tc.accent
        val d = activity.resources.displayMetrics.density
        fun px(v: Float) = (v * d).toInt()
        fun plate(focused: Boolean) = GradientDrawable().apply {
            cornerRadius = 16 * d
            setColor(ThemeUi.card(activity))
            setStroke(px(1.5f), if (focused) mark else 0)
        }
        val sheet = PaperSheetDialog(activity, R.style.Theme_SinusChat_BottomSheet_Input)
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(20f), px(12f), px(20f), px(20f))
        }
        root.addView(View(activity).apply {
            background = GradientDrawable().apply { cornerRadius = 3 * d; setColor(ThemeUi.handle(activity)) }
        }, LinearLayout.LayoutParams(px(36f), px(4f)).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = px(18f) })
        root.addView(TextView(activity).apply {
            setText(R.string.location)
            textSize = 19f
            setTextColor(tc.text)
            typeface = Typeface.DEFAULT_BOLD
        }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(14f) })

        fun option(icon: Int, title: Int, note: Int, onClick: () -> Unit) = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = px(68f)
            background = plate(false)
            setPadding(px(14f), px(10f), px(14f), px(10f))
            isFocusable = true
            setOnClickListener { onClick() }
            addView(ImageView(activity).apply {
                setImageResource(icon)
                setColorFilter(mark)
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor((mark and 0x00FFFFFF) or 0x26000000) }
                setPadding(px(10f), px(10f), px(10f), px(10f))
            }, LinearLayout.LayoutParams(px(42f), px(42f)).apply { marginEnd = px(14f) })
            addView(LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(activity).apply {
                    setText(title)
                    textSize = 15.5f
                    setTextColor(tc.text)
                    typeface = Typeface.DEFAULT_BOLD
                })
                addView(TextView(activity).apply {
                    setText(note)
                    textSize = 12.5f
                    setTextColor(tc.text2)
                })
            }, LinearLayout.LayoutParams(0, -2, 1f))
        }

        val field = EditText(activity).apply {
            textSize = 16f
            setTextColor(tc.text)
            isSingleLine = true
            background = null
            setPadding(0, px(4f), 0, px(4f))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_ACTION_SEND or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            contentDescription = activity.getString(R.string.loc_field)
        }
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = plate(false)
            setPadding(px(16f), px(8f), px(16f), px(6f))
            addView(TextView(activity).apply { setText(R.string.loc_field); textSize = 12f; setTextColor(mark) })
            addView(field, LinearLayout.LayoutParams(-1, -2))
        }
        field.setOnFocusChangeListener { _, has -> box.background = plate(has); box.requestLayout() }
        val hint = TextView(activity).apply {
            textSize = 12.5f
            setPadding(px(4f), px(8f), px(4f), 0)
        }
        val send = TextView(activity).apply {
            setText(R.string.forward_send_cd)
            textSize = 16f
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            background = ThemeUi.rounded(activity, tc.accent, 26f)
            setPadding(0, px(14f), 0, px(14f))
        }
        val form = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            addView(box, LinearLayout.LayoutParams(-1, -2))
            addView(hint, LinearLayout.LayoutParams(-1, -2))
            addView(send, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(16f) })
        }

        fun render() {
            val text = field.text.toString()
            val point = GeoPoint.parse(text)
            hint.text = when {
                point != null -> point.toString()
                text.isBlank() -> activity.getString(R.string.loc_example)
                else -> activity.getString(R.string.loc_bad)
            }
            hint.setTextColor(if (point == null && text.isNotBlank()) 0xFFE5484D.toInt() else tc.text2)
            send.isEnabled = point != null
            send.alpha = if (point != null) 1f else 0.45f
        }

        fun finish() {
            val point = GeoPoint.parse(field.text.toString()) ?: return
            if (onTyped(point)) sheet.dismiss()
        }

        field.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) { render() }
        })
        field.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_SEND) finish()
            action == EditorInfo.IME_ACTION_SEND
        }
        send.setOnClickListener { finish() }
        render()

        val device = option(R.drawable.ic_location, R.string.loc_device, R.string.loc_device_note) {
            sheet.dismiss()
            onDevice()
        }
        lateinit var type: LinearLayout
        type = option(R.drawable.ic_edit, R.string.loc_type, R.string.loc_type_note) {
            device.visibility = View.GONE
            type.visibility = View.GONE
            form.visibility = View.VISIBLE
            form.alpha = 0f
            form.animate().alpha(1f).setDuration(180).start()
            field.requestFocus()
            field.post {
                activity.getSystemService(InputMethodManager::class.java)?.showSoftInput(field, InputMethodManager.SHOW_IMPLICIT)
            }
        }
        root.addView(device, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(10f) })
        root.addView(type, LinearLayout.LayoutParams(-1, -2))
        root.addView(form, LinearLayout.LayoutParams(-1, -2))

        sheet.setContentView(NestedScrollView(activity).apply { addView(root) })
        if (activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
            sheet.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        sheet.behavior.skipCollapsed = true
        sheet.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        FlowGlass.show(sheet)
    }
}
