package pl.sinusoide.sinuschat.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.net.Uri
import org.json.JSONObject
import pl.sinusoide.sinuschat.R
import pl.sinusoide.sinuschat.crypto.SecurePrefs
import java.io.File
import java.security.MessageDigest

object ChatTheme {

    const val NONE = ""
    const val SINUSOIDE = "sinusoide"
    const val LOVE = "love"
    const val AERO = "aero"
    const val BLUETOOTH = "bluetooth"
    const val CUSTOM = "custom"
    private const val OFF = "off"

    val BUILT_IN = listOf(SINUSOIDE, LOVE, AERO)

    private const val PREFS = "chat_themes"
    private const val DIR = "chat_themes"
    private const val MAX_W = 1440
    private const val MAX_H = 3200

    enum class Slot(val suffix: String) { LOCAL(""), SHARED("_s"), INCOMING("_p"), OUTGOING("_o"), DRAFT("_d") }

    class Choice(val id: String, val file: File?)

    class Request(val id: String, val theme: String, val from: String)

    private fun prefs(ctx: Context) = SecurePrefs.get(ctx.applicationContext, PREFS)

    private fun key(conv: String): String =
        MessageDigest.getInstance("SHA-256").digest(conv.toByteArray()).joinToString("") { "%02x".format(it) }.take(32)

    fun file(ctx: Context, conv: String, slot: Slot): File =
        File(File(ctx.applicationContext.filesDir, DIR).apply { mkdirs() }, key(conv) + slot.suffix + ".jpg")

    fun sealPictures(ctx: Context) {
        File(ctx.applicationContext.filesDir, DIR).listFiles()?.forEach { f ->
            try { if (f.name.endsWith(".tmp") || f.name.endsWith(".part")) f.delete() else MediaIo.sealDeviceInPlace(f) }
            catch (e: Exception) { android.util.Log.w("ChatTheme", "Tło nie zaszyfrowane: ${e.message}") }
        }
    }

    fun isValid(id: String) = id == NONE || id == CUSTOM || id in BUILT_IN

    fun effective(ctx: Context, conv: String): Choice {
        if (conv.isEmpty()) return Choice(NONE, null)
        val p = prefs(ctx)
        val local = p.getString("l_" + key(conv), null)
        if (local != null) {
            if (local == OFF) return Choice(NONE, null)
            if (local == CUSTOM) {
                val f = file(ctx, conv, Slot.LOCAL)
                return if (f.exists()) Choice(CUSTOM, f) else Choice(NONE, null)
            }
            return Choice(local, null)
        }
        val shared = p.getString("s_" + key(conv), NONE) ?: NONE
        if (shared == CUSTOM) {
            val f = file(ctx, conv, Slot.SHARED)
            return if (f.exists()) Choice(CUSTOM, f) else Choice(NONE, null)
        }
        return Choice(shared, null)
    }

    fun get(ctx: Context, conv: String): String = effective(ctx, conv).id

    fun setLocal(ctx: Context, conv: String, id: String) {
        if (conv.isEmpty()) return
        prefs(ctx).edit().putString("l_" + key(conv), if (id == NONE) OFF else id).apply()
        if (id != CUSTOM) file(ctx, conv, Slot.LOCAL).delete()
    }

    fun clearLocal(ctx: Context, conv: String) {
        prefs(ctx).edit().remove("l_" + key(conv)).apply()
        file(ctx, conv, Slot.LOCAL).delete()
    }

    fun setShared(ctx: Context, conv: String, id: String, source: File?) {
        if (conv.isEmpty()) return
        val dst = file(ctx, conv, Slot.SHARED)
        if (id == CUSTOM) {
            if (source == null || !source.exists()) return
            dst.delete()
            if (!source.renameTo(dst)) { source.copyTo(dst, overwrite = true); source.delete() }
        } else dst.delete()
        prefs(ctx).edit().putString("s_" + key(conv), id).remove("l_" + key(conv)).apply()
        file(ctx, conv, Slot.LOCAL).delete()
    }

    fun saveImage(ctx: Context, conv: String, slot: Slot, uri: Uri): Boolean {
        val app = ctx.applicationContext
        val bmp = decodeScaled(app, uri) ?: return false
        val dst = file(app, conv, slot)
        val tmp = File(dst.path + ".tmp")
        val ok = try {
            MediaIo.sealForDevice(tmp) { bmp.compress(Bitmap.CompressFormat.JPEG, 86, it) }
            true
        } catch (_: Exception) { false } finally { bmp.recycle() }
        dst.delete()
        if (!ok || !tmp.renameTo(dst)) { tmp.delete(); return false }
        return true
    }

    fun setCustom(ctx: Context, conv: String, uri: Uri): Boolean {
        if (!saveImage(ctx, conv, Slot.LOCAL, uri)) return false
        prefs(ctx).edit().putString("l_" + key(conv), CUSTOM).apply()
        return true
    }

    fun stamp(ctx: Context, conv: String): Long = effective(ctx, conv).file?.lastModified() ?: 0L

    fun setIncoming(ctx: Context, conv: String, r: Request) {
        prefs(ctx).edit().putString("pi_" + key(conv),
            JSONObject().put("id", r.id).put("t", r.theme).put("f", r.from).toString()).apply()
    }

    fun incoming(ctx: Context, conv: String): Request? = readRequest(prefs(ctx).getString("pi_" + key(conv), null))

    fun clearIncoming(ctx: Context, conv: String) {
        prefs(ctx).edit().remove("pi_" + key(conv)).apply()
        file(ctx, conv, Slot.INCOMING).delete()
    }

    fun setOutgoing(ctx: Context, conv: String, r: Request) {
        prefs(ctx).edit().putString("po_" + key(conv),
            JSONObject().put("id", r.id).put("t", r.theme).put("f", r.from).toString()).apply()
    }

    fun outgoing(ctx: Context, conv: String): Request? = readRequest(prefs(ctx).getString("po_" + key(conv), null))

    fun clearOutgoing(ctx: Context, conv: String) {
        prefs(ctx).edit().remove("po_" + key(conv)).apply()
        file(ctx, conv, Slot.OUTGOING).delete()
    }

    private fun readRequest(raw: String?): Request? = raw?.let {
        runCatching { JSONObject(it) }.getOrNull()?.let { o ->
            Request(o.optString("id"), o.optString("t"), o.optString("f")).takeIf { r -> r.id.isNotEmpty() && isValid(r.theme) }
        }
    }

    fun forget(ctx: Context, conv: String) {
        val k = key(conv)
        prefs(ctx).edit().remove("l_$k").remove("s_$k").remove("pi_$k").remove("po_$k").apply()
        Slot.values().forEach { file(ctx, conv, it).delete() }
    }

    fun resource(id: String): Int = when (id) {
        SINUSOIDE -> R.drawable.chat_theme_sinusoide
        LOVE -> R.drawable.chat_theme_love
        AERO -> R.drawable.chat_theme_aero
        BLUETOOTH -> R.drawable.chat_theme_bluetooth
        else -> 0
    }

    fun tintOf(id: String, bmp: Bitmap?): Int? = when (id) {
        SINUSOIDE -> 0xFF2AE0F5.toInt()
        LOVE -> 0xFFFF5C8A.toInt()
        AERO -> 0xFF3AA0E8.toInt()
        BLUETOOTH -> 0xFF2ECC71.toInt()
        CUSTOM -> bmp?.let { vivid(it) }
        else -> null
    }

    private fun vivid(bmp: Bitmap): Int? = try {
        val s = Bitmap.createScaledBitmap(bmp, 32, 64, true)
        var r = 0.0; var g = 0.0; var b = 0.0; var wsum = 0.0
        val hsv = FloatArray(3)
        for (y in 0 until s.height) for (x in 0 until s.width) {
            val c = s.getPixel(x, y)
            android.graphics.Color.colorToHSV(c, hsv)
            val w = (hsv[1] * hsv[2]).toDouble().let { it * it } + 0.002
            r += ((c shr 16) and 0xff) * w; g += ((c shr 8) and 0xff) * w; b += (c and 0xff) * w; wsum += w
        }
        if (s !== bmp) s.recycle()
        val c = android.graphics.Color.rgb((r / wsum).toInt(), (g / wsum).toInt(), (b / wsum).toInt())
        android.graphics.Color.colorToHSV(c, hsv)
        hsv[1] = (hsv[1] * 1.3f).coerceIn(0.35f, 1f)
        hsv[2] = hsv[2].coerceIn(0.55f, 1f)
        android.graphics.Color.HSVToColor(hsv)
    } catch (_: Throwable) { null }

    private val loader = java.util.concurrent.Executors.newFixedThreadPool(2) { r -> Thread(r, "chat-theme").apply { isDaemon = true } }

    fun load(block: () -> Unit) {
        loader.execute { try { block() } catch (_: Throwable) {} }
    }

    class Palette(
        val mine: Int,
        val mineTime: Int,
        val read: Int,
        val other: Int,
        val pill: Int,
        val pillStroke: Int,
        val pillText: Int,
        val accent: Int,
        val dayText: Int,
        val dayScrim: Int,
        val outline: Int = 0
    )

    fun paper(ctx: Context): Palette? {
        if (!ThemeManager.isPaper(ctx)) return null
        val ink = pl.sinusoide.sinuschat.ui.PaperUi.INK
        val white = android.graphics.Color.WHITE
        return Palette(
            mine = ink, mineTime = 0xFFCFCFCF.toInt(), read = white, other = white,
            pill = white, pillStroke = pl.sinusoide.sinuschat.ui.PaperUi.LINE, pillText = ink, accent = ink,
            dayText = ink, dayScrim = 0xF2FFFFFF.toInt(), outline = pl.sinusoide.sinuschat.ui.PaperUi.LINE
        )
    }

    private val drawn = setOf(SINUSOIDE, LOVE, BLUETOOTH)

    fun print(ctx: Context, id: String): ColorFilter? {
        if (!ThemeManager.isPaper(ctx)) return null
        val ink = id in drawn
        val k = if (ink) -0.55f else 0.45f
        val row = floatArrayOf(0.30f * k, 0.50f * k, 0.20f * k, 0f, if (ink) 255f else 140.25f)
        return android.graphics.ColorMatrixColorFilter(row + row + row + floatArrayOf(0f, 0f, 0f, 1f, 0f))
    }

    fun palette(ctx: Context, id: String, tint: Int?): Palette? {
        paper(ctx)?.let { return it }
        if (id == NONE || tint == null) return null
        if (ThemeManager.isFlow(ctx)) return null
        val ui = pl.sinusoide.sinuschat.ui.ThemeUi
        val dark = ui.isDark(ctx)
        val t = tint or 0xFF000000.toInt()
        val mine = when (id) {
            SINUSOIDE -> 0xFF0E6577.toInt()
            LOVE -> 0xFFB52D5F.toInt()
            AERO -> 0xFF1F78C8.toInt()
            BLUETOOTH -> 0xFF1E8449.toInt()
            else -> darkEnough(t)
        }
        val surface = ui.surface(ctx) or 0xFF000000.toInt()
        val baseOther = ui.attrOrNull(ctx, R.attr.sinuschat_bubble_other)?.takeIf { android.graphics.Color.alpha(it) > 0xC0 } ?: ui.card(ctx)
        val other = (androidx.core.graphics.ColorUtils.blendARGB(baseOther or 0xFF000000.toInt(), t, if (dark) 0.16f else 0.10f) and 0x00FFFFFF) or 0xF2000000.toInt()
        val onSurface = readableOn(t, surface)
        return Palette(
            mine = mine,
            mineTime = androidx.core.graphics.ColorUtils.blendARGB(mine, android.graphics.Color.WHITE, 0.72f),
            read = androidx.core.graphics.ColorUtils.blendARGB(t, android.graphics.Color.WHITE, 0.55f),
            other = other,
            pill = (surface and 0x00FFFFFF) or 0xE6000000.toInt(),
            pillStroke = (t and 0x00FFFFFF) or 0x80000000.toInt(),
            pillText = onSurface,
            accent = onSurface,
            dayText = ui.textPrimary(ctx),
            dayScrim = (surface and 0x00FFFFFF) or 0xC7000000.toInt()
        )
    }

    private fun darkEnough(c: Int): Int {
        var x = c
        var i = 0
        while (androidx.core.graphics.ColorUtils.calculateLuminance(x) > 0.16 && i < 20) {
            x = androidx.core.graphics.ColorUtils.blendARGB(x, android.graphics.Color.BLACK, 0.1f)
            i++
        }
        return x or 0xFF000000.toInt()
    }

    private fun readableOn(c: Int, bg: Int): Int {
        val toward = if (androidx.core.graphics.ColorUtils.calculateLuminance(bg) < 0.4) android.graphics.Color.WHITE else android.graphics.Color.BLACK
        var x = c or 0xFF000000.toInt()
        var i = 0
        while (androidx.core.graphics.ColorUtils.calculateContrast(x, bg or 0xFF000000.toInt()) < 4.5 && i < 20) {
            x = androidx.core.graphics.ColorUtils.blendARGB(x, toward, 0.12f)
            i++
        }
        return x
    }

    fun label(ctx: Context, id: String): String = ctx.getString(when (id) {
        SINUSOIDE -> R.string.chat_theme_sinusoide
        LOVE -> R.string.chat_theme_love
        AERO -> R.string.chat_theme_aero
        BLUETOOTH -> R.string.chat_theme_bluetooth
        CUSTOM -> R.string.chat_theme_custom
        else -> R.string.chat_theme_none
    })

    fun bitmap(ctx: Context, id: String, file: File?, maxW: Int = MAX_W): Bitmap? = try {
        when {
            id == CUSTOM -> file?.takeIf { it.exists() }?.let { f ->
                val o = BitmapFactory.Options().apply { inSampleSize = sampleFor(f, maxW) }
                MediaIo.decode(f, o)
            }
            resource(id) != 0 -> {
                val o = BitmapFactory.Options().apply { inScaled = false; if (maxW < 1000) inSampleSize = 2 }
                BitmapFactory.decodeResource(ctx.resources, resource(id), o)
            }
            else -> null
        }
    } catch (_: Throwable) { null }

    fun drawable(ctx: Context, choice: Choice): Drawable? = bitmap(ctx, choice.id, choice.file)?.let { CoverDrawable(it, print(ctx, choice.id)) }

    private fun sampleFor(file: File, maxW: Int): Int {
        val b = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        MediaIo.decode(file, b)
        var s = 1
        while (b.outWidth / (s * 2) >= maxW) s *= 2
        return s
    }

    private fun decodeScaled(ctx: Context, uri: Uri): Bitmap? = try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        MediaIo.open(ctx, uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) null
        else {
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= MAX_W || bounds.outHeight / (sample * 2) >= MAX_H) sample *= 2
            val raw = MediaIo.open(ctx, uri)?.use {
                BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
            } ?: return null
            val rotated = rotate(ctx, uri, raw)
            val scale = minOf(1f, MAX_W.toFloat() / rotated.width, MAX_H.toFloat() / rotated.height)
            if (scale < 1f) Bitmap.createScaledBitmap(rotated, (rotated.width * scale).toInt(), (rotated.height * scale).toInt(), true)
                .also { if (it !== rotated) rotated.recycle() }
            else rotated
        }
    } catch (_: Throwable) { null }

    private fun rotate(ctx: Context, uri: Uri, bmp: Bitmap): Bitmap {
        val deg = try {
            MediaIo.open(ctx, uri)?.use {
                when (androidx.exifinterface.media.ExifInterface(it).getAttributeInt(
                    androidx.exifinterface.media.ExifInterface.TAG_ORIENTATION, 1)) {
                    6 -> 90f; 3 -> 180f; 8 -> 270f; else -> 0f
                }
            } ?: 0f
        } catch (_: Exception) { 0f }
        if (deg == 0f) return bmp
        val m = Matrix().apply { postRotate(deg) }
        return Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true).also { if (it !== bmp) bmp.recycle() }
    }

    class CoverDrawable(private val bmp: Bitmap, print: ColorFilter? = null) : Drawable() {
        private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG).apply { colorFilter = print }
        private val matrix = Matrix()
        private var anchorH = 0

        override fun draw(canvas: Canvas) {
            val b = bounds
            if (b.width() <= 0 || b.height() <= 0) return
            if (anchorH < b.height()) anchorH = b.height()
            val h = anchorH.toFloat()
            val scale = maxOf(b.width().toFloat() / bmp.width, h / bmp.height)
            val dx = b.left + (b.width() - bmp.width * scale) / 2f
            val dy = b.top + (h - bmp.height * scale) / 2f
            matrix.setScale(scale, scale)
            matrix.postTranslate(dx, dy)
            canvas.save()
            canvas.clipRect(b)
            canvas.drawBitmap(bmp, matrix, paint)
            canvas.restore()
        }

        override fun setAlpha(alpha: Int) { paint.alpha = alpha }
        override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter }
        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.OPAQUE
    }
}
