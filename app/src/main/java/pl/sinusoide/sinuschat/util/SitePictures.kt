package pl.sinusoide.sinuschat.util

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import pl.sinusoide.sinuschat.link.AccountCard
import pl.sinusoide.sinuschat.link.SitePreview
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

object SitePictures {

    private const val SOURCE_SIDE = 8192
    private const val PHOTO_SIDE = 480
    const val OWN_SIDE = 128

    fun icon(bytes: ByteArray?): ByteArray? {
        for (side in intArrayOf(64, 48, 32)) {
            val out = draw(bytes, side) { bmp ->
                val square = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
                val scale = side.toFloat() / max(bmp.width, bmp.height)
                val w = (bmp.width * scale).roundToInt().coerceAtLeast(1)
                val h = (bmp.height * scale).roundToInt().coerceAtLeast(1)
                val left = (side - w) / 2
                val top = (side - h) / 2
                Canvas(square).drawBitmap(bmp, null, Rect(left, top, left + w, top + h), Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
                pack(square, Bitmap.CompressFormat.PNG, 100)
            } ?: return null
            if (out.size <= AccountCard.MAX_ICON) return out
        }
        return null
    }

    fun photo(bytes: ByteArray?): ByteArray? = draw(bytes, PHOTO_SIDE) { bmp ->
        val scale = (PHOTO_SIDE.toFloat() / max(bmp.width, bmp.height)).coerceAtMost(1f)
        val w = (bmp.width * scale).roundToInt().coerceAtLeast(1)
        val h = (bmp.height * scale).roundToInt().coerceAtLeast(1)
        val flat = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        Canvas(flat).apply {
            drawColor(Color.WHITE)
            drawBitmap(bmp, null, Rect(0, 0, w, h), Paint(Paint.FILTER_BITMAP_FLAG))
        }
        try {
            listOf(80, 65, 50, 35, 20).firstNotNullOfOrNull { q ->
                ByteArrayOutputStream().also { flat.compress(Bitmap.CompressFormat.JPEG, q, it) }.toByteArray()
                    .takeIf { it.size <= SitePreview.MAX_IMAGE }
            }
        } finally {
            flat.recycle()
        }
    }

    fun own(bmp: Bitmap): ByteArray? {
        val flat = Bitmap.createBitmap(OWN_SIDE, OWN_SIDE, Bitmap.Config.ARGB_8888)
        return try {
            val side = min(bmp.width, bmp.height)
            val left = (bmp.width - side) / 2
            val top = (bmp.height - side) / 2
            Canvas(flat).apply {
                drawColor(Color.WHITE)
                drawBitmap(bmp, Rect(left, top, left + side, top + side), Rect(0, 0, OWN_SIDE, OWN_SIDE), Paint(Paint.FILTER_BITMAP_FLAG))
            }
            listOf(90, 75, 60, 40, 20).firstNotNullOfOrNull { q ->
                ByteArrayOutputStream().also { flat.compress(Bitmap.CompressFormat.JPEG, q, it) }.toByteArray()
                    .takeIf { it.size <= AccountCard.MAX_ICON }
            }
        } finally {
            flat.recycle()
        }
    }

    private fun pack(bmp: Bitmap, format: Bitmap.CompressFormat, quality: Int): ByteArray = try {
        ByteArrayOutputStream().also { bmp.compress(format, quality, it) }.toByteArray()
    } finally {
        bmp.recycle()
    }

    private fun draw(bytes: ByteArray?, side: Int, work: (Bitmap) -> ByteArray?): ByteArray? {
        bytes ?: return null
        return try {
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
            if (o.outWidth !in 1..SOURCE_SIDE || o.outHeight !in 1..SOURCE_SIDE) return null
            var sample = 1
            while (max(o.outWidth, o.outHeight) / (sample * 2) >= side) sample *= 2
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
            try { work(bmp) } finally { bmp.recycle() }
        } catch (_: Throwable) {
            null
        }
    }
}
