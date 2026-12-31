package pl.sinusoide.sinuschat.ui

import android.content.Context
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import pl.sinusoide.sinuschat.util.PeekShot
import kotlin.math.max
import kotlin.math.min

class PeekPhotoView(context: Context, private val shot: PeekShot, frameColor: Int) : View(context) {

    private val density = resources.displayMetrics.density
    private val shader = BitmapShader(shot.bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
    private val picture = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { shader = this@PeekPhotoView.shader }
    private val shade = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 6 * density; color = 0x66000000 }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3 * density; color = frameColor }
    private val area = RectF()
    private val frame = RectF()

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val room = MeasureSpec.getSize(widthSpec)
        val screen = resources.displayMetrics
        val maxHeight = screen.heightPixels * if (screen.widthPixels > screen.heightPixels) 0.55f else 0.37f
        val scale = min(room.toFloat() / shot.bitmap.width, maxHeight / shot.bitmap.height)
        setMeasuredDimension((shot.bitmap.width * scale).toInt(), (shot.bitmap.height * scale).toInt())
    }

    override fun onSizeChanged(w: Int, h: Int, oldW: Int, oldH: Int) {
        area.set(0f, 0f, w.toFloat(), h.toFloat())
        shader.setLocalMatrix(Matrix().apply { setScale(w.toFloat() / shot.bitmap.width, h.toFloat() / shot.bitmap.height) })
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawRoundRect(area, 20 * density, 20 * density, picture)
        val edge = 4 * density
        for (mark in shot.suspects) {
            val half = max(max(mark.width * area.width(), mark.height * area.height()) * 0.72f, 18 * density)
            val x = (mark.left + mark.right) / 2 * area.width()
            val y = (mark.top + mark.bottom) / 2 * area.height()
            frame.set(max(x - half, edge), max(y - half, edge), min(x + half, area.right - edge), min(y + half, area.bottom - edge))
            canvas.drawRoundRect(frame, 14 * density, 14 * density, shade)
            canvas.drawRoundRect(frame, 14 * density, 14 * density, line)
        }
    }
}
