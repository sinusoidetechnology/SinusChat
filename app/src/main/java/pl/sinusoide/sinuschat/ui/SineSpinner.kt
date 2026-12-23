package pl.sinusoide.sinuschat.ui

import android.content.Context
import android.util.AttributeSet

class SineSpinner @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : SineProgressRing(context, attrs) {

    var value: Float? = null

    init {
        color = ThemeUi.accent(context)
        disc = 0
        showCancel = false
        isClickable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        progress = { value }
    }

    fun set(done: Int, total: Int) {
        value = (done.toFloat() / total.coerceAtLeast(1)).coerceIn(0f, 1f)
        invalidate()
    }
}
