package pl.sinusoide.sinuschat.util

import android.content.Context
import pl.sinusoide.sinuschat.crypto.PqSig
import pl.sinusoide.sinuschat.messenger.MessageListenerService
import pl.sinusoide.sinuschat.messenger.MessageRepository
import pl.sinusoide.sinuschat.setup.SetupActivity

object KeyGate {

    internal fun confirmed(stored: String?, current: String?): Boolean =
        !stored.isNullOrEmpty() && !current.isNullOrEmpty() && stored == current

    fun isConfirmed(ctx: Context, hash: String): Boolean {
        val stored = SecurityUtils.verifiedKey(ctx, hash) ?: return false
        val identity = PeerKeyCache.getKey(ctx, hash) ?: return false
        val dsa = PqSig.peerKey(ctx, hash, identity) ?: return false
        return confirmed(stored, SecurityUtils.safetyKey(identity, dsa))
    }

    fun blocks(ctx: Context, hash: String): Boolean =
        hash.isNotEmpty() && PrivacySettings.isKeyGateEnabled(ctx) && !isConfirmed(ctx, hash)

    fun release(ctx: Context) {
        val app = ctx.applicationContext
        pl.sinusoide.sinuschat.pclink.PcLinkHub.refreshChats()
        AppExecutor.io {
            val me = SetupActivity.getUserPhoneHash(app)
            if (me.isEmpty() || pl.sinusoide.sinuschat.crypto.DbKeyManager.isClosed()) return@io
            for (hash in SecurityUtils.heldResends(app)) {
                if (blocks(app, hash)) continue
                val ids = SecurityUtils.takeHeldResend(app, hash)
                if (ids.isNotEmpty()) MessageListenerService.answerResend(app, me, hash, ids)
            }
            MessageRepository.retryPendingOutgoing(app, me)
        }
    }

    fun onConfirmed(ctx: Context, hash: String) {
        try {
            ctx.sendBroadcast(android.content.Intent(PeerKeyCache.ACTION_CHANGED)
                .setPackage(ctx.packageName).putExtra("hash", hash))
        } catch (_: Exception) {}
        if (PrivacySettings.isKeyGateEnabled(ctx)) release(ctx)
    }
}
