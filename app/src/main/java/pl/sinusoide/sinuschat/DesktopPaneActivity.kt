package pl.sinusoide.sinuschat

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.Fragment

open class DesktopPaneActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_PANE = "pane"
        const val PANE_CALLS = "calls"
        const val PANE_SINIA = "sinia"
        const val PANE_SETTINGS = "settings"

        fun open(ctx: Context, pane: String) {
            val cls = if (pane == PANE_SINIA) DesktopPaneActivity::class.java else DesktopFullActivity::class.java
            ctx.startActivity(Intent(ctx, cls).putExtra(EXTRA_PANE, pane))
        }
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(pl.sinusoide.sinuschat.util.LocaleManager.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val box = FrameLayout(this).apply { id = R.id.desktop_pane_container }
        setContentView(box)
        if (savedInstanceState == null) {
            val fragment: Fragment = when (intent.getStringExtra(EXTRA_PANE)) {
                PANE_CALLS -> CallsFragment()
                PANE_SINIA -> SiniaOfflineFragment()
                else -> AboutFragment()
            }
            supportFragmentManager.beginTransaction().replace(R.id.desktop_pane_container, fragment).commitNow()
        }
    }
}

class DesktopFullActivity : DesktopPaneActivity() {

    override fun onPostCreate(savedInstanceState: Bundle?) {
        super.onPostCreate(savedInstanceState)
        val title = getString(if (intent.getStringExtra(EXTRA_PANE) == PANE_CALLS) R.string.calls_title else R.string.settings)
        val box = findViewById<android.view.ViewGroup>(R.id.desktop_pane_container)
        box.post { addBack(box, title) }
    }

    private fun findTitle(v: android.view.View, title: String): android.widget.TextView? {
        if (v is android.widget.TextView && v.text?.toString() == title) return v
        if (v is android.view.ViewGroup) for (i in 0 until v.childCount) findTitle(v.getChildAt(i), title)?.let { return it }
        return null
    }

    private fun addBack(box: android.view.ViewGroup, title: String) {
        val t = findTitle(box, title) ?: return
        val parent = t.parent as? android.widget.LinearLayout ?: return
        val d = resources.displayMetrics.density
        val back = android.widget.ImageView(this).apply {
            setImageResource(R.drawable.ic_back)
            setColorFilter(t.currentTextColor)
            val p = (10 * d).toInt(); setPadding(p, p, p, p)
            background = androidx.core.content.ContextCompat.getDrawable(context, R.drawable.bg_menu_ripple)
            contentDescription = getString(R.string.back)
            tooltipText = contentDescription
            setOnClickListener { onBackPressedDispatcher.onBackPressed() }
        }
        val size = (44 * d).toInt()
        if (parent.orientation == android.widget.LinearLayout.HORIZONTAL) {
            parent.addView(back, parent.indexOfChild(t), android.widget.LinearLayout.LayoutParams(size, size).apply { marginEnd = (6 * d).toInt() })
            parent.setPadding((8 * d).toInt(), parent.paddingTop, parent.paddingRight, parent.paddingBottom)
        } else {
            val idx = parent.indexOfChild(t)
            val lp = t.layoutParams
            parent.removeView(t)
            val row = android.widget.LinearLayout(this).apply {
                orientation = android.widget.LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                addView(back, android.widget.LinearLayout.LayoutParams(size, size).apply { marginEnd = (6 * d).toInt() })
                addView(t, android.widget.LinearLayout.LayoutParams(0, -2, 1f))
            }
            parent.addView(row, idx, lp)
        }
    }
}
