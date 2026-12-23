package pl.sinusoide.sinuschat.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.drawable.Drawable
import androidx.core.content.ContextCompat
import pl.sinusoide.sinuschat.R
import kotlin.math.min

class SendingDrawable(
    context: Context,
    private val color: Int,
    private val active: () -> Boolean
) : Drawable() {

    private val density = context.resources.displayMetrics.density
    private val arc = SineArc(density)
    private val clock = ContextCompat.getDrawable(context, R.drawable.ic_clock)?.mutate()?.apply {
        colorFilter = PorterDuffColorFilter(color, PorterDuff.Mode.SRC_IN)
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return
        if (!ValueAnimator.areAnimatorsEnabled() || !active()) {
            clock?.bounds = b
            clock?.draw(canvas)
            return
        }
        val size = min(b.width(), b.height()) - 2f * density
        arc.draw(canvas, b.exactCenterX(), b.exactCenterY(), size, color, (System.nanoTime() - EPOCH) / 1e9f, null)
        invalidateSelf()
    }

    override fun getIntrinsicWidth() = (24 * density).toInt()
    override fun getIntrinsicHeight() = (24 * density).toInt()
    override fun setAlpha(alpha: Int) = Unit
    override fun setColorFilter(filter: ColorFilter?) = Unit

    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT

    companion object {
        private val EPOCH = System.nanoTime()
    }
}
