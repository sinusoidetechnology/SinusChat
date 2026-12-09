package pl.sinusoide.sinuschat.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.common.HybridBinarizer

object KeyFileReader {

    private const val MAX_PAGES = 4
    private const val MAX_SIDE = 2400

    class EncryptedPdfException : Exception()

    fun read(ctx: Context, uri: Uri): RecoveryKey? {
        val type = try { ctx.contentResolver.getType(uri) } catch (_: Exception) { null }
        return if (type?.startsWith("image/") == true) fromImage(ctx, uri) else fromPdf(ctx, uri)
    }

    private fun fromPdf(ctx: Context, uri: Uri): RecoveryKey? {
        val pfd = ctx.contentResolver.openFileDescriptor(uri, "r") ?: return null
        pfd.use {
            val renderer = try { PdfRenderer(it) } catch (e: SecurityException) { throw EncryptedPdfException() }
            renderer.use { r ->
                for (i in 0 until minOf(r.pageCount, MAX_PAGES)) {
                    val bmp = r.openPage(i).use { page ->
                        val scale = minOf(3f, MAX_SIDE.toFloat() / maxOf(page.width, page.height))
                        val w = (page.width * scale).toInt().coerceAtLeast(1)
                        val h = (page.height * scale).toInt().coerceAtLeast(1)
                        Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { b ->
                            b.eraseColor(Color.WHITE)
                            page.render(b, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                        }
                    }
                    try {
                        decode(bmp)?.let { text -> RecoveryKey.fromQr(ctx, text)?.let { return it } }
                    } finally {
                        bmp.recycle()
                    }
                }
            }
        }
        return null
    }

    private fun fromImage(ctx: Context, uri: Uri): RecoveryKey? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > MAX_SIDE) sample *= 2
        val bmp = ctx.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: return null
        return try {
            decode(bmp)?.let { RecoveryKey.fromQr(ctx, it) }
        } finally {
            bmp.recycle()
        }
    }

    private fun decode(bmp: Bitmap): String? {
        val px = IntArray(bmp.width * bmp.height)
        bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
        val source = RGBLuminanceSource(bmp.width, bmp.height, px)
        val hints = mapOf(
            DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
            DecodeHintType.TRY_HARDER to true
        )
        for (bin in listOf(HybridBinarizer(source), GlobalHistogramBinarizer(source))) {
            try {
                return MultiFormatReader().decode(BinaryBitmap(bin), hints).text
            } catch (_: Exception) {}
        }
        return null
    }
}
