package pl.sinusoide.sinuschat.util

import android.app.Activity
import android.content.Context
import android.graphics.drawable.ColorDrawable
import androidx.appcompat.app.AppCompatDelegate
import com.google.android.material.color.DynamicColors
import pl.sinusoide.sinuschat.R
import pl.sinusoide.sinuschat.ui.FlowBackdropDrawable

object ThemeManager {

    const val THEME_DEFAULT = "default"
    const val THEME_LIGHT   = "light"
    const val THEME_DYNAMIC = "dynamic"
    const val THEME_FLOW    = "flow"
    const val THEME_RETRO   = "retro"
    const val THEME_PAPER   = "paper"

    private const val PREFS = "sinuschat_theme_prefs"
    private const val KEY_THEME = "theme_mode"
    private const val KEY_PAPER_SPLASH = "paper_splash"

    fun dynamicAvailable(): Boolean = DynamicColors.isDynamicColorAvailable()

    fun getCurrent(ctx: Context): String {
        val stored = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_THEME, THEME_DEFAULT) ?: THEME_DEFAULT
        return when {
            stored == THEME_DYNAMIC && !dynamicAvailable() -> THEME_DEFAULT
            else -> stored
        }
    }

    fun isFlow(ctx: Context): Boolean = getCurrent(ctx).let { it == THEME_FLOW || it == THEME_RETRO }

    fun isRetro(ctx: Context): Boolean = getCurrent(ctx) == THEME_RETRO

    fun isPaper(ctx: Context): Boolean = getCurrent(ctx) == THEME_PAPER

    private fun syncCorners(key: String) {
        pl.sinusoide.sinuschat.ui.GlassCorners.maxDp = if (key == THEME_RETRO) 6f else Float.MAX_VALUE
    }

    fun setCurrent(ctx: Context, theme: String) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_THEME, theme).apply()
        syncCorners(getCurrent(ctx))
        applyNightMode(ctx)
    }

    fun applyNightMode(ctx: Context) {
        val mode = when (getCurrent(ctx)) {
            THEME_LIGHT, THEME_PAPER -> AppCompatDelegate.MODE_NIGHT_NO
            THEME_DYNAMIC -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            else          -> AppCompatDelegate.MODE_NIGHT_YES
        }
        if (AppCompatDelegate.getDefaultNightMode() != mode) {
            AppCompatDelegate.setDefaultNightMode(mode)
        }
    }

    fun applyTheme(activity: Activity) {
        val themeKey = getCurrent(activity)
        syncCorners(themeKey)
        activity.setTheme(getThemeRes(activity))

        val bg = getBackgroundColor(activity)
        activity.window?.setBackgroundDrawable(ColorDrawable(bg))

        if (themeKey == THEME_DYNAMIC) {
            DynamicColors.applyToActivityIfAvailable(activity)
        }

        applyNightMode(activity)
    }

    fun syncSplash(activity: Activity) {
        if (android.os.Build.VERSION.SDK_INT < 31) return
        val prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val paper = isPaper(activity)
        if (prefs.getBoolean(KEY_PAPER_SPLASH, false) == paper) return
        try {
            activity.splashScreen.setSplashScreenTheme(if (paper) R.style.Theme_SinusChat_Launch_Paper else 0)
            prefs.edit().putBoolean(KEY_PAPER_SPLASH, paper).apply()
        } catch (_: Exception) {}
    }

    fun getBackgroundColor(ctx: Context): Int = when (getCurrent(ctx)) {
        THEME_LIGHT   -> 0xFFD6DDE3.toInt()
        THEME_FLOW    -> pl.sinusoide.sinuschat.ui.FlowBackdropDrawable.INK
        THEME_RETRO   -> pl.sinusoide.sinuschat.ui.RetroUi.INK
        THEME_PAPER   -> 0xFFFFFFFF.toInt()
        else          -> 0xFF0E1621.toInt()
    }

    fun applyBackdrop(activity: Activity) {
        if (!isFlow(activity)) return
        val window = activity.window ?: return
        val decor = window.peekDecorView() ?: return
        val retro = isRetro(activity)
        if (retro && decor.background is pl.sinusoide.sinuschat.ui.AeroWallpaperDrawable) return
        if (!retro && decor.background is FlowBackdropDrawable) return
        if (pl.sinusoide.sinuschat.ui.CircleReveal.covers(decor)) return
        window.setBackgroundDrawable(if (retro) pl.sinusoide.sinuschat.ui.AeroWallpaperDrawable() else FlowBackdropDrawable(activity))
    }

    private fun getThemeRes(ctx: Context): Int = when (getCurrent(ctx)) {
        THEME_LIGHT   -> R.style.Theme_SinusChat_Light
        THEME_DYNAMIC -> R.style.Theme_SinusChat_Dynamic
        THEME_FLOW    -> R.style.Theme_SinusChat_Flow
        THEME_RETRO   -> R.style.Theme_SinusChat_Retro
        THEME_PAPER   -> R.style.Theme_SinusChat_Paper
        else          -> R.style.Theme_SinusChat
    }
}
