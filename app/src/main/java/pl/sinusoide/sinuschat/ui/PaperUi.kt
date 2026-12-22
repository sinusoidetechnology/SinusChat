package pl.sinusoide.sinuschat.ui

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.Build
import android.view.View
import android.view.ViewTreeObserver
import android.widget.PopupWindow
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import pl.sinusoide.sinuschat.R
import pl.sinusoide.sinuschat.util.ThemeManager
import kotlin.math.roundToInt
import kotlin.random.Random

object PaperUi {

    const val INK = 0xFF141414.toInt()
    const val SHEET = 0xFFF6F5F0.toInt()
    const val LINE = 0xFF2B2B2B.toInt()
    const val HAIR = 0xFFC9C9C9.toInt()

    private val white = floatArrayOf(Color.red(SHEET) / 255f, Color.green(SHEET) / 255f, Color.blue(SHEET) / 255f)

    private val print: ColorFilter = ColorMatrixColorFilter(ColorMatrix(FloatArray(20).apply {
        for (row in 0..2) {
            this[row * 5] = 0.30f * white[row]
            this[row * 5 + 1] = 0.50f * white[row]
            this[row * 5 + 2] = 0.20f * white[row]
        }
        this[18] = 1f
    }))

    private val sheen: ColorFilter = ColorMatrixColorFilter(ColorMatrix(FloatArray(20).apply {
        for (row in 0..2) this[row * 6] = white[row]
        this[18] = 1f
    }))

    private fun ink(v: View) = Paint().apply { colorFilter = if (v.getTag(R.id.paper_colour) == true) sheen else print }

    fun keepColour(v: View) {
        if (!active(v.context)) return
        fun mark(on: Boolean) {
            val root = v.rootView
            for (t in listOfNotNull(root, root.findViewById(android.R.id.content))) {
                t.setTag(R.id.paper_colour, if (on) true else null)
                if (t.getTag(R.id.paper_print) == true) t.setLayerPaint(ink(t))
            }
        }
        v.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = mark(true)
            override fun onViewDetachedFromWindow(v: View) = mark(false)
        })
        if (v.isAttachedToWindow) mark(true)
    }

    fun active(ctx: Context): Boolean = ThemeManager.isPaper(ctx)

    fun install(activity: Activity) {
        val decor = activity.window?.peekDecorView() ?: return
        val content = decor.findViewById<View>(android.R.id.content)
        if (!active(activity)) {
            strip(decor)
            content?.let { strip(it) }
            return
        }
        if (CircleReveal.covers(decor)) {
            strip(decor)
            content?.let { dress(it, true) { TwoPane.isList(activity) } }
        } else {
            content?.let { strip(it) }
            dress(decor, true) { TwoPane.isList(activity) }
        }
        watch(activity.applicationContext, decor)
    }

    fun dialog(dialog: Dialog) {
        if (!active(dialog.context)) return
        dialog.window?.decorView?.let { dress(it, false) }
    }

    fun popup(popup: PopupWindow) {
        val view = popup.contentView ?: return
        if (active(view.context)) dress(view.rootView, false)
    }

    private fun dress(v: View, grain: Boolean, divided: () -> Boolean = { false }) {
        if (v.getTag(R.id.paper_print) == true) return
        v.setTag(R.id.paper_print, true)
        v.setLayerType(View.LAYER_TYPE_HARDWARE, ink(v))
        if (grain) v.foreground = PaperGrainDrawable(v.resources.displayMetrics.density, divided)
        PaperShape.attach(v.rootView)
    }

    private fun strip(v: View) {
        if (v.getTag(R.id.paper_print) != true) return
        v.setTag(R.id.paper_print, null)
        v.setLayerType(View.LAYER_TYPE_NONE, null)
        if (v.foreground is PaperGrainDrawable) v.foreground = null
    }

    private fun watch(app: Context, decor: View) {
        if (Build.VERSION.SDK_INT < 29 || decor.getTag(R.id.paper_watch) != null) return
        val listener = ViewTreeObserver.OnWindowFocusChangeListener { focused ->
            if (!focused && active(app)) sweep()
        }
        decor.setTag(R.id.paper_watch, listener)
        decor.viewTreeObserver.addOnWindowFocusChangeListener(listener)
    }

    @android.annotation.TargetApi(29)
    private fun sweep() {
        for (root in android.view.inspector.WindowInspector.getGlobalWindowViews()) {
            if (root.findViewById<View>(android.R.id.content)?.getTag(R.id.paper_print) == true) continue
            if (root.getTag(R.id.paper_print) != true) dress(root, false)
        }
    }
}

class PaperSheetDialog(context: Context, theme: Int) : BottomSheetDialog(context, theme) {
    override fun show() {
        super.show()
        PaperUi.dialog(this)
    }
}

class PaperAlertBuilder(context: Context, theme: Int) : MaterialAlertDialogBuilder(context, theme) {
    override fun show(): androidx.appcompat.app.AlertDialog = super.show().also { PaperUi.dialog(it) }
}

class PaperPlainBuilder(context: Context, theme: Int) : androidx.appcompat.app.AlertDialog.Builder(context, theme) {
    override fun show(): androidx.appcompat.app.AlertDialog = super.show().also { PaperUi.dialog(it) }
}

class PaperGrainDrawable(private val density: Float, private val divided: () -> Boolean = { false }) : Drawable() {
    private val paint = Paint().apply {
        shader = BitmapShader(tile(density), Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
    }
    private val line = Paint().apply { color = PaperUi.LINE }
    private val refresh = Runnable { invalidateSelf() }

    override fun draw(canvas: Canvas) {
        canvas.drawRect(bounds, paint)
        if (!divided()) return
        val w = density.roundToInt().coerceAtLeast(1)
        canvas.drawRect((bounds.right - w).toFloat(), bounds.top.toFloat(), bounds.right.toFloat(), bounds.bottom.toFloat(), line)
    }

    override fun onBoundsChange(bounds: Rect) {
        val view = callback as? View ?: return
        view.removeCallbacks(refresh)
        view.postDelayed(refresh, 300L)
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    companion object {
        private const val SIZE = 256
        private var cached: Bitmap? = null

        private fun tile(density: Float): Bitmap {
            cached?.let { return it }
            val rnd = Random(2009)
            val coarse = field(rnd, 32)
            val soft = field(rnd, 8)
            val px = IntArray(SIZE * SIZE)
            for (y in 0 until SIZE) for (x in 0 until SIZE) {
                val fine = rnd.nextFloat() - 0.5f
                val cloud = sample(coarse, 32, x, y) - 0.5f
                val wide = sample(soft, 8, x, y) - 0.5f
                val v = fine * 0.55f + cloud * 0.35f + wide * 0.25f
                val a = (kotlin.math.abs(v) * 30f).toInt().coerceIn(0, 22)
                px[y * SIZE + x] = if (v < 0) a shl 24 else (a shl 24) or 0x00FFFFFF
            }
            return Bitmap.createBitmap(px, SIZE, SIZE, Bitmap.Config.ARGB_8888).also {
                it.density = Bitmap.DENSITY_NONE
                cached = it
            }
        }

        private fun field(rnd: Random, n: Int) = FloatArray(n * n) { rnd.nextFloat() }

        private fun sample(f: FloatArray, n: Int, x: Int, y: Int): Float {
            val fx = x * n / SIZE.toFloat()
            val fy = y * n / SIZE.toFloat()
            val x0 = fx.toInt(); val y0 = fy.toInt()
            val tx = fx - x0; val ty = fy - y0
            fun at(i: Int, j: Int) = f[(j % n) * n + i % n]
            val a = at(x0, y0) + (at(x0 + 1, y0) - at(x0, y0)) * tx
            val b = at(x0, y0 + 1) + (at(x0 + 1, y0 + 1) - at(x0, y0 + 1)) * tx
            return a + (b - a) * ty
        }
    }
}
