package pl.sinusoide.sinuschat.ui

import android.app.Activity
import android.view.ActionMode
import android.view.KeyEvent
import android.view.KeyboardShortcutGroup
import android.view.Menu
import android.view.MotionEvent
import android.view.SearchEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.EditText
import pl.sinusoide.sinuschat.R

object PcInput {

    fun install(activity: Activity) {
        val window = activity.window ?: return
        val decor = window.peekDecorView() ?: return
        if (decor.getTag(R.id.pc_input) == true) return
        val orig = window.callback ?: return
        decor.setTag(R.id.pc_input, true)
        window.callback = Wrapper(activity, decor, orig)
    }

    fun isHardwareEnter(e: KeyEvent): Boolean =
        (e.keyCode == KeyEvent.KEYCODE_ENTER || e.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) &&
            (e.flags and KeyEvent.FLAG_SOFT_KEYBOARD) == 0 &&
            e.device?.isVirtual == false

    fun bindSendOnEnter(input: EditText, send: () -> Boolean) {
        input.setOnKeyListener { _, _, e ->
            if (!isHardwareEnter(e) || e.isShiftPressed) return@setOnKeyListener false
            if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) send()
            else e.action == KeyEvent.ACTION_UP
        }
    }

    private fun findLongClickable(v: View, x: Int, y: Int): View? {
        if (v.visibility != View.VISIBLE || !v.isShown) return null
        val loc = IntArray(2)
        v.getLocationOnScreen(loc)
        if (x < loc[0] || y < loc[1] || x >= loc[0] + v.width || y >= loc[1] + v.height) return null
        if (v is ViewGroup) {
            for (i in v.childCount - 1 downTo 0) {
                findLongClickable(v.getChildAt(i), x, y)?.let { return it }
            }
        }
        return if (v.isLongClickable && v.isEnabled) v else null
    }

    private class Wrapper(
        private val activity: Activity,
        private val decor: View,
        private val orig: Window.Callback,
    ) : Window.Callback {

        private var swallow = false

        override fun dispatchTouchEvent(e: MotionEvent): Boolean {
            if (e.actionMasked == MotionEvent.ACTION_DOWN) {
                swallow = false
                if (e.isFromSource(android.view.InputDevice.SOURCE_MOUSE) &&
                    (e.buttonState and MotionEvent.BUTTON_SECONDARY) != 0) {
                    val target = findLongClickable(decor, e.rawX.toInt(), e.rawY.toInt())
                    if (target != null) {
                        val loc = IntArray(2)
                        target.getLocationOnScreen(loc)
                        val lx = e.rawX - loc[0]
                        val ly = e.rawY - loc[1]
                        swallow = true
                        if (!target.performLongClick(lx, ly)) target.performLongClick()
                        return true
                    }
                }
            }
            if (swallow) {
                if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) swallow = false
                return true
            }
            return orig.dispatchTouchEvent(e)
        }

        override fun dispatchKeyEvent(e: KeyEvent): Boolean {
            if (orig.dispatchKeyEvent(e)) return true
            if (e.keyCode == KeyEvent.KEYCODE_ESCAPE && e.action == KeyEvent.ACTION_UP && !e.isCanceled && !activity.isFinishing) {
                if (activity is androidx.activity.ComponentActivity) {
                    val d = activity.onBackPressedDispatcher
                    if (!TwoPane.isRoot(activity) || activity.currentFocus is EditText) d.onBackPressed()
                } else if (!TwoPane.isRoot(activity)) @Suppress("DEPRECATION") activity.onBackPressed()
                return true
            }
            return e.keyCode == KeyEvent.KEYCODE_ESCAPE
        }

        override fun dispatchKeyShortcutEvent(e: KeyEvent) = orig.dispatchKeyShortcutEvent(e)
        override fun dispatchTrackballEvent(e: MotionEvent) = orig.dispatchTrackballEvent(e)
        override fun dispatchGenericMotionEvent(e: MotionEvent) = orig.dispatchGenericMotionEvent(e)
        override fun dispatchPopulateAccessibilityEvent(e: AccessibilityEvent) = orig.dispatchPopulateAccessibilityEvent(e)
        override fun onCreatePanelView(featureId: Int): View? = orig.onCreatePanelView(featureId)
        override fun onCreatePanelMenu(featureId: Int, menu: Menu) = orig.onCreatePanelMenu(featureId, menu)
        override fun onPreparePanel(featureId: Int, view: View?, menu: Menu) = orig.onPreparePanel(featureId, view, menu)
        override fun onMenuOpened(featureId: Int, menu: Menu) = orig.onMenuOpened(featureId, menu)
        override fun onMenuItemSelected(featureId: Int, item: android.view.MenuItem) = orig.onMenuItemSelected(featureId, item)
        override fun onWindowAttributesChanged(attrs: WindowManager.LayoutParams) = orig.onWindowAttributesChanged(attrs)
        override fun onContentChanged() = orig.onContentChanged()
        override fun onWindowFocusChanged(hasFocus: Boolean) = orig.onWindowFocusChanged(hasFocus)
        override fun onAttachedToWindow() = orig.onAttachedToWindow()
        override fun onDetachedFromWindow() = orig.onDetachedFromWindow()
        override fun onPanelClosed(featureId: Int, menu: Menu) = orig.onPanelClosed(featureId, menu)
        override fun onSearchRequested() = orig.onSearchRequested()
        override fun onSearchRequested(e: SearchEvent?) = orig.onSearchRequested(e)
        override fun onWindowStartingActionMode(cb: ActionMode.Callback?): ActionMode? = orig.onWindowStartingActionMode(cb)
        override fun onWindowStartingActionMode(cb: ActionMode.Callback?, type: Int): ActionMode? = orig.onWindowStartingActionMode(cb, type)
        override fun onActionModeStarted(mode: ActionMode?) = orig.onActionModeStarted(mode)
        override fun onActionModeFinished(mode: ActionMode?) = orig.onActionModeFinished(mode)
        override fun onProvideKeyboardShortcuts(data: MutableList<KeyboardShortcutGroup>?, menu: Menu?, deviceId: Int) =
            orig.onProvideKeyboardShortcuts(data, menu, deviceId)
        override fun onPointerCaptureChanged(hasCapture: Boolean) = orig.onPointerCaptureChanged(hasCapture)
    }
}
