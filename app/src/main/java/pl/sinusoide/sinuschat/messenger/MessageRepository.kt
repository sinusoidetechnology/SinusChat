package pl.sinusoide.sinuschat.messenger

import android.content.Context
import android.util.Base64
import android.util.Log
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import org.json.JSONObject
import pl.sinusoide.sinuschat.crypto.E2EManager
import pl.sinusoide.sinuschat.crypto.DbKeyManager
import pl.sinusoide.sinuschat.crypto.sealedPrefs
import pl.sinusoide.sinuschat.data.MessageDao
import pl.sinusoide.sinuschat.data.MessageEntity
import pl.sinusoide.sinuschat.data.SinusChatDatabase
import pl.sinusoide.sinuschat.network.ApiClient
import pl.sinusoide.sinuschat.util.AppExecutor
import pl.sinusoide.sinuschat.util.BlockList
import pl.sinusoide.sinuschat.util.KeyGate
import pl.sinusoide.sinuschat.util.MediaManager
import pl.sinusoide.sinuschat.util.Notes
import pl.sinusoide.sinuschat.util.Translations
import java.util.UUID

object MessageRepository {

    private const val TAG = "MessageRepo"

    private val sending = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    fun claim(messageId: String): Boolean = sending.add(messageId)

    fun release(messageId: String) { sending.remove(messageId) }

    private fun dao(context: Context): MessageDao? {
        return try {
            if (DbKeyManager.isClosed()) null else SinusChatDatabase.getInstance(context).messageDao()
        } catch (e: Exception) { null }
    }

    fun conversationId(hashA: String, hashB: String): String =
        if (hashA < hashB) "${hashA}_${hashB}" else "${hashB}_${hashA}"

    private fun otherHash(convId: String, myHash: String): String? =
        convId.split("_", limit = 2).firstOrNull { it != myHash }?.takeIf { it.isNotEmpty() }

    fun observeMessages(context: Context, conversationId: String): LiveData<List<MessageEntity>> =
        dao(context)?.observeMessages(conversationId) ?: MutableLiveData<List<MessageEntity>>(emptyList())

    fun sendText(
        context: Context,
        conversationId: String,
        myHash: String,
        otherHash: String,
        sharedSecret: ByteArray,
        text: String,
        replyToId: String? = null,
        replyToText: String? = null,
        expiresAtMs: Long? = null,
        translation: Translations.Wire? = null,
        id: String? = null,
        preview: () -> String? = { null }
    ) {
        val base = MessageEntity(
            id = id ?: UUID.randomUUID().toString(),
            conversationId = conversationId,
            senderHash = myHash,
            text = text,
            timestampMs = System.currentTimeMillis(),
            status = MessageEntity.STATUS_PENDING,
            type = MessageEntity.TYPE_TEXT,
            replyToId = replyToId,
            replyToText = replyToText,
            expiresAtMs = expiresAtMs,
            trOrig = translation?.orig,
            trFrom = translation?.from,
            trTo = translation?.to
        )
        AppExecutor.local {
            val entity = Notes.settled(base.copy(preview = preview()))
            dao(context)?.insert(entity)
            if (Notes.isNotes(conversationId)) return@local
            pl.sinusoide.sinuschat.util.DeliveryTrace.add(context, "new ${pl.sinusoide.sinuschat.util.DeliveryTrace.id(entity.id)} ${entity.type}")
            AppExecutor.send { pushToServer(context, entity, sharedSecret, otherHash) }
        }
    }

    fun queueText(
        context: Context,
        conversationId: String,
        myHash: String,
        text: String,
        replyToId: String? = null,
        replyToText: String? = null,
        translation: Translations.Wire? = null,
        preview: () -> String? = { null }
    ) {
        val base = MessageEntity(
            id = UUID.randomUUID().toString(),
            conversationId = conversationId,
            senderHash = myHash,
            text = text,
            timestampMs = System.currentTimeMillis(),
            status = MessageEntity.STATUS_PENDING,
            type = MessageEntity.TYPE_TEXT,
            replyToId = replyToId,
            replyToText = replyToText,
            trOrig = translation?.orig,
            trFrom = translation?.from,
            trTo = translation?.to
        )
        val app = context.applicationContext
        AppExecutor.local {
            val entity = Notes.settled(base.copy(preview = preview()))
            dao(app)?.insert(entity)
            if (Notes.isNotes(conversationId)) return@local
            pl.sinusoide.sinuschat.util.DeliveryTrace.add(app, "new ${pl.sinusoide.sinuschat.util.DeliveryTrace.id(entity.id)} text queued (no key yet)")
            AppExecutor.send { retryPendingOutgoing(app, myHash) }
        }
    }

    fun sendAccount(context: Context, entity: MessageEntity, otherHash: String, sharedSecret: ByteArray?) {
        val app = context.applicationContext
        AppExecutor.local {
            dao(app)?.insert(Notes.settled(entity))
            if (Notes.isNotes(entity.conversationId)) return@local
            pl.sinusoide.sinuschat.util.DeliveryTrace.add(app, "new ${pl.sinusoide.sinuschat.util.DeliveryTrace.id(entity.id)} ${Accounts.wireType(entity)}" +
                if (sharedSecret == null) " queued (no key yet)" else "")
            AppExecutor.send {
                if (sharedSecret == null) retryPendingOutgoing(app, entity.senderHash)
                else pushToServer(app, entity, sharedSecret, otherHash)
            }
        }
    }

    fun sendVoice(
        context: Context,
        conversationId: String,
        myHash: String,
        otherHash: String,
        sharedSecret: ByteArray,
        fileUrl: String,
        fileKey: String,
        durationSeconds: Int,
        localFile: java.io.File? = null
    ) {
        val entity = MessageEntity(
            id             = if (Notes.isNotes(conversationId)) Notes.newId() else java.util.UUID.randomUUID().toString(),
            conversationId = conversationId,
            senderHash     = myHash,
            text           = "",
            timestampMs    = System.currentTimeMillis(),
            status         = MessageEntity.STATUS_PENDING,
            type           = MessageEntity.TYPE_VOICE,
            fileId         = fileUrl,
            fileKey        = fileKey,
            attachmentName = "${durationSeconds}s"
        )
        localFile?.let { MediaManager.keepVoice(context, conversationId, entity.id, it) }
        AppExecutor.local {
            dao(context)?.insert(Notes.settled(entity))
            if (Notes.isNotes(conversationId)) return@local
            pl.sinusoide.sinuschat.util.DeliveryTrace.add(context, "new ${pl.sinusoide.sinuschat.util.DeliveryTrace.id(entity.id)} ${entity.type}")
            AppExecutor.send { pushToServer(context, entity, sharedSecret, otherHash) }
        }
    }

    fun sendNowBlocking(context: Context, entity: MessageEntity, sharedSecret: ByteArray, otherHash: String) {
        dao(context)?.insert(Notes.settled(entity))
        pushToServer(context, entity, sharedSecret, otherHash)
    }

    fun saveNoteVoice(context: Context, myHash: String, durationSeconds: Int, file: java.io.File) =
        sendVoice(context, Notes.ID, myHash, "", ByteArray(0), Notes.LOCAL, "", durationSeconds, file)

    const val RESEND_MARK = "~r"
    const val CAPTION_SUFFIX = "_c"

    fun resendBlocking(context: Context, msg: MessageEntity, sharedSecret: ByteArray, recipientHash: String): Boolean =
        pushToServerClaimed(context, msg, sharedSecret, recipientHash, true) == SendLane.Push.SENT

    fun requestResendBlocking(
        context: Context, conversationId: String, myHash: String, senderHash: String, ids: List<String>
    ) {
        if (ids.isEmpty()) return
        val payload = JSONObject().put("senderHash", myHash).put("ids", org.json.JSONArray(ids))
        sendEvent(context, conversationId, "resend_req", payload, senderHash)
    }

    private fun pushToServer(
        context: Context,
        msg: MessageEntity,
        sharedSecret: ByteArray,
        recipientHash: String
    ) {
        if (Notes.isNotes(msg.conversationId)) return
        SendLane.hold(msg.conversationId) {
            val earlier = SendLane.before(waitingOf(context, msg.conversationId, msg.senderHash), msg.id, msg.timestampMs,
                { it.id }, { it.timestampMs })
            SendLane.drain(earlier + msg) { pushWaiting(context, it, sharedSecret, recipientHash) }
        }
    }

    private fun waitingOf(context: Context, conversationId: String, myHash: String): List<MessageEntity> =
        dao(context)?.getPendingOutgoing(conversationId).orEmpty().filter {
            it.senderHash == myHash && !it.id.startsWith(pl.sinusoide.sinuschat.bt.BtStore.ID_PREFIX)
        }

    private fun pushWaiting(
        context: Context, msg: MessageEntity, sharedSecret: ByteArray, recipientHash: String
    ): SendLane.Push {
        if (!claim(msg.id)) {
            scheduleRetry(context, msg.senderHash)
            return SendLane.Push.WAIT
        }
        try {
            val d = dao(context) ?: return SendLane.Push.WAIT
            if (d.getById(msg.id)?.status != MessageEntity.STATUS_PENDING) return SendLane.Push.SKIP
            return pushToServerClaimed(context, msg, sharedSecret, recipientHash, false)
        } finally { release(msg.id) }
    }

    private fun pushToServerClaimed(
        context: Context,
        msg: MessageEntity,
        sharedSecret: ByteArray,
        recipientHash: String,
        resend: Boolean
    ): SendLane.Push {
        if (Notes.isNotes(msg.conversationId)) return SendLane.Push.SKIP
        if (!ApiClient.isAuthenticated(context)) {
            Log.w("MessageRepo", "Brak JWT — próba rejestracji przed wysłaniem")
            val emailHash = pl.sinusoide.sinuschat.setup.SetupActivity.getUserPhoneHash(context)
            val pubKey    = E2EManager.getMyPublicKey(context)
            val name      = pl.sinusoide.sinuschat.setup.SetupActivity.getUserDisplayName(context)
            if (emailHash.isNotEmpty() && pubKey != null) {
                val reg = ApiClient.post("/api/register", JSONObject().apply {
                    put("emailHash",    emailHash)
                    put("displayName",  pl.sinusoide.sinuschat.crypto.ProfileCrypto.sealName(context, name.ifEmpty { "Użytkownik" }))
                    put("e2ePublicKey", pubKey)
                    put("keyUpdatedAt", E2EManager.getKeyCreatedAt(context))
                    put("deviceId",     pl.sinusoide.sinuschat.util.DeviceId.get(context))
                    ApiClient.getAuthProof(context)?.let { put("authProof", it) }
                    pl.sinusoide.sinuschat.util.LoginLock.attach(context, this)
                }, context)
                val token = reg?.optString("token") ?: ""
                if (token.isNotEmpty()) {
                    ApiClient.saveToken(context, token)
                    Log.d("MessageRepo", "JWT pobrany — wysyłam wiadomość")
                } else {
                    Log.e("MessageRepo", "Nie udało się pobrać JWT — wiadomość zostaje pending")
                    if (!resend) scheduleRetry(context, msg.senderHash)
                    return SendLane.Push.WAIT
                }
            } else {
                Log.e("MessageRepo", "Brak emailHash lub klucza — nie mogę się zarejestrować")
                return SendLane.Push.WAIT
            }
        }
        if (KeyGate.blocks(context, recipientHash)) {
            pl.sinusoide.sinuschat.util.DeliveryTrace.add(context,
                "out ${pl.sinusoide.sinuschat.util.DeliveryTrace.id(msg.id)} key-not-verified wait")
            return SendLane.Push.WAIT
        }
        if (resend) {
            pl.sinusoide.sinuschat.crypto.SignalProtocol.resetSession(context, recipientHash)
        }
        val inner = signalInner(context, msg, resend) ?: return SendLane.Push.SKIP
        val v2 = encryptChecked(context, recipientHash, inner.toString())
        if (v2 == null) {
            Log.w(TAG, "Brak sesji Signal z ${recipientHash.take(8)} — wiadomość czeka")
            pl.sinusoide.sinuschat.util.DeliveryTrace.add(context,
                "out ${pl.sinusoide.sinuschat.util.DeliveryTrace.id(msg.id)} no-signal wait")
            if (!resend) scheduleRetry(context, msg.senderHash)
            return SendLane.Push.WAIT
        }
        val sent = postMessage(context, msg, recipientHash, v2, resend)
        if (sent == SendLane.Push.SENT && !resend) afterSent(context, msg, sharedSecret, recipientHash)
        return sent
    }

    private fun encryptChecked(context: Context, recipientHash: String, plain: String): JSONObject? {
        if (KeyGate.blocks(context, recipientHash)) return null
        val out = pl.sinusoide.sinuschat.crypto.SignalProtocol.encrypt(context, recipientHash, plain.toByteArray(Charsets.UTF_8))
        return out.takeIf { !KeyGate.blocks(context, recipientHash) }
    }

    private fun afterSent(context: Context, msg: MessageEntity, sharedSecret: ByteArray, recipientHash: String) {
        if (msg.type != MessageEntity.TYPE_ATTACHMENT || msg.text.isBlank() || msg.viewOnce) return
        try { pushCaptionCompanion(context, msg, sharedSecret, recipientHash) }
        catch (e: Exception) { Log.w(TAG, "Podpis dla starszych wersji: ${e.message}") }
    }

    private fun pushCaptionCompanion(context: Context, msg: MessageEntity, sharedSecret: ByteArray, recipientHash: String) {
        val companion = msg.copy(id = msg.id + CAPTION_SUFFIX, type = MessageEntity.TYPE_TEXT,
            fileId = null, fileKey = null, attachmentName = null, albumId = null)
        val inner = signalInner(context, companion, false, capOf = msg.id) ?: return
        val payload = encryptChecked(context, recipientHash, inner.toString()) ?: return
        val body = JSONObject()
            .put("conversationId", companion.conversationId)
            .put("messageId", companion.id)
            .put("kind", "msg")
            .put("payloadB64", Base64.encodeToString(payload.toString().toByteArray(Charsets.UTF_8), Base64.NO_WRAP))
            .put("recipientHash", recipientHash)
        pl.sinusoide.sinuschat.crypto.SealedSender.post(context, body)
    }

    private fun videoThumb(context: Context, msg: MessageEntity): pl.sinusoide.sinuschat.util.VideoThumbs.Info? {
        if (msg.viewOnce) return null
        val name = msg.attachmentName ?: return null
        return try {
            pl.sinusoide.sinuschat.util.VideoThumbs.ensure(context, msg.conversationId, msg.id, name)
        } catch (_: Exception) { null }
    }

    private fun signalInner(context: Context, msg: MessageEntity, resend: Boolean, capOf: String? = null): JSONObject? {
        val o = JSONObject()
            .put("senderHash", msg.senderHash)
            .put("type", Accounts.wireType(msg))
            .put("timestamp", msg.timestampMs)
            .put("upk", pl.sinusoide.sinuschat.crypto.ProfileCrypto.myKeyB64(context))
        if (resend) o.put("origId", msg.id)
        if (msg.viewOnce) o.put("viewOnce", true)
        msg.expiresAtMs?.let { o.put("expiresAtMs", it) }
        when (msg.type) {
            MessageEntity.TYPE_ATTACHMENT -> {
                if (msg.fileId.isNullOrEmpty() || msg.fileKey.isNullOrEmpty()) {
                    if (!resend) dao(context)?.updateStatus(msg.id, MessageEntity.STATUS_FAILED)
                    return null
                }
                o.put("fileId", msg.fileId).put("fileKey", msg.fileKey)
                    .put("attachmentName", msg.attachmentName ?: "Załącznik")
                msg.albumId?.let { o.put("albumId", it) }
                videoThumb(context, msg)?.let { pl.sinusoide.sinuschat.util.VideoThumbs.putInto(o, it) }
                if (msg.text.isNotBlank()) {
                    o.put("caption", msg.text)
                    msg.replyToId?.let { o.put("replyToId", it) }
                    msg.replyToText?.let { o.put("replyToText", it) }
                }
            }
            MessageEntity.TYPE_VOICE -> {
                if (msg.fileId.isNullOrEmpty()) {
                    if (!resend) dao(context)?.updateStatus(msg.id, MessageEntity.STATUS_FAILED)
                    return null
                }
                o.put("fileId", msg.fileId).put("attachmentName", msg.attachmentName ?: "0s")
                msg.fileKey?.let { o.put("fileKey", it) }
            }
            else -> {
                o.put("text", Accounts.wireText(context, msg))
                msg.replyToId?.let { o.put("replyToId", it) }
                msg.replyToText?.let { o.put("replyToText", it) }
                wireTranslation(msg)?.let { o.put("tr", it) }
                Accounts.putInto(o, msg)
                capOf?.let { o.put("capOf", it) }
            }
        }
        return o
    }

    fun wireTranslation(msg: MessageEntity): JSONObject? {
        val orig = msg.trOrig ?: return null
        val from = msg.trFrom ?: return null
        val to = msg.trTo ?: return null
        return Translations.toJson(orig, from, to)
    }

    private fun postMessage(
        context: Context, msg: MessageEntity, recipientHash: String, payloadJson: JSONObject, resend: Boolean
    ): SendLane.Push {
        val payloadB64 = Base64.encodeToString(
            payloadJson.toString().toByteArray(Charsets.UTF_8), Base64.NO_WRAP
        )

        val body = JSONObject().apply {
            put("conversationId", msg.conversationId)
            put("messageId", if (resend) msg.id + RESEND_MARK + (System.currentTimeMillis() % 1_000_000) else msg.id)
            put("kind", "msg")
            put("payloadB64", payloadB64)
            put("recipientHash", recipientHash)
        }

        val reencrypt: (() -> String?)? =
            if (!resend && pl.sinusoide.sinuschat.crypto.SignalProtocol.isV2(payloadJson)) {
                {
                    signalInner(context, msg, false)
                        ?.let { encryptChecked(context, recipientHash, it.toString()) }
                        ?.let { Base64.encodeToString(it.toString().toByteArray(Charsets.UTF_8), Base64.NO_WRAP) }
                }
            } else null

        var sent = false
        var cancelled = false
        var rejected = false
        var response: JSONObject? = null
        val backoff = longArrayOf(0L, 1_500L, 4_000L)
        for (attempt in backoff.indices) {
            if (backoff[attempt] > 0) {
                try { Thread.sleep(backoff[attempt]) } catch (_: InterruptedException) { break }
            }
            if (pl.sinusoide.sinuschat.util.DeleteGuard.isCancelled(msg.id) || dao(context)?.getById(msg.id) == null) {
                cancelled = true
                break
            }
            val result = pl.sinusoide.sinuschat.crypto.SealedSender.send(context, body, reencrypt)
            if (result.json != null) { response = result.json; sent = true; break }
            if (result.rejected) { rejected = true; break }
            if (BlockList.isDeleted(context, recipientHash)) break
            Log.w(TAG, "POST /api/message nieudany (próba ${attempt + 1}/${backoff.size}) — ${msg.id}")
        }
        pl.sinusoide.sinuschat.util.DeliveryTrace.add(context, buildString {
            append("out ").append(pl.sinusoide.sinuschat.util.DeliveryTrace.id(msg.id)).append(' ').append(msg.type)
            if (resend) append(" resend")
            if (response == null) append(if (rejected) " rejected" else " fail")
            else {
                append(if (response.optBoolean("_sealed")) " sealed" else " plain")
                append(if (response.optBoolean("deliveredLive")) " live" else " queued")
            }
        })

        if (cancelled) {
            if (dao(context)?.getById(msg.id) != null) {
                pl.sinusoide.sinuschat.util.DeliveryTrace.add(context, "out ${pl.sinusoide.sinuschat.util.DeliveryTrace.id(msg.id)} held-deleting")
                if (!resend) scheduleRetry(context, msg.senderHash)
                return SendLane.Push.SKIP
            }
            pl.sinusoide.sinuschat.util.DeliveryTrace.add(context, "out ${pl.sinusoide.sinuschat.util.DeliveryTrace.id(msg.id)} cancelled-deleted")
            return SendLane.Push.SKIP
        }
        if (resend) {
            if (!sent) Log.w(TAG, "Ponowna wysyłka nieudana — ${msg.id}")
            return if (sent) SendLane.Push.SENT else SendLane.Push.WAIT
        }
        if (!sent && (rejected || BlockList.isDeleted(context, recipientHash))) {
            dao(context)?.updateStatus(msg.id, MessageEntity.STATUS_FAILED)
            return SendLane.Push.SKIP
        }
        if (sent) {
            val serverTs = response?.optLong("createdAt", 0L) ?: 0L
            if (serverTs > 0L) dao(context)?.updateTimestamp(msg.id, serverTs)
            dao(context)?.updateStatus(msg.id, MessageEntity.STATUS_SENT)
            BlockList.clearBlockedByThem(context, recipientHash)
            BlockList.clearDeleted(context, recipientHash)
        } else {
            dao(context)?.updateStatus(msg.id, MessageEntity.STATUS_PENDING)
            scheduleRetry(context, msg.senderHash)
        }
        return if (sent) SendLane.Push.SENT else SendLane.Push.WAIT
    }

    private val retryHandler = android.os.Handler(android.os.Looper.getMainLooper())
    @Volatile private var retryScheduled = false

    fun scheduleRetry(context: Context, myHash: String) {
        if (retryScheduled) return
        retryScheduled = true
        val appCtx = context.applicationContext
        retryHandler.postDelayed({
            retryScheduled = false
            retryPendingOutgoing(appCtx, myHash)
        }, 10_000L)
    }

    fun retryPendingOutgoing(context: Context, myHash: String) {
        retryReceipts(context, myHash)
        AppExecutor.io {
            retryQueuedDeletes(context, myHash)
            val d = dao(context) ?: return@io
            val convIds = d.getConversationsWithPending()
            for (convId in convIds) {
                if (convId.startsWith(pl.sinusoide.sinuschat.bt.BtStore.CONV_PREFIX) || Notes.isNotes(convId)) continue
                if (GroupRepository.isGroup(convId)) {
                    var sent = true
                    val free = SendLane.tryHold(convId) { sent = GroupRepository.sendWaitingBlocking(context, convId, myHash) }
                    if (!free || !sent) scheduleRetry(context, myHash)
                    continue
                }
                val recipientHash = otherHash(convId, myHash) ?: continue
                val pending = waitingOf(context, convId, myHash)
                if (pending.isEmpty() || KeyGate.blocks(context, recipientHash)) continue
                if (BlockList.isDeleted(context, recipientHash)) {
                    for (m in pending) d.updateStatus(m.id, MessageEntity.STATUS_FAILED)
                    continue
                }
                val secret = E2EManager.fetchAndCacheKey(context, recipientHash)
                    ?.let { E2EManager.computeSharedSecret(context, it) }
                    ?: E2EManager.getSharedSecretCached(context, recipientHash)
                    ?: run { scheduleRetry(context, myHash); null }
                    ?: continue
                val free = SendLane.tryHold(convId) {
                    SendLane.drain(waitingOf(context, convId, myHash)) { pushWaiting(context, it, secret, recipientHash) }
                }
                if (!free) scheduleRetry(context, myHash)
            }
        }
    }

    fun setReaction(
        context: Context,
        conversationId: String,
        myHash: String,
        recipientHash: String,
        sharedSecret: ByteArray,
        targetMessageId: String,
        emoji: String?
    ) {
        AppExecutor.chat(conversationId) {
            if (KeyGate.blocks(context, recipientHash)) return@chat
            val d = dao(context) ?: return@chat
            d.getById(targetMessageId)?.let { msg ->
                val current = msg.reactions.toMutableMap()
                if (emoji.isNullOrEmpty()) current.remove(myHash) else current[myHash] = emoji
                d.update(msg.copy(reactions = current))
            }
            if (Notes.isNotes(conversationId)) return@chat
            val payload = JSONObject().put("senderHash", myHash).put("targetMessageId", targetMessageId)
            val v2 = encryptChecked(context, recipientHash, emoji ?: "")
            if (v2 == null) { Log.w(TAG, "Reakcja bez sesji Signal — pominięta"); return@chat }
            mergeInto(payload, v2)
            sendEvent(context, conversationId, "reaction", payload, recipientHash)
        }
    }

    fun sendProfileKeyBlocking(context: Context, myHash: String, peer: String) {
        val plain = JSONObject().put("upk", pl.sinusoide.sinuschat.crypto.ProfileCrypto.myKeyB64(context))
            .toString().toByteArray(Charsets.UTF_8)
        val v2 = pl.sinusoide.sinuschat.crypto.SignalProtocol.encrypt(context, peer, plain) ?: return
        val payload = JSONObject().put("senderHash", myHash)
        mergeInto(payload, v2)
        sendEvent(context, conversationId(myHash, peer), pl.sinusoide.sinuschat.crypto.ProfileCrypto.KIND_KEY, payload, peer)
    }

    fun askProfileKeyBlocking(context: Context, myHash: String, peer: String) {
        val payload = JSONObject().put("senderHash", myHash)
        sendEvent(context, conversationId(myHash, peer), pl.sinusoide.sinuschat.crypto.ProfileCrypto.KIND_KEY_REQUEST, payload, peer)
    }

    fun setPinned(
        context: Context,
        conversationId: String,
        myHash: String,
        recipientHash: String,
        targetMessageId: String,
        pinned: Boolean
    ) {
        AppExecutor.chat(conversationId) {
            val d = dao(context) ?: return@chat
            d.getById(targetMessageId)?.let { d.update(it.copy(pinned = pinned)) }
            val payload = JSONObject().put("senderHash", myHash)
                .put("targetMessageId", targetMessageId).put("pinned", pinned)
            sendEvent(context, conversationId, "pin", payload, recipientHash)
        }
    }

    fun deleteMessageEverywhere(
        context: Context,
        conversationId: String,
        myHash: String,
        recipientHash: String,
        targetMessageId: String
    ) {
        pl.sinusoide.sinuschat.util.DeleteGuard.cancelSend(targetMessageId)
        AppExecutor.chat(conversationId) {
            val captioned = getByIdBlocking(context, targetMessageId)
                ?.let { it.type == MessageEntity.TYPE_ATTACHMENT && it.text.isNotBlank() } == true
            deleteWithMediaBlocking(context, targetMessageId)
            sendDeleteOrQueue(context, conversationId, myHash, recipientHash, targetMessageId)
            if (captioned) sendDeleteOrQueue(context, conversationId, myHash, recipientHash, targetMessageId + CAPTION_SUFFIX)
        }
    }

    private fun sendDeleteOrQueue(context: Context, conversationId: String, myHash: String, recipientHash: String, targetId: String) {
        val payload = JSONObject().put("senderHash", myHash).put("targetMessageId", targetId)
        if (sendEvent(context, conversationId, "delete", payload, recipientHash) == null) {
            pl.sinusoide.sinuschat.util.DeleteGuard.queueDelete(context, conversationId, myHash, recipientHash, targetId)
            scheduleRetry(context, myHash)
        }
    }

    private fun retryQueuedDeletes(context: Context, myHash: String) {
        for ((key, o) in pl.sinusoide.sinuschat.util.DeleteGuard.queuedDeletes(context)) {
            if (o.optString("m") != myHash) { pl.sinusoide.sinuschat.util.DeleteGuard.dropQueued(context, key); continue }
            val payload = JSONObject().put("senderHash", myHash).put("targetMessageId", o.optString("t"))
            if (sendEvent(context, o.optString("c"), "delete", payload, o.optString("r")) != null)
                pl.sinusoide.sinuschat.util.DeleteGuard.dropQueued(context, key)
            else { scheduleRetry(context, myHash); return }
        }
    }

    fun editMessageEverywhere(
        context: Context,
        conversationId: String,
        myHash: String,
        recipientHash: String,
        sharedSecret: ByteArray,
        targetMessageId: String,
        newText: String
    ) {
        AppExecutor.chat(conversationId) {
            if (KeyGate.blocks(context, recipientHash)) return@chat
            val d = dao(context) ?: return@chat
            d.getById(targetMessageId)?.let { d.update(it.copy(text = newText, edited = true,
                trOrig = null, trLocal = null, trFrom = null, trTo = null)) }
            if (Notes.isNotes(conversationId)) return@chat
            val payload = JSONObject().put("senderHash", myHash).put("targetMessageId", targetMessageId)
            val v2 = encryptChecked(context, recipientHash, newText)
            if (v2 == null) { Log.w(TAG, "Edycja bez sesji Signal — pominięta"); return@chat }
            mergeInto(payload, v2)
            sendEvent(context, conversationId, "edit", payload, recipientHash)
        }
    }

    fun applyEditPatchBlocking(context: Context, conversationId: String, senderHash: String,
                               targetMessageId: String, newText: String) {
        val d = dao(context) ?: return
        d.getById(targetMessageId)
            ?.takeIf { it.conversationId == conversationId && it.senderHash == senderHash && !it.isSystemMessage &&
                it.type != MessageEntity.TYPE_ACCOUNT }
            ?.let { d.update(it.copy(text = newText, edited = true,
                trOrig = null, trLocal = null, trFrom = null, trTo = null)) }
    }

    fun sendMovedBlocking(context: Context, conversationId: String, myHash: String, other: String,
                          oldHash: String, sig: String, pqSig: String?): Boolean =
        sendEvent(context, conversationId, pl.sinusoide.sinuschat.util.AccountMove.KIND,
            JSONObject().put("senderHash", myHash).put("oldHash", oldHash).put("sig", sig)
                .apply { if (pqSig != null) put("pqSig", pqSig) }, other) != null

    fun sendKeyHintsBlocking(context: Context, myHash: String) {
        for (other in pl.sinusoide.sinuschat.util.LocalChats.contacts(context, myHash).take(500)) {
            try {
                sendEvent(context, conversationId(myHash, other), "key_hint",
                    JSONObject().put("senderHash", myHash), other)
            } catch (_: Exception) {}
        }
    }

    private fun mergeInto(into: JSONObject, from: JSONObject) {
        for (k in from.keys()) into.put(k, from.get(k))
    }

    private fun sendEvent(
        context: Context,
        conversationId: String,
        kind: String,
        payloadJson: JSONObject,
        recipientHash: String
    ): JSONObject? {
        if (Notes.isNotes(conversationId)) return JSONObject()
        val payloadB64 = Base64.encodeToString(
            payloadJson.toString().toByteArray(Charsets.UTF_8), Base64.NO_WRAP
        )
        val body = JSONObject().apply {
            put("conversationId", conversationId)
            put("messageId", UUID.randomUUID().toString())
            put("kind", kind)
            put("payloadB64", payloadB64)
            put("recipientHash", recipientHash)
        }
        return pl.sinusoide.sinuschat.crypto.SealedSender.post(context, body)
    }

    fun deleteConversation(context: Context, conversationId: String, myHash: String, onDone: (() -> Unit)?) {
        AppExecutor.chat(conversationId) {
            if (HiddenGroups.isHidden(conversationId)) {
                val active = conversationId in HiddenGroups.joined(context) &&
                    HiddenGroups.endedReason(context, conversationId) == null &&
                    pl.sinusoide.sinuschat.util.GroupEnded.reason(context, conversationId) == null
                if (active) try { HiddenGroups.leave(context, conversationId) } catch (_: Exception) {}
                HiddenGroups.forget(context, conversationId)
            } else if (Notes.isNotes(conversationId)) Notes.setEnabled(context, false)
            else try {
                ApiClient.post("/api/conversations/delete", JSONObject().apply {
                    put("conversationId", conversationId)
                }, context)
            } catch (_: Exception) {}
            dao(context)?.clearConversation(conversationId)
            MediaManager.clearConversationMedia(context, conversationId)
            try { pl.sinusoide.sinuschat.util.ConversationCache.remove(context, conversationId) } catch (_: Exception) {}
            pl.sinusoide.sinuschat.util.LocalChats.remove(context, conversationId)
            pl.sinusoide.sinuschat.util.ChatBubbles.forget(context, conversationId)
            if (pl.sinusoide.sinuschat.util.GroupEnded.reason(context, conversationId) != null) {
                pl.sinusoide.sinuschat.util.GroupEnded.clear(context, conversationId)
                pl.sinusoide.sinuschat.crypto.GroupKeyManager.clearGroup(context, conversationId)
            }
            try { androidx.core.app.NotificationManagerCompat.from(context).cancel(conversationId.hashCode()) } catch (_: Exception) {}
            onDone?.invoke()
        }
    }

    fun clearChatLocal(context: Context, conversationId: String, onDone: ((Boolean) -> Unit)? = null) {
        AppExecutor.chat(conversationId) {
            val cleared = try {
                dao(context)?.let { it.clearConversation(conversationId); it.countInConversation(conversationId) == 0 } == true
            } catch (e: Exception) {
                android.util.Log.e("MessageRepository", "Czyszczenie rozmowy nieudane", e); false
            }
            if (cleared) MediaManager.clearConversationMedia(context, conversationId)
            onDone?.let { AppExecutor.main { it(cleared) } }
        }
    }

    fun publishDelivered(context: Context, conversationId: String, myHash: String, uptoMs: Long) {
        if (Notes.isNotes(conversationId)) return
        AppExecutor.io {
            if (queueReceipt(context, conversationId, myHash, uptoMs, 0L)) return@io
            val small = conversationId.startsWith("g_") &&
                pl.sinusoide.sinuschat.util.GroupReceipts.isSmall(context, conversationId)
            if (conversationId.startsWith("g_") && pl.sinusoide.sinuschat.util.GroupReceipts.mayBeSmall(context, conversationId))
                pl.sinusoide.sinuschat.util.GroupReceipts.queue(context, conversationId, myHash, uptoMs, 0L)
            val ok = ApiClient.post("/api/ack", JSONObject().apply {
                put("conversationId", conversationId)
                put("deliveredUpTo", uptoMs)
                if (small) put("noRelay", true)
            }, context) != null
            if (!conversationId.startsWith("g_")) pl.sinusoide.sinuschat.util.DeliveryTrace.add(context,
                "ack out del=${pl.sinusoide.sinuschat.util.DeliveryTrace.time(uptoMs)} plain ${if (ok) "ok" else "fail"}")
            if (!ok && !conversationId.startsWith("g_")) holdReceipt(context, conversationId, myHash, longArrayOf(uptoMs, 0L, 0L))
        }
    }

    private val receiptLock = Any()
    private val pendingReceipts = HashMap<String, LongArray>()
    private var receiptFlushScheduled = false
    private val unsealedConvs = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    fun noteUnsealed(conversationId: String) { unsealedConvs.add(conversationId) }

    private fun sealedPartner(context: Context, conversationId: String, myHash: String): String? {
        if (conversationId.startsWith("g_") || myHash.isEmpty()) return null
        val other = otherHash(conversationId, myHash)?.takeIf { Regex("[a-f0-9]{64}").matches(it) } ?: return null
        if (conversationId != conversationId(myHash, other)) return null
        return other.takeIf { pl.sinusoide.sinuschat.crypto.SealedSender.canSeal(context, it) }
    }

    private fun queueReceipt(context: Context, conversationId: String, myHash: String, delivered: Long, read: Long,
                             disappear: Long = 0L): Boolean {
        sealedPartner(context, conversationId, myHash) ?: return false
        val app = context.applicationContext
        if (alreadySent(app, conversationId, delivered, read, disappear)) return true
        synchronized(receiptLock) {
            val cur = pendingReceipts.getOrPut(conversationId) { longArrayOf(0L, 0L, 0L) }
            cur[0] = maxOf(cur[0], delivered)
            cur[1] = maxOf(cur[1], read)
            cur[2] = maxOf(cur[2], disappear)
            storeReceipt(app, conversationId, cur)
            if (!receiptFlushScheduled) {
                receiptFlushScheduled = true
                retryHandler.postDelayed({ flushReceipts(app, myHash) }, 1_500L)
            }
        }
        return true
    }

    private fun flushReceipts(context: Context, myHash: String) {
        val batch = synchronized(receiptLock) {
            receiptFlushScheduled = false
            pendingReceipts.toMap().also { pendingReceipts.clear() }
        }
        AppExecutor.io {
            var failed = false
            for ((convId, v) in batch) {
                val other = otherHash(convId, myHash)
                if (other == null) {
                    synchronized(receiptLock) { receiptPrefs(context).edit().remove(convId).apply() }
                    continue
                }
                val payload = JSONObject().apply {
                    if (v[0] > 0) put("deliveredUpTo", v[0])
                    if (v[1] > 0) put("readUpTo", v[1])
                    if (v[2] > v[1]) put("disappearUpTo", v[2])
                }
                val body = JSONObject()
                    .put("conversationId", convId)
                    .put("messageId", UUID.randomUUID().toString())
                    .put("kind", "ack")
                    .put("recipientHash", other)
                    .put("payloadB64", Base64.encodeToString(payload.toString().toByteArray(Charsets.UTF_8), Base64.NO_WRAP))
                val sent = pl.sinusoide.sinuschat.crypto.SealedSender.post(context, body) != null
                pl.sinusoide.sinuschat.util.DeliveryTrace.add(context, "ack out del=${pl.sinusoide.sinuschat.util.DeliveryTrace.time(v[0])}" +
                    " read=${pl.sinusoide.sinuschat.util.DeliveryTrace.time(v[1])} ${if (sent) "ok" else "fail"}")
                synchronized(receiptLock) { if (sent) clearStoredReceipt(context, convId, v) }
                if (sent) markSent(context, convId, v[0], v[1])
                if (!sent) failed = true
                if (unsealedConvs.remove(convId)) {
                    ApiClient.post("/api/ack", JSONObject()
                        .put("conversationId", convId)
                        .put("deliveredUpTo", maxOf(v[0], v[1]))
                        .put("noRelay", true), context)
                }
            }
            if (failed) scheduleReceiptRetry(context, myHash)
        }
    }

    private const val RESEND_SAME_RECEIPT_MS = 6 * 3600_000L

    private fun sentPrefs(context: Context) =
        context.sealedPrefs("sinuschat_receipts_sent")

    private fun alreadySent(context: Context, convId: String, delivered: Long, read: Long, disappear: Long): Boolean {
        if (disappear > 0L) return false
        val v = sentPrefs(context).getString(convId, null)?.split(",")?.mapNotNull { it.toLongOrNull() } ?: return false
        if (v.size != 3) return false
        return delivered <= v[0] && read <= v[1] && System.currentTimeMillis() - v[2] < RESEND_SAME_RECEIPT_MS
    }

    private fun markSent(context: Context, convId: String, delivered: Long, read: Long) {
        val p = sentPrefs(context)
        val v = p.getString(convId, null)?.split(",")?.mapNotNull { it.toLongOrNull() }?.takeIf { it.size == 3 }
        val del = maxOf(delivered, v?.get(0) ?: 0L)
        val rd = maxOf(read, v?.get(1) ?: 0L)
        p.edit().putString(convId, "$del,$rd,${System.currentTimeMillis()}").apply()
    }

    private var receiptRetryScheduled = false

    private fun receiptPrefs(context: Context) =
        context.sealedPrefs("sinuschat_receipts")

    private const val RECEIPT_KEEP_MS = 48 * 3600_000L

    private fun readStoredReceipt(raw: Any?): LongArray? =
        (raw as? String)?.split(",")?.mapNotNull { it.toLongOrNull() }?.takeIf { it.size == 4 }?.toLongArray()

    private fun storeReceipt(context: Context, convId: String, v: LongArray) {
        val p = receiptPrefs(context)
        val cur = readStoredReceipt(p.getString(convId, null))
            ?: longArrayOf(0L, 0L, 0L, System.currentTimeMillis())
        val merged = LongArray(4) { if (it == 3) cur[3] else maxOf(cur[it], v[it]) }
        if (!merged.contentEquals(cur)) p.edit().putString(convId, merged.joinToString(",")).apply()
    }

    private fun clearStoredReceipt(context: Context, convId: String, sent: LongArray) {
        val p = receiptPrefs(context)
        val cur = readStoredReceipt(p.getString(convId, null)) ?: return
        if ((0..2).all { cur[it] <= sent[it] }) p.edit().remove(convId).apply()
    }

    private fun holdReceipt(context: Context, convId: String, myHash: String, v: LongArray) {
        val app = context.applicationContext
        synchronized(receiptLock) { storeReceipt(app, convId, v) }
        scheduleReceiptRetry(app, myHash)
    }

    private fun scheduleReceiptRetry(context: Context, myHash: String) {
        val app = context.applicationContext
        synchronized(receiptLock) {
            if (receiptRetryScheduled) return
            receiptRetryScheduled = true
        }
        retryHandler.postDelayed({
            synchronized(receiptLock) { receiptRetryScheduled = false }
            retryReceipts(app, myHash)
        }, 30_000L)
    }

    fun retryReceipts(context: Context, myHash: String) {
        if (myHash.isEmpty()) return
        val app = context.applicationContext
        val stored = receiptPrefs(app).all
        if (stored.isEmpty()) return
        val now = System.currentTimeMillis()
        synchronized(receiptLock) {
            for ((convId, raw) in stored) {
                val v = readStoredReceipt(raw)
                if (v == null || now - v[3] > RECEIPT_KEEP_MS) {
                    receiptPrefs(app).edit().remove(convId).apply()
                    continue
                }
                val cur = pendingReceipts.getOrPut(convId) { longArrayOf(0L, 0L, 0L) }
                for (i in 0..2) cur[i] = maxOf(cur[i], v[i])
            }
            if (!receiptFlushScheduled) {
                receiptFlushScheduled = true
                retryHandler.postDelayed({ flushReceipts(app, myHash) }, 1_500L)
            }
        }
    }

    fun markUndeliveredExpired(context: Context) {
        val me = pl.sinusoide.sinuschat.setup.SetupActivity.getUserPhoneHash(context)
        if (me.isEmpty()) return
        val d = dao(context) ?: return
        val p = context.sealedPrefs("sealed_state")
        val now = System.currentTimeMillis()
        val before = now - 25 * 3600_000L
        val after = maxOf(p.getLong("expiry_checked", 0L), now - 7 * 24 * 3600_000L)
        if (before <= after) return
        val touched = HashSet<String>()
        for (m in d.getSentUndelivered(me, after, before)) {
            if (m.id.startsWith(pl.sinusoide.sinuschat.bt.BtStore.ID_PREFIX)) continue
            d.updateStatus(m.id, MessageEntity.STATUS_UNDELIVERED)
            touched += m.conversationId
        }
        p.edit().putLong("expiry_checked", before).apply()
        for (conv in touched) refreshExpiryNotices(context, conv)
    }

    private const val EXPIRED_PREFIX = "sys_expired_"

    fun onMessageExpired(context: Context, conversationId: String, originalId: String, isGroup: Boolean,
                         delivered: Int, total: Int) {
        if (originalId.isEmpty()) return
        val d = dao(context) ?: return
        val me = pl.sinusoide.sinuschat.setup.SetupActivity.getUserPhoneHash(context)
        val original = d.getById(originalId) ?: return
        if (original.senderHash != me) return
        val other = if (isGroup) "" else conversationId.split("_").firstOrNull { it != me }.orEmpty()
        pl.sinusoide.sinuschat.util.MessageNotifier.showUndelivered(context, conversationId, other,
            if (isGroup && delivered > 0) context.getString(pl.sinusoide.sinuschat.R.string.notif_undelivered_partial, delivered, total)
            else context.getString(pl.sinusoide.sinuschat.R.string.notif_undelivered_text))
        if (isGroup && delivered > 0) {
            if (pl.sinusoide.sinuschat.util.NotificationPrefs.undeliveredNotice(context)) d.insert(MessageEntity(
                id = EXPIRED_PREFIX + originalId, conversationId = conversationId, senderHash = "",
                text = context.getString(pl.sinusoide.sinuschat.R.string.msg_expired_group_partial, delivered, total),
                timestampMs = original.timestampMs + 1, type = MessageEntity.TYPE_EXPIRED_NOTICE,
                isSystemMessage = true, status = MessageEntity.STATUS_READ))
            return
        }
        if (original.status == MessageEntity.STATUS_SENT || original.status == MessageEntity.STATUS_PENDING)
            d.updateStatus(originalId, MessageEntity.STATUS_UNDELIVERED)
        refreshExpiryNotices(context, conversationId)
    }

    fun refreshAllExpiryNotices(context: Context) {
        val d = dao(context) ?: return
        for (conv in d.getConversationsWithExpiryMarks()) refreshExpiryNotices(context, conv)
    }

    fun refreshExpiryNotices(context: Context, conversationId: String) {
        val d = dao(context) ?: return
        val me = pl.sinusoide.sinuschat.setup.SetupActivity.getUserPhoneHash(context)
        if (me.isEmpty() || d.countExpiryMarks(conversationId) == 0) return
        val isGroup = conversationId.startsWith("g_")
        var all = d.getAllForConversationSync(conversationId).sortedBy { it.timestampMs }
        val groupNone = context.getString(pl.sinusoide.sinuschat.R.string.msg_expired_group_none)
        var migrated = false
        val byId = all.associateBy { it.id }
        for (n in all) {
            if (n.type != MessageEntity.TYPE_EXPIRED_NOTICE) continue
            val o = byId[n.id.removePrefix(EXPIRED_PREFIX)] ?: continue
            if (o.senderHash == me && o.status == MessageEntity.STATUS_SENT && (!isGroup || n.text == groupNone)) {
                d.updateStatus(o.id, MessageEntity.STATUS_UNDELIVERED)
                migrated = true
            }
        }
        if (migrated) all = d.getAllForConversationSync(conversationId).sortedBy { it.timestampMs }

        val show = pl.sinusoide.sinuschat.util.NotificationPrefs.undeliveredNotice(context)
        val real = all.filter { !it.isSystemMessage }
        val wanted = HashMap<String, MessageEntity>()
        var run = 0
        for ((i, m) in real.withIndex()) {
            if (m.senderHash != me || m.status != MessageEntity.STATUS_UNDELIVERED) { run = 0; continue }
            run++
            val next = real.getOrNull(i + 1)
            if (next != null && next.senderHash == me && next.status == MessageEntity.STATUS_UNDELIVERED) continue
            if (show) wanted[EXPIRED_PREFIX + m.id] = MessageEntity(
                id = EXPIRED_PREFIX + m.id, conversationId = conversationId, senderHash = "",
                text = context.getString(when {
                    isGroup && run > 1 -> pl.sinusoide.sinuschat.R.string.msg_expired_group_none_many
                    isGroup -> pl.sinusoide.sinuschat.R.string.msg_expired_group_none
                    run > 1 -> pl.sinusoide.sinuschat.R.string.msg_expired_private_many
                    else -> pl.sinusoide.sinuschat.R.string.msg_expired_private
                }),
                timestampMs = m.timestampMs + 1, type = MessageEntity.TYPE_EXPIRED_NOTICE,
                isSystemMessage = true, status = MessageEntity.STATUS_READ)
            run = 0
        }

        val current = all.associateBy { it.id }
        for (n in all) {
            if (n.type != MessageEntity.TYPE_EXPIRED_NOTICE || n.id in wanted) continue
            val o = current[n.id.removePrefix(EXPIRED_PREFIX)]
            if (show && isGroup && o != null && o.status != MessageEntity.STATUS_UNDELIVERED) {
                if (n.timestampMs != o.timestampMs + 1) d.updateTimestamp(n.id, o.timestampMs + 1)
            } else d.deleteById(n.id)
        }
        for (row in wanted.values) {
            val cur = current[row.id]
            if (cur == null || cur.text != row.text || cur.timestampMs != row.timestampMs) d.insert(row)
        }
    }

    fun publishRead(context: Context, conversationId: String, myHash: String, uptoMs: Long) {
        if (uptoMs <= 0L || Notes.isNotes(conversationId)) return
        pl.sinusoide.sinuschat.util.LocalChats.setReadMark(context, conversationId, uptoMs)
        val silentRead = pl.sinusoide.sinuschat.util.PrivacySettings.isReadStatusDisabled(context)
        val disappearing = pl.sinusoide.sinuschat.util.DisappearingMessages.getTtl(context, conversationId) > 0L
        AppExecutor.io {
            if (sealedPartner(context, conversationId, myHash) != null) {
                if (!silentRead) queueReceipt(context, conversationId, myHash, 0L, uptoMs)
                else if (disappearing) queueReceipt(context, conversationId, myHash, 0L, 0L, uptoMs)
                return@io
            }
            if (conversationId.startsWith("g_")) {
                if (pl.sinusoide.sinuschat.util.GroupReceipts.mayBeSmall(context, conversationId)) {
                    if (!silentRead) pl.sinusoide.sinuschat.util.GroupReceipts.queue(context, conversationId, myHash, 0L, uptoMs)
                    else if (disappearing) pl.sinusoide.sinuschat.util.GroupReceipts.queue(context, conversationId, myHash, 0L, 0L, uptoMs)
                }
                return@io
            }
            if (silentRead) return@io
            val ok = ApiClient.post("/api/ack", JSONObject().apply {
                put("conversationId", conversationId)
                put("readUpTo", uptoMs)
            }, context) != null
            pl.sinusoide.sinuschat.util.DeliveryTrace.add(context,
                "ack out read=${pl.sinusoide.sinuschat.util.DeliveryTrace.time(uptoMs)} plain ${if (ok) "ok" else "fail"}")
            if (!ok) holdReceipt(context, conversationId, myHash, longArrayOf(0L, uptoMs, 0L))
        }
    }

    fun applyServerAcks(context: Context, conversationId: String, myHash: String,
                        otherDeliveredUpTo: Long, otherReadUpTo: Long, repair: Boolean) {
        AppExecutor.io {
            val dao = dao(context) ?: return@io
            val delivered = maxOf(otherDeliveredUpTo, otherReadUpTo)
            if (repair && delivered > 0) {
                dao.downgradeToDelivered(conversationId, myHash, otherReadUpTo, delivered)
                dao.downgradeToSent(conversationId, myHash, delivered)
            }
            if (otherDeliveredUpTo > 0) dao.markDeliveredUpTo(conversationId, myHash, otherDeliveredUpTo)
            if (otherReadUpTo > 0) {
                dao.markReadUpTo(conversationId, myHash, otherReadUpTo)
                pl.sinusoide.sinuschat.util.DisappearingMessages
                    .applyOnReadAck(context, conversationId, myHash, otherReadUpTo)
            }
        }
    }

    private const val ACK_PREFS = "sinuschat_acks"
    private const val ACK_REPAIR_KEY = "status_repair_v1"

    fun needsAckRepair(context: Context): Boolean =
        !context.sealedPrefs(ACK_PREFS).getBoolean(ACK_REPAIR_KEY, false)

    fun markAckRepairDone(context: Context) {
        context.sealedPrefs(ACK_PREFS).edit().putBoolean(ACK_REPAIR_KEY, true).apply()
    }

    fun applyDeliveryAck(context: Context, conversationId: String, myHash: String, uptoMs: Long) {
        AppExecutor.io { dao(context)?.markDeliveredUpTo(conversationId, myHash, uptoMs) }
    }

    fun applyDisappearAck(context: Context, conversationId: String, myHash: String, uptoMs: Long) {
        AppExecutor.io { pl.sinusoide.sinuschat.util.DisappearingMessages.applyOnReadAck(context, conversationId, myHash, uptoMs) }
    }

    fun applyReadAck(context: Context, conversationId: String, myHash: String, uptoMs: Long) {
        AppExecutor.io {
            dao(context)?.markReadUpTo(conversationId, myHash, uptoMs)
            pl.sinusoide.sinuschat.util.DisappearingMessages
                .applyOnReadAck(context, conversationId, myHash, uptoMs)
        }
    }

    fun getByIdBlocking(context: Context, id: String): MessageEntity? = dao(context)?.getById(id)
    fun insertIncomingMessageBlocking(context: Context, entity: MessageEntity) {
        val d = dao(context) ?: return
        if (!entity.isSystemMessage && entity.type == MessageEntity.TYPE_TEXT && entity.text.isNotBlank()) {
            try {
                if (d.getById(entity.id) != null) {
                    pl.sinusoide.sinuschat.util.DeliveryTrace.add(context, "in ${pl.sinusoide.sinuschat.util.DeliveryTrace.id(entity.id)} replace same id")
                } else d.findSameText(entity.conversationId, entity.senderHash, entity.text, entity.id,
                    entity.timestampMs - 600_000L, entity.timestampMs + 600_000L)?.let { other ->
                    pl.sinusoide.sinuschat.util.DeliveryTrace.add(context, "in ${pl.sinusoide.sinuschat.util.DeliveryTrace.id(entity.id)} " +
                        "same text as ${pl.sinusoide.sinuschat.util.DeliveryTrace.id(other)} (possible duplicate)")
                }
            } catch (_: Exception) {}
        }
        d.insert(entity)
    }
    fun markStatusBlocking(context: Context, id: String, status: String) {
        dao(context)?.updateStatus(id, status)
    }

    fun applyReactionPatchBlocking(context: Context, conversationId: String, targetId: String, fromHash: String, emoji: String?) {
        val d = dao(context) ?: return
        val msg = d.getById(targetId)?.takeIf { it.conversationId == conversationId } ?: return
        val map = msg.reactions.toMutableMap()
        if (emoji.isNullOrEmpty()) map.remove(fromHash) else map[fromHash] = emoji
        d.update(msg.copy(reactions = map))
    }

    fun applyPinPatchBlocking(context: Context, conversationId: String, targetId: String, pinned: Boolean) {
        val d = dao(context) ?: return
        val msg = d.getById(targetId)?.takeIf { it.conversationId == conversationId } ?: return
        d.update(msg.copy(pinned = pinned))
    }

    fun applyDeletePatchBlocking(context: Context, conversationId: String, senderHash: String, targetId: String) {
        pl.sinusoide.sinuschat.util.DeleteGuard.tombstone(context, conversationId, senderHash, targetId)
        val msg = dao(context)?.getById(targetId) ?: return
        if (msg.conversationId != conversationId) return
        if (msg.senderHash != senderHash || msg.isSystemMessage) return
        deleteWithMediaBlocking(context, targetId)
        try { pl.sinusoide.sinuschat.util.MessageNotifier.onMessageDeleted(context, msg) } catch (_: Exception) {}
    }

    fun deleteWithMediaBlocking(context: Context, messageId: String) {
        val d = dao(context) ?: return
        val msg = try { d.getById(messageId) } catch (_: Exception) { null }
        if (msg != null) {
            try { MediaManager.deleteMessageMedia(context, msg.conversationId, msg.id) } catch (_: Exception) {}
        }
        try { MediaManager.voiceCacheFile(context, messageId).delete() } catch (_: Exception) {}
        d.deleteById(messageId)
        msg?.let { pl.sinusoide.sinuschat.pclink.PcLinkHub.onMessagesDeleted(it.conversationId, listOf(it.id)) }
    }

    fun insertSystemMessage(
        context: Context,
        conversationId: String,
        text: String,
        kind: String,
        atMs: Long = System.currentTimeMillis()
    ) {
        try {
            val entity = MessageEntity(
                id = java.util.UUID.randomUUID().toString(),
                conversationId = conversationId,
                senderHash = "system",
                text = text,
                timestampMs = atMs,
                status = MessageEntity.STATUS_READ,
                type = MessageEntity.TYPE_TEXT,
                fileId = kind,
                isSystemMessage = true
            )
            dao(context)?.insert(entity)
        } catch (_: Exception) {}
    }
}
