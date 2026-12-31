package pl.sinusoide.sinuschat.util

import android.content.Context
import org.json.JSONObject
import pl.sinusoide.sinuschat.crypto.sealedPrefs
import pl.sinusoide.sinuschat.network.ApiClient

object PrivacySettings {

    private const val PREFS            = "sinuschat_privacy"
    private const val KEY_SHOW_PREVIEW = "show_message_preview"
    private const val KEY_SUPER        = "super_privacy_mode"
    private const val KEY_TOR          = "tor_routing_enabled"
    
    private const val KEY_SHARE_TARGETS = "privacy_share_targets"
    private const val KEY_DISCREET     = "privacy_discreet_notifications"
    private const val KEY_HIDE_LAST    = "privacy_hide_last_message"
    private const val KEY_QR_PROTECT   = "privacy_qr_protection"
    private const val KEY_CAPTURE_BLOCK = "privacy_capture_block"
    private const val KEY_ANTYVIEW = "privacy_antyview"
    private const val KEY_EMAIL_BLOCK  = "privacy_email_block"
    private const val KEY_BLOCK_NEW    = "privacy_block_new_chats"
    
    private const val KEY_READ_STATUS    = "privacy_disable_read_status"
    private const val KEY_TYPING_STATUS  = "privacy_disable_typing_status"
    private const val KEY_ACTIVITY_STATUS = "privacy_disable_activity_status"
    private const val KEY_CALL_RELAY = "privacy_call_relay"
    private const val KEY_CALL_RELAY_DEFAULTED = "privacy_call_relay_defaulted"
    private const val KEY_CALL_TOR = "privacy_call_tor"
    private const val KEY_NOTIF_REPLY = "privacy_notification_reply"
    private const val KEY_INCOGNITO_KEYBOARD = "privacy_incognito_keyboard"
    private const val KEY_KEY_GATE = "privacy_key_gate"
    private const val KEY_PEEK_GUARD = "privacy_peek_guard"

    fun isIncognitoKeyboard(context: Context): Boolean =
        prefs(context).getBoolean(KEY_INCOGNITO_KEYBOARD, false)

    fun setIncognitoKeyboard(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_INCOGNITO_KEYBOARD, enabled).apply()
    }

    fun applyIncognitoKeyboard(view: android.widget.EditText) {
        val flag = android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        val current = view.imeOptions
        val wanted = if (isIncognitoKeyboard(view.context)) current or flag else current and flag.inv()
        if (wanted == current) return
        view.imeOptions = wanted
        if (view.hasFocus()) view.context.getSystemService(android.view.inputmethod.InputMethodManager::class.java)?.restartInput(view)
    }

    fun isNotificationReplyEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_NOTIF_REPLY, true)

    fun setNotificationReplyEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_NOTIF_REPLY, enabled).apply()
        pl.sinusoide.sinuschat.pclink.PcLinkHub.onPrivacyChanged()
    }

    fun isPreviewEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_SHOW_PREVIEW, true)

    fun isSuperPrivacyEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_SUPER, false)

    fun shouldHidePreview(context: Context): Boolean =
        isSuperPrivacyEnabled(context) || !isPreviewEnabled(context) || isHideLastMessageEnabled(context)

    fun isTorEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_TOR, false)

    fun setTorEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_TOR, enabled).apply()
    }

    fun isCallRelayEnabled(context: Context): Boolean =
        isTorEnabled(context) || isCallRelayChosen(context)

    fun isCallTorChosen(context: Context): Boolean = prefs(context).getBoolean(KEY_CALL_TOR, false)

    fun isCallTorEnabled(context: Context): Boolean = isTorEnabled(context) && isCallTorChosen(context)

    fun setCallTorEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_CALL_TOR, enabled).apply()
    }

    fun isCallRelayChosen(context: Context): Boolean {
        val p = prefs(context)
        if (!p.getBoolean(KEY_CALL_RELAY_DEFAULTED, false)) {
            p.edit().putBoolean(KEY_CALL_RELAY, true).putBoolean(KEY_CALL_RELAY_DEFAULTED, true).apply()
            return true
        }
        return p.getBoolean(KEY_CALL_RELAY, true)
    }

    fun setCallRelayEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_CALL_RELAY, enabled).apply()
    }

    fun isShareTargetsEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_SHARE_TARGETS, !isDiscreetNotificationsEnabled(context))

    fun setShareTargetsEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_SHARE_TARGETS, enabled).apply()
        if (enabled) ShareTargets.request(context) else ShareTargets.clear(context)
    }

    fun isDiscreetNotificationsEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_DISCREET, false)

    fun setDiscreetNotificationsEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_DISCREET, enabled).apply()
        ShareTargets.request(context)
        pl.sinusoide.sinuschat.pclink.PcLinkHub.onPrivacyChanged()
    }

    fun isHideLastMessageEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_HIDE_LAST, false)

    fun setHideLastMessageEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_HIDE_LAST, enabled).apply()
        pl.sinusoide.sinuschat.pclink.PcLinkHub.onPrivacyChanged()
        pl.sinusoide.sinuschat.pclink.PcLinkHub.refreshChats()
    }

    fun isQrProtectionEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_QR_PROTECT, false)

    fun setQrProtectionEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_QR_PROTECT, enabled).apply()
    }

    fun isAntyView(context: Context): Boolean = prefs(context).getBoolean(KEY_ANTYVIEW, false)

    fun setAntyView(activity: android.app.Activity, enabled: Boolean) {
        prefs(activity).edit().putBoolean(KEY_ANTYVIEW, enabled).apply()
        applyAntyView(activity)
        pl.sinusoide.sinuschat.pclink.PcLinkHub.onProfileChanged()
    }


    fun hideFromRecents(activity: android.app.Activity) {
        if (android.os.Build.VERSION.SDK_INT >= 33) try { activity.setRecentsScreenshotEnabled(false) } catch (_: Throwable) {}
    }

    fun applyAntyView(activity: android.app.Activity) {
        val w = activity.window ?: return
        val decor = w.decorView
        val secure = android.view.WindowManager.LayoutParams.FLAG_SECURE
        val has = (w.attributes.flags and secure) != 0
        if (isAntyView(activity)) {
            if (decor.getTag(pl.sinusoide.sinuschat.R.id.antyview_prior) == null) decor.setTag(pl.sinusoide.sinuschat.R.id.antyview_prior, has)
            if (!has) w.addFlags(secure)
            if (android.os.Build.VERSION.SDK_INT >= 29)
                decor.importantForContentCapture = android.view.View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
        } else {
            val prior = decor.getTag(pl.sinusoide.sinuschat.R.id.antyview_prior) as? Boolean ?: return
            decor.setTag(pl.sinusoide.sinuschat.R.id.antyview_prior, null)
            if (!prior) w.clearFlags(secure)
            if (android.os.Build.VERSION.SDK_INT >= 29)
                decor.importantForContentCapture = android.view.View.IMPORTANT_FOR_CONTENT_CAPTURE_AUTO
        }
    }

    fun secureDialog(dialog: android.app.Dialog) {
        if (!isAntyView(dialog.context)) return
        dialog.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
    }

    fun keepsSecure(context: Context): Boolean = isAntyView(context)

    fun isCaptureBlockEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_CAPTURE_BLOCK, false)

    fun setCaptureBlockEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_CAPTURE_BLOCK, enabled).apply()
        pl.sinusoide.sinuschat.pclink.PcLinkHub.onProfileChanged()
        syncPrivacyWithServer(context)
    }

    fun isEmailBlockEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_EMAIL_BLOCK, false)

    fun setEmailBlockEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_EMAIL_BLOCK, enabled).apply()
    }

    fun isBlockNewEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_BLOCK_NEW, false)

    fun setBlockNewEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_BLOCK_NEW, enabled).apply()
        syncPrivacyWithServer(context)
        if (enabled) {
            val app = context.applicationContext
            AppExecutor.io { pl.sinusoide.sinuschat.crypto.ProfileCrypto.rotate(app) }
        }
    }

    fun isKeyGateEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_KEY_GATE, false)

    fun setKeyGateEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_KEY_GATE, enabled).apply()
        KeyGate.release(context)
    }

    fun isPeekGuardChosen(context: Context): Boolean =
        prefs(context).getBoolean(KEY_PEEK_GUARD, false)

    fun setPeekGuard(context: Context, enabled: Boolean) {
        if (enabled) PeekGuard.wake()
        prefs(context).edit().putBoolean(KEY_PEEK_GUARD, enabled).apply()
    }

    fun isReadStatusDisabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_READ_STATUS, false)

    fun setReadStatusDisabled(context: Context, disabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_READ_STATUS, disabled).apply()
        pl.sinusoide.sinuschat.pclink.PcLinkHub.onPrivacyChanged()
    }

    fun isTypingStatusDisabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_TYPING_STATUS, false)

    fun setTypingStatusDisabled(context: Context, disabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_TYPING_STATUS, disabled).apply()
        pl.sinusoide.sinuschat.pclink.PcLinkHub.onPrivacyChanged()
    }

    fun isActivityStatusDisabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ACTIVITY_STATUS, false)

    fun setActivityStatusDisabled(context: Context, disabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_ACTIVITY_STATUS, disabled).apply()
        pl.sinusoide.sinuschat.pclink.PcLinkHub.onPrivacyChanged()
        syncPrivacyWithServer(context)
    }

    fun syncPrivacyWithServer(context: Context) {
        val activityDisabled = isActivityStatusDisabled(context)
        val captureBlock = isCaptureBlockEnabled(context)
        val emailBlock = isEmailBlockEnabled(context)
        val blockNew = isBlockNewEnabled(context)

        AppExecutor.io {
            val body = JSONObject().apply {
                put("activityHidden", activityDisabled)
                put("chatPrivacyMode", captureBlock)
                put("emailBlock", emailBlock)
                put("blockNew", blockNew)
            }
            ApiClient.post("/api/user/update", body, context)
        }
    }

    private fun prefs(context: Context) =
        context.sealedPrefs(PREFS)
}
