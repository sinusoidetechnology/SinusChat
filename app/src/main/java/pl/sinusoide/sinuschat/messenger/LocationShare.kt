package pl.sinusoide.sinuschat.messenger

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.core.content.ContextCompat
import pl.sinusoide.sinuschat.R
import pl.sinusoide.sinuschat.link.GeoPoint
import java.io.ByteArrayOutputStream

object LocationShare {

    fun send(ctx: Context, target: AttachmentSender.Target, point: GeoPoint, id: String? = null) {
        val map = mapBytes(ctx)
        val reserved = AttachmentSender.reserve(ctx, target, AttachmentSender.LOCATION_PENDING, map, id)
        AttachmentSender.complete(ctx, target, reserved, point.fileName, map)
    }

    fun mapBytes(ctx: Context): ByteArray {
        val dp = ctx.resources.displayMetrics.density
        val width = (300 * dp).toInt()
        val height = (180 * dp).toInt()
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        canvas.drawColor(Color.parseColor("#D6E4FF"))

        paint.color = Color.parseColor("#F0F5FF")
        paint.strokeWidth = 4 * dp
        val step = (40 * dp).toInt()
        for (i in 0..width step step) canvas.drawLine(i.toFloat(), 0f, i.toFloat(), height.toFloat(), paint)
        for (i in 0..height step step) canvas.drawLine(0f, i.toFloat(), width.toFloat(), i.toFloat(), paint)

        paint.style = Paint.Style.FILL
        val random = java.util.Random(42)
        for (i in 0..12) {
            paint.color = if (random.nextBoolean()) Color.parseColor("#ADC9FF")
                          else Color.parseColor("#94B8FF")
            val w = (20 + random.nextInt(40)) * dp
            val h = (20 + random.nextInt(40)) * dp
            val l = random.nextInt(width).toFloat()
            val t = random.nextInt(height).toFloat()
            canvas.drawRect(l, t, l + w, t + h, paint)
        }

        paint.color = Color.parseColor("#330044CC")
        canvas.drawCircle(width / 2f, height / 2f + (15 * dp), 6 * dp, paint)

        val icon = ContextCompat.getDrawable(ctx, R.drawable.ic_location)?.mutate()
        icon?.setTint(Color.parseColor("#0055FF"))
        if (icon != null) {
            val size = (56 * dp).toInt()
            val left = (width - size) / 2
            val top = (height - size) / 2 - (10 * dp).toInt()
            icon.setBounds(left, top, left + size, top + size)
            icon.draw(canvas)
        }

        val stream = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
        bitmap.recycle()
        return stream.toByteArray()
    }
}
