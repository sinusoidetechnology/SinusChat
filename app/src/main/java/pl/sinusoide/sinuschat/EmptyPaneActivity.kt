package pl.sinusoide.sinuschat

import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import pl.sinusoide.sinuschat.ui.TwoPane

class EmptyPaneActivity : AppCompatActivity(), TwoPane.RootPane {

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(pl.sinusoide.sinuschat.util.LocaleManager.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val d = resources.displayMetrics.density
        val tv = TypedValue()
        theme.resolveAttribute(android.R.attr.textColorPrimary, tv, true)
        val color = if (tv.resourceId != 0) getColor(tv.resourceId) else tv.data
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        box.addView(ImageView(this).apply {
            setImageResource(R.mipmap.ic_launcher)
            alpha = 0.85f
        }, LinearLayout.LayoutParams((72 * d).toInt(), (72 * d).toInt()))
        box.addView(TextView(this).apply {
            text = getString(R.string.two_pane_empty)
            textSize = 16f
            setTextColor(color)
            alpha = 0.8f
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = (16 * d).toInt()
        })
        setContentView(box)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { moveTaskToBack(true) }
        })
    }
}
