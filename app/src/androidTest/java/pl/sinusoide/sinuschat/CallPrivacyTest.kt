package pl.sinusoide.sinuschat

import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationManager
import android.app.Person
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import pl.sinusoide.sinuschat.call.CallNotifier
import pl.sinusoide.sinuschat.util.NotificationPrefs
import pl.sinusoide.sinuschat.util.SoundPrefs
import java.io.File
import java.io.FileInputStream

@RunWith(AndroidJUnit4::class)
class CallPrivacyTest {

    private val run = InstrumentationRegistry.getInstrumentation()
    private val ctx: Context = run.targetContext
    private val name = "Jan Testowy"
    private val hash = "f".repeat(64)
    private var volume = 0
    private var vibrate = false
    private var preview = NotificationPrefs.Preview.FULL

    @Before
    fun quiet() {
        assumeTrue(ctx.packageName != "pl.sinusoide.sinuschat")
        volume = SoundPrefs.ringVolume(ctx)
        vibrate = NotificationPrefs.callVibrate(ctx)
        preview = NotificationPrefs.preview(ctx)
        SoundPrefs.setRingVolume(ctx, 0)
        NotificationPrefs.setCallVibrate(ctx, false)
    }

    @After
    fun restore() {
        if (ctx.packageName == "pl.sinusoide.sinuschat") return
        CallNotifier.cancel(ctx)
        SoundPrefs.setRingVolume(ctx, volume)
        NotificationPrefs.setCallVibrate(ctx, vibrate)
        NotificationPrefs.setPreview(ctx, preview)
    }

    private fun ring(conv: String): Notification {
        CallNotifier.showIncomingCall(ctx, conv, hash, name, false, "")
        val manager = ctx.getSystemService(NotificationManager::class.java)
        waitFor { manager.activeNotifications.any { it.notification.category == Notification.CATEGORY_CALL } }
        return manager.activeNotifications.first { it.notification.category == Notification.CATEGORY_CALL }.notification
    }

    private fun words(extras: Bundle): String {
        val out = StringBuilder()
        for (key in extras.keySet()) {
            @Suppress("DEPRECATION")
            when (val v = extras.get(key)) {
                is CharSequence -> out.append(v).append('\n')
                is Person -> out.append(v.name).append('\n').append(v.uri).append('\n').append(v.key).append('\n')
                is List<*> -> v.filterIsInstance<Person>().forEach { out.append(it.name).append('\n').append(it.key).append('\n') }
            }
        }
        return out.toString()
    }

    private fun waitFor(ms: Long = 8_000, check: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) {
            if (check()) return
            Thread.sleep(50)
        }
        throw AssertionError("timeout")
    }

    @Test
    fun hiddenNotificationsNeverNameTheCaller() {
        NotificationPrefs.setPreview(ctx, NotificationPrefs.Preview.HIDDEN)
        val n = ring("privacy_hidden")
        assertFalse(words(n.extras), name in words(n.extras) || hash in words(n.extras))
        assertTrue(ctx.getString(R.string.app_name) in words(n.extras))
        assertFalse(name in words(n.publicVersion.extras))
    }

    @Test
    fun lockScreenVersionNeverNamesTheCaller() {
        NotificationPrefs.setPreview(ctx, NotificationPrefs.Preview.FULL)
        val n = ring("privacy_full")
        assertTrue(name in words(n.extras))
        assertEquals(Notification.VISIBILITY_PRIVATE, n.visibility)
        assertFalse(name in words(n.publicVersion.extras))
        assertEquals(ctx.getString(R.string.app_name), n.publicVersion.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
    }

    @Test
    fun lockedPhoneShowsOnlyTheAppName() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("lockPhone") == "true")
        NotificationPrefs.setPreview(ctx, NotificationPrefs.Preview.HIDDEN)
        shell("input keyevent KEYCODE_SLEEP")
        val keyguard = ctx.getSystemService(KeyguardManager::class.java)
        waitFor { keyguard.isKeyguardLocked }
        Thread.sleep(1_500)
        CallNotifier.showIncomingCall(ctx, "privacy_locked", hash, name, false, "")
        var seen = ""
        waitFor(12_000) {
            seen = run.uiAutomation.windows.mapNotNull { it.root }.plus(listOfNotNull(run.uiAutomation.rootInActiveWindow))
                .joinToString("\n", transform = ::texts)
            ctx.getString(R.string.app_name) in seen
        }
        Thread.sleep(1_000)
        run.uiAutomation.takeScreenshot()?.let { shot ->
            File(ctx.externalCacheDir ?: ctx.cacheDir, "locked_call.png").outputStream().use {
                shot.compress(android.graphics.Bitmap.CompressFormat.PNG, 90, it)
            }
        }
        assertTrue(keyguard.isKeyguardLocked)
        assertFalse(seen, name in seen)
    }

    private fun texts(node: AccessibilityNodeInfo): String = buildString {
        node.text?.let { append(it).append('\n') }
        node.contentDescription?.let { append(it).append('\n') }
        for (i in 0 until node.childCount) node.getChild(i)?.let { append(texts(it)) }
    }

    private fun shell(command: String) {
        run.uiAutomation.executeShellCommand(command).use { fd -> FileInputStream(fd.fileDescriptor).use { it.readBytes() } }
    }

    init {
        assumeTrue(Build.VERSION.SDK_INT >= 28)
    }
}
