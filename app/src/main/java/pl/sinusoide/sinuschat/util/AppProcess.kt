package pl.sinusoide.sinuschat.util

import android.app.Application
import android.content.Context
import android.os.Build
import java.io.File

object AppProcess {

    private val current: String by lazy {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) Application.getProcessName()
        else try { File("/proc/self/cmdline").readText().trimEnd('\u0000', ' ', '\n') } catch (_: Exception) { "" }
    }

    fun isRestart(): Boolean = current.endsWith(":restart")

    fun isMain(ctx: Context): Boolean = current.isEmpty() || current == ctx.packageName
}
