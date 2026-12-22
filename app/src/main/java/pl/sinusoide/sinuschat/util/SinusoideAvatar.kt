package pl.sinusoide.sinuschat.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import java.io.File

object SinusoideAvatar {

    const val NEON = 0xFF2AE0F5.toInt()
    private const val SIZE = 640

    @Volatile private var sora: Typeface? = null

    private fun typeface(ctx: Context): Typeface {
        sora?.let { return it }
        val tf = try {
            val base = Typeface.createFromAsset(ctx.assets, "fonts/sora.ttf")
            if (android.os.Build.VERSION.SDK_INT >= 28) Typeface.create(base, 600, false) else base
        } catch (_: Exception) {
            Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        sora = tf
        return tf
    }

    fun render(ctx: Context, name: String, size: Int = SIZE): Bitmap {
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.BLACK)
        val letter = AvatarHelper.initialOf(name).ifBlank { "S" }
        val tf = typeface(ctx)
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = tf
            textSize = size * 0.5f
            textAlign = Paint.Align.CENTER
        }
        val bounds = Rect()
        text.getTextBounds(letter, 0, letter.length, bounds)
        val x = size / 2f
        val y = size / 2f - bounds.exactCenterY()

        val glow = Paint(text).apply {
            color = NEON
            alpha = 150
            maskFilter = BlurMaskFilter(size * 0.06f, BlurMaskFilter.Blur.NORMAL)
        }
        c.drawText(letter, x, y, glow)
        glow.alpha = 200
        glow.maskFilter = BlurMaskFilter(size * 0.02f, BlurMaskFilter.Blur.NORMAL)
        c.drawText(letter, x, y, glow)
        text.color = NEON
        c.drawText(letter, x, y, text)
        text.color = Color.WHITE
        text.alpha = 70
        c.drawText(letter, x, y, text)
        return bmp
    }

    fun save(ctx: Context, name: String): File? = try {
        val dir = File(ctx.cacheDir, "avatar").apply { mkdirs() }
        dir.listFiles()?.forEach { if (it.name.startsWith("sinusoide_")) it.delete() }
        val f = File(dir, "sinusoide_${System.currentTimeMillis()}.png")
        val bmp = render(ctx, name)
        f.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()
        f
    } catch (_: Exception) { null }
}
