package pl.sinusoide.sinuschat.ui

import android.app.Activity
import android.content.res.Configuration
import android.os.Build
import android.view.Display
import pl.sinusoide.sinuschat.R

object DesktopMode {

    @Volatile var enabled = false
        private set
    @Volatile var openChat: String? = null
        private set

    private var asked = false
    private var asking = false
    private val listeners = java.util.concurrent.CopyOnWriteArraySet<() -> Unit>()

    fun addListener(l: () -> Unit) { listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }
    private fun fireChange() { listeners.forEach { runCatching { it() } } }

    fun setOpenChat(id: String?) {
        if (openChat == id) return
        openChat = id
        if (enabled) fireChange()
    }

    fun clearOpenChat(id: String) {
        if (openChat == id) setOpenChat(null)
    }

    fun detected(a: Activity): Boolean {
        val display = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) runCatching { a.display }.getOrNull()
            else @Suppress("DEPRECATION") a.windowManager.defaultDisplay
        if (display != null && display.displayId != Display.DEFAULT_DISPLAY) return true
        return dex(a.resources.configuration)
    }

    private fun dex(c: Configuration): Boolean = runCatching {
        val cls = c.javaClass
        val on = cls.getField("SEM_DESKTOP_MODE_ENABLED").getInt(cls)
        cls.getField("semDesktopModeEnabled").getInt(c) == on
    }.getOrDefault(false)

    fun check(a: Activity) {
        if (a.isFinishing || a.isDestroyed) return
        if (!detected(a)) {
            asked = false
            if (enabled) set(a, false)
            return
        }
        if (asked || asking) return
        asking = true
        ConfirmSheet.show(
            activity = a,
            icon = R.drawable.ic_pc,
            color = ThemeUi.accent(a),
            title = a.getString(R.string.desktop_detected_title),
            message = a.getString(R.string.desktop_detected_message),
            confirm = a.getString(R.string.desktop_detected_yes),
            onConfirm = { asking = false; asked = true; set(a, true) },
            onCancel = { asking = false; asked = true; set(a, false) },
            dismiss = a.getString(R.string.desktop_detected_no),
        )
    }

    private fun set(a: Activity, on: Boolean) {
        if (enabled == on) return
        enabled = on
        TwoPane.refresh(a)
        fireChange()
    }
}
