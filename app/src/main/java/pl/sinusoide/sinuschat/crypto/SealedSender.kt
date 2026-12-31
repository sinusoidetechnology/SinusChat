package pl.sinusoide.sinuschat.crypto

import android.content.Context
import android.util.Base64
import android.util.Log
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.signal.libsignal.protocol.ecc.ECKeyPair
import org.signal.libsignal.protocol.ecc.ECPrivateKey
import org.signal.libsignal.protocol.ecc.ECPublicKey
import pl.sinusoide.sinuschat.network.ApiClient
import pl.sinusoide.sinuschat.setup.SetupActivity
import pl.sinusoide.sinuschat.util.PeerKeyCache
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

object SealedSender {

    private const val TAG = "SealedSender"
    private const val PREFS = "sealed_state"
    private val JSON_TYPE = "application/json; charset=utf-8".toMediaType()
    private val URGENT_KINDS = setOf("msg", "group_attach", "gcall", "g2_invite", "call")

    private fun b64(b: ByteArray) = Base64.encodeToString(b, Base64.NO_WRAP)

    fun accessKey(profileKey: ByteArray): ByteArray =
        hmac(profileKey, "SinusChat access v1".toByteArray()).copyOf(16)

    private const val VERSION_PQ: Byte = 2
    private val INFO_L1_PQ = "SinusChat sealed v2 L1".toByteArray()
    private val INFO_L2_PQ = "SinusChat sealed v2 L2".toByteArray()

    fun sealRaw(myPriv: ECPrivateKey, myPub: ByteArray, theirPub: ByteArray, inner: ByteArray, theirKem: ByteArray): ByteArray? =
        sealHybrid(myPriv, myPub, theirPub, inner, theirKem)

    private fun kemFor(ctx: Context, to: String, theirId: String): Pair<String, ByteArray>? {
        PqKem.peerKey(ctx, to, theirId)?.let { return theirId to it }
        val fresh = E2EManager.fetchAndCacheKey(ctx, to) ?: return null
        return PqKem.peerKey(ctx, to, fresh)?.let { fresh to it }
    }

    private fun noteNeedsUpdate(ctx: Context, conv: String, to: String) {
        if (conv.isEmpty() || conv.startsWith("g_") || conv.startsWith("group:")) return
        val p = ctx.applicationContext.sealedPrefs("pq_update_notice")
        val now = System.currentTimeMillis()
        if (now - p.getLong(to, 0L) < 24 * 3600_000L) return
        p.edit().putLong(to, now).apply()
        pl.sinusoide.sinuschat.util.LinkLog.addThrottled(ctx, "sealed", "adresat bez kluczy postkwantowych, nie wysyłam")
        pl.sinusoide.sinuschat.messenger.MessageRepository.insertIncomingMessageBlocking(ctx, pl.sinusoide.sinuschat.data.MessageEntity(
            id = "sys_pq_${to.take(12)}_$now",
            conversationId = conv, senderHash = "",
            text = ctx.getString(pl.sinusoide.sinuschat.R.string.pq_peer_outdated_sys),
            timestampMs = now, type = "sys_pq_update",
            isSystemMessage = true, status = pl.sinusoide.sinuschat.data.MessageEntity.STATUS_READ))
    }

    private fun sealHybrid(myPriv: ECPrivateKey, myPub: ByteArray, theirPub: ByteArray, inner: ByteArray, theirKem: ByteArray): ByteArray? {
        val kem = PqKem.encapsulate(theirKem) ?: return null
        val their = ECPublicKey(theirPub)
        val eph = ECKeyPair.generate()
        val ephPub = eph.publicKey.serialize()
        val header = byteArrayOf(VERSION_PQ) + ephPub + kem.ciphertext
        val k1 = hkdf(eph.privateKey.calculateAgreement(their) + kem.secret, theirPub + ephPub, INFO_L1_PQ)
        val c1 = gcmSeal(k1, myPub, header)
        val k2 = hkdf(myPriv.calculateAgreement(their) + kem.secret, header + c1, INFO_L2_PQ)
        val c2 = gcmSeal(k2, inner, header + c1)
        return header + byteArrayOf((c1.size shr 8).toByte(), c1.size.toByte()) + c1 + c2
    }

    private fun openHybrid(ctx: Context, myPriv: ECPrivateKey, myPub: ByteArray, blob: ByteArray): Pair<ByteArray, ByteArray>? {
        val hl = 1 + 33 + PqKem.CT_LEN
        if (blob.size < hl + 2 + 28 + 28) return null
        val header = blob.copyOfRange(0, hl)
        val ephPub = blob.copyOfRange(1, 34)
        val ss = PqKem.decapsulate(ctx, blob.copyOfRange(34, hl)) ?: return null
        val len = ((blob[hl].toInt() and 0xff) shl 8) or (blob[hl + 1].toInt() and 0xff)
        if (len < 28 || hl + 2 + len >= blob.size) return null
        val c1 = blob.copyOfRange(hl + 2, hl + 2 + len)
        val c2 = blob.copyOfRange(hl + 2 + len, blob.size)
        val k1 = hkdf(myPriv.calculateAgreement(ECPublicKey(ephPub)) + ss, myPub + ephPub, INFO_L1_PQ)
        val senderPub = gcmOpen(k1, c1, header) ?: return null
        if (senderPub.size != 33) return null
        val k2 = hkdf(myPriv.calculateAgreement(ECPublicKey(senderPub)) + ss, header + c1, INFO_L2_PQ)
        return gcmOpen(k2, c2, header + c1)?.let { senderPub to it }
    }

    fun openRaw(myPriv: ECPrivateKey, myPub: ByteArray, blob: ByteArray, ctx: Context? = null): Pair<ByteArray, ByteArray>? = try {
        if (blob.isNotEmpty()) runCatching { Log.d(TAG, "Koperta wersja ${blob[0]}") }
        if (blob.isNotEmpty() && blob[0] == VERSION_PQ && ctx != null) openHybrid(ctx, myPriv, myPub, blob) else null
    } catch (_: Exception) { null }

    class GroupSend(val sent: Boolean, val noAccess: Boolean, val createdAt: Long)

    fun postToGroupMember(ctx: Context, groupId: String, to: String, messageId: String, kind: String, payloadB64: String): GroupSend {
        val body = JSONObject()
            .put("conversationId", groupId)
            .put("messageId", messageId)
            .put("kind", kind)
            .put("recipientHash", to)
            .put("payloadB64", payloadB64)
        return when (val o = trySealed(ctx, body, allowGroup = true)) {
            is Outcome.Sent -> GroupSend(true, false, o.json.optLong("createdAt", 0L))
            Outcome.NoAccess, Outcome.Rejected, Outcome.Stale, Outcome.Limited, Outcome.NoPq -> GroupSend(false, true, 0L)
            Outcome.Failed -> GroupSend(false, false, 0L)
        }
    }

    private sealed class Outcome {
        class Sent(val json: JSONObject) : Outcome()
        object NoAccess : Outcome()
        object Rejected : Outcome()
        object Stale : Outcome()
        object Limited : Outcome()
        object NoPq : Outcome()
        object Failed : Outcome()
    }

    class Posted(val json: JSONObject?, val rejected: Boolean)

    fun post(ctx: Context, body: JSONObject, reencrypt: (() -> String?)? = null): JSONObject? = send(ctx, body, reencrypt).json

    fun send(ctx: Context, body: JSONObject, reencrypt: (() -> String?)? = null): Posted {
        var o = trySealed(ctx, body)
        if (o === Outcome.Stale && reencrypt != null) {
            val fresh = try { reencrypt() } catch (_: Exception) { null }
            if (fresh != null) {
                body.put("payloadB64", fresh)
                pl.sinusoide.sinuschat.util.DeliveryTrace.add(ctx,
                    "out ${pl.sinusoide.sinuschat.util.DeliveryTrace.id(body.optString("messageId"))} stale-key reencrypted")
                o = trySealed(ctx, body)
            }
        }
        if (o === Outcome.NoPq) noteNeedsUpdate(ctx, body.optString("conversationId"), body.optString("recipientHash"))
        return Posted((o as? Outcome.Sent)?.json?.put("_sealed", true), o === Outcome.Rejected)
    }

    class MultiResult(val ok: Boolean, val createdAt: Long, val failed: List<String>)

    private const val MULTI_MARK: Byte = 0x4d
    private const val MULTI_CHUNK = 1000

    fun postMulti(ctx: Context, groupId: String, messageId: String, kind: String, payloadB64: String,
                  recipients: List<String>, ephemeral: Boolean = false): MultiResult {
        val me = SetupActivity.getUserPhoneHash(ctx)
        val myPrivBytes = E2EManager.myPrivateKeyBytes(ctx) ?: return MultiResult(false, 0L, recipients)
        val myPub = E2EManager.getMyPublicKey(ctx)?.let { Base64.decode(it, Base64.NO_WRAP) } ?: return MultiResult(false, 0L, recipients)
        val body = try { Base64.decode(payloadB64, Base64.NO_WRAP) } catch (_: Exception) { return MultiResult(false, 0L, recipients) }
        val inner = JSONObject().put("s", me).put("c", groupId).put("k", kind)
            .put("h", sha(body, 64)).toString().toByteArray(Charsets.UTF_8)
        val failed = ArrayList<String>()
        val entries = ArrayList<JSONObject>()
        for (to in recipients.distinct()) {
            if (to == me) continue
            val profileKey = ProfileCrypto.contactKey(ctx, to)
            val cachedId = PeerKeyCache.getKey(ctx, to) ?: E2EManager.fetchAndCacheKey(ctx, to)
            if (profileKey == null || cachedId == null) { failed += to; continue }
            val (theirId, kem) = kemFor(ctx, to, cachedId) ?: run { failed += to; null } ?: continue
            val env = try {
                sealRaw(ECPrivateKey(myPrivBytes), myPub, Base64.decode(theirId, Base64.NO_WRAP), inner, kem)
            } catch (_: Exception) { null } ?: run { failed += to; continue }
            entries += JSONObject().put("to", to).put("ak", b64(accessKey(profileKey)))
                .put("ik", sha(Base64.decode(theirId, Base64.NO_WRAP), 16)).put("env", b64(env))
        }
        if (entries.isEmpty()) return MultiResult(failed.isEmpty(), 0L, failed)
        var createdAt = 0L
        for (chunk in entries.chunked(MULTI_CHUNK)) {
            val req = JSONObject().put("id", messageId).put("bodyB64", payloadB64).put("recipients", org.json.JSONArray(chunk))
            if (ephemeral || kind !in URGENT_KINDS) req.put("urgent", false)
            if (ephemeral) req.put("eph", true)
            val call = Request.Builder().url("${ApiClient.BASE_URL}/api/sealed/multi")
                .post(req.toString().toRequestBody(JSON_TYPE)).build()
            val resp = try {
                ApiClient.httpClient(ctx).newCall(call).execute().use { r ->
                    if (r.isSuccessful) runCatching { JSONObject(r.body?.string().orEmpty()) }.getOrNull() else null
                }
            } catch (e: Exception) { Log.w(TAG, "Paczka: ${e.message}"); null }
                ?: return MultiResult(false, createdAt, failed + chunk.map { it.optString("to") })
            createdAt = maxOf(createdAt, resp.optLong("createdAt", 0L))
            val results = resp.optJSONArray("results") ?: org.json.JSONArray()
            for (i in 0 until results.length()) {
                val r = results.optJSONObject(i) ?: continue
                if (!r.optBoolean("ok")) {
                    failed += r.optString("to")
                    if (r.optString("code") == "no_access") refuse(ctx, r.optString("to"))
                }
            }
        }
        if (failed.isNotEmpty()) pl.sinusoide.sinuschat.util.DeliveryTrace.add(ctx,
            "out ${pl.sinusoide.sinuschat.util.DeliveryTrace.id(messageId)} grp multi failed=${failed.size}")
        return MultiResult(true, createdAt, failed)
    }

    private fun openMulti(myPriv: ECPrivateKey, myPub: ByteArray, blob: ByteArray, ctx: Context): Pair<ByteArray, JSONObject>? {
        if (blob.size < 5 || blob[0] != MULTI_MARK) return null
        val len = ((blob[1].toInt() and 0xff) shl 24) or ((blob[2].toInt() and 0xff) shl 16) or
            ((blob[3].toInt() and 0xff) shl 8) or (blob[4].toInt() and 0xff)
        if (len <= 0 || 5 + len > blob.size) return null
        val env = blob.copyOfRange(5, 5 + len)
        val body = blob.copyOfRange(5 + len, blob.size)
        val (senderId, innerBytes) = openRaw(myPriv, myPub, env, ctx) ?: return null
        val inner = runCatching { JSONObject(String(innerBytes, Charsets.UTF_8)) }.getOrNull() ?: return null
        if (inner.optString("h") != sha(body, 64)) return null
        inner.put("p", b64(body))
        return senderId to inner
    }

    fun sendGroupTyping(ctx: Context, groupId: String, typing: Boolean) {
        val app = ctx.applicationContext
        pl.sinusoide.sinuschat.util.AppExecutor.io {
            val st = pl.sinusoide.sinuschat.messenger.HiddenGroups.cached(app, groupId) ?: return@io
            val others = st.memberHashes() - SetupActivity.getUserPhoneHash(app)
            if (others.isEmpty() || others.size > 29) return@io
            postMulti(app, groupId, java.util.UUID.randomUUID().toString(), if (typing) "typing" else "typing_stop",
                b64("{}".toByteArray()), others, ephemeral = true)
        }
    }

    fun sendTyping(ctx: Context, conversationId: String, to: String, typing: Boolean): Boolean {
        if (conversationId.startsWith("g_") || !canSeal(ctx, to)) return false
        val app = ctx.applicationContext
        val body = JSONObject()
            .put("conversationId", conversationId)
            .put("messageId", java.util.UUID.randomUUID().toString())
            .put("kind", if (typing) "typing" else "typing_stop")
            .put("recipientHash", to)
            .put("payloadB64", b64("{}".toByteArray()))
        pl.sinusoide.sinuschat.util.AppExecutor.io { trySealed(app, body, ephemeral = true) }
        return true
    }

    fun canSeal(ctx: Context, to: String): Boolean =
        to.isNotEmpty() && ProfileCrypto.contactKey(ctx, to) != null && PeerKeyCache.getKey(ctx, to) != null &&
            System.currentTimeMillis() >= refusedUntil(ctx, to)

    fun postCall(ctx: Context, conv: String, to: String, payloadB64: String, persist: Boolean, ttl: Int): Boolean {
        val body = JSONObject()
            .put("conversationId", conv)
            .put("messageId", java.util.UUID.randomUUID().toString())
            .put("kind", pl.sinusoide.sinuschat.call.CallSignal.KIND)
            .put("recipientHash", to)
            .put("payloadB64", payloadB64)
        var o = trySealed(ctx, body, ephemeral = !persist, ttl = ttl)
        if (o === Outcome.Stale) o = trySealed(ctx, body, ephemeral = !persist, ttl = ttl)
        return o is Outcome.Sent
    }

    private fun trySealed(ctx: Context, body: JSONObject, ephemeral: Boolean = false, allowGroup: Boolean = false, ttl: Int = 0,
                          asStranger: Boolean = false): Outcome {
        val conv = body.optString("conversationId")
        val to = body.optString("recipientHash")
        if (conv.isEmpty() || (!allowGroup && (conv.startsWith("g_") || conv.startsWith("group:")))) return Outcome.NoAccess
        val group = conv.startsWith("g_") || conv.startsWith("group:")
        if (to.isEmpty() || pl.sinusoide.sinuschat.util.Notes.isNotes(conv)) return Outcome.NoAccess
        if (!asStranger && System.currentTimeMillis() < refusedUntil(ctx, to)) {
            return if (!asStranger && !group && !ephemeral && ProfileCrypto.contactKey(ctx, to) != null)
                trySealed(ctx, body, ephemeral, allowGroup, ttl, asStranger = true)
            else Outcome.NoAccess
        }
        val profileKey = if (asStranger) null else ProfileCrypto.contactKey(ctx, to)
        val stranger = profileKey == null
        if (stranger && (group || ephemeral)) return Outcome.NoAccess
        val cachedId = PeerKeyCache.getKey(ctx, to)
            ?: (if (stranger) E2EManager.fetchAndCacheKey(ctx, to) else null)
            ?: return Outcome.NoAccess
        val (theirId, kem) = kemFor(ctx, to, cachedId) ?: return Outcome.NoPq
        val me = SetupActivity.getUserPhoneHash(ctx)
        val myPrivBytes = E2EManager.myPrivateKeyBytes(ctx) ?: return Outcome.NoAccess
        val myPub = E2EManager.getMyPublicKey(ctx) ?: return Outcome.NoAccess
        val env = try {
            val inner = JSONObject()
                .put("s", me)
                .put("c", conv)
                .put("k", body.optString("kind", "msg"))
                .put("p", body.optString("payloadB64"))
            sealRaw(ECPrivateKey(myPrivBytes), Base64.decode(myPub, Base64.NO_WRAP),
                Base64.decode(theirId, Base64.NO_WRAP), inner.toString().toByteArray(Charsets.UTF_8), kem)
        } catch (e: Exception) { Log.w(TAG, "Koperta: ${e.message}"); null } ?: return Outcome.NoPq

        val req = JSONObject()
            .put("to", to)
            .put("ak", if (profileKey != null) b64(accessKey(profileKey)) else "")
            .apply { if (stranger) put("stranger", true) }
            .put("id", body.optString("messageId"))
            .put("payloadB64", b64(env))
            .put("ik", sha(Base64.decode(theirId, Base64.NO_WRAP), 16))
        if (ephemeral) req.put("eph", true)
        else if (body.optString("kind", "msg") !in URGENT_KINDS) req.put("urgent", false)
        if (!ephemeral && ttl > 0) req.put("ttl", ttl)
        val call = Request.Builder()
            .url("${ApiClient.BASE_URL}/api/sealed")
            .post(req.toString().toRequestBody(JSON_TYPE))
            .build()
        var staleAccess = false
        val outcome = try {
            ApiClient.httpClient(ctx).newCall(call).execute().use { resp ->
                val s = resp.body?.string().orEmpty()
                when {
                    resp.isSuccessful -> Outcome.Sent(runCatching { JSONObject(s) }.getOrElse { JSONObject() })
                    resp.code == 401 && profileKey != null && !group && !ephemeral -> {
                        staleAccess = true
                        Outcome.NoAccess
                    }
                    resp.code == 401 || resp.code == 403 || resp.code == 404 -> {
                        pl.sinusoide.sinuschat.util.LinkLog.addThrottled(ctx, "sealed", "adresat odrzucił kopertę (${resp.code})")
                        refuse(ctx, to); Outcome.NoAccess
                    }
                    resp.code == 409 -> {
                        pl.sinusoide.sinuschat.util.LinkLog.addThrottled(ctx, "sealed", "nieaktualny klucz adresata, pobieram nowy")
                        try {
                            ApiClient.getObject("/api/user/$to", ctx)?.optString("e2e_public_key")
                                ?.takeIf { it.isNotEmpty() && it != "null" }
                                ?.let { pl.sinusoide.sinuschat.messenger.MessageListenerService.syncPeerKey(ctx, to, it) }
                        } catch (_: Exception) {}
                        Outcome.Stale
                    }
                    resp.code == 426 -> {
                        pl.sinusoide.sinuschat.util.LinkLog.addThrottled(ctx, "sealed", "serwer wymaga koperty postkwantowej (426)")
                        Outcome.NoPq
                    }
                    resp.code == 429 -> {
                        pl.sinusoide.sinuschat.util.LinkLog.addThrottled(ctx, "sealed", "limit kopert (429)")
                        Outcome.Limited
                    }
                    resp.code == 400 || resp.code == 413 -> Outcome.Rejected
                    resp.code in 400..499 -> Outcome.NoAccess
                    else -> {
                        pl.sinusoide.sinuschat.util.LinkLog.addThrottled(ctx, "sealed", "błąd serwera ${resp.code}")
                        Outcome.Failed
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Wysyłka: ${e.message}")
            if (!ephemeral) pl.sinusoide.sinuschat.util.LinkLog.addThrottled(ctx, "sealed", "brak połączenia: ${e.javaClass.simpleName}")
            Outcome.Failed
        }
        if (!staleAccess) return outcome
        pl.sinusoide.sinuschat.util.LinkLog.addThrottled(ctx, "sealed", "stary klucz profilu adresata, wysyłam bez niego")
        ProfileCrypto.requestKey(ctx, to)
        return trySealed(ctx, body, ephemeral, allowGroup, ttl, asStranger = true)
    }

    private fun refusedUntil(ctx: Context, to: String): Long =
        ctx.sealedPrefs(PREFS).getLong("r_" + sha(to), 0L)

    private fun refuse(ctx: Context, to: String) {
        ctx.sealedPrefs(PREFS).edit()
            .putLong("r_" + sha(to), System.currentTimeMillis() + 3600_000L).apply()
    }

    fun forgetRefusal(ctx: Context, hash: String) {
        ctx.sealedPrefs(PREFS).edit().remove("r_" + sha(hash)).apply()
    }

    fun unseal(ctx: Context, frame: JSONObject): JSONObject? {
        val blob = try { Base64.decode(frame.optString("payloadB64"), Base64.NO_WRAP) } catch (_: Exception) { return null }
        val myPrivBytes = E2EManager.myPrivateKeyBytes(ctx) ?: return null
        val myPub = E2EManager.getMyPublicKey(ctx) ?: return null
        val priv = ECPrivateKey(myPrivBytes)
        val pub = Base64.decode(myPub, Base64.NO_WRAP)
        val multi = openMulti(priv, pub, blob, ctx)
        val (senderId, inner) = if (multi != null) multi else {
            val (sid, innerBytes) = openRaw(priv, pub, blob, ctx) ?: return null
            sid to (runCatching { JSONObject(String(innerBytes, Charsets.UTF_8)) }.getOrNull() ?: return null)
        }
        val sender = inner.optString("s").takeIf { Regex("[a-f0-9]{64}").matches(it) } ?: return null
        if (sender == SetupActivity.getUserPhoneHash(ctx)) return null
        if (!identityMatches(ctx, sender, b64(senderId))) {
            Log.w(TAG, "Koperta z cudzym kluczem — odrzucona")
            pl.sinusoide.sinuschat.util.LinkLog.add(ctx, "sealed", "nadawca niezweryfikowany, koperta pominięta")
            return null
        }
        return JSONObject()
            .put("type", "message")
            .put("kind", inner.optString("k", "msg"))
            .put("senderHash", sender)
            .put("conversationId", inner.optString("c"))
            .put("payloadB64", inner.optString("p"))
            .put("id", frame.optString("id").removePrefix("s_"))
            .put("createdAt", frame.optLong("createdAt", System.currentTimeMillis()))
            .put("sealed", true)
    }

    private fun identityMatches(ctx: Context, sender: String, keyB64: String): Boolean {
        if (PeerKeyCache.getKey(ctx, sender) == keyB64) return true
        val fresh = try {
            ApiClient.getObject("/api/user/$sender", ctx)?.optString("e2e_public_key")
        } catch (_: Exception) { null }
        if (fresh.isNullOrEmpty() || fresh == "null" || fresh != keyB64) return false
        pl.sinusoide.sinuschat.messenger.MessageListenerService.syncPeerKey(ctx, sender, fresh)
        return true
    }

    private fun sha(s: String): String = sha(s.toByteArray(), 24)

    private fun sha(b: ByteArray, hexLen: Int): String =
        MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }.take(hexLen)

    private fun hmac(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }

    private fun hkdf(ikm: ByteArray, salt: ByteArray, info: ByteArray): ByteArray {
        val prk = hmac(salt, ikm)
        return hmac(prk, info + byteArrayOf(1)).copyOf(32)
    }

    private fun gcmSeal(key: ByteArray, plain: ByteArray, aad: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"))
        c.updateAAD(aad)
        return c.iv + c.doFinal(plain)
    }

    private fun gcmOpen(key: ByteArray, blob: ByteArray, aad: ByteArray): ByteArray? = try {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, blob.copyOfRange(0, 12)))
        c.updateAAD(aad)
        c.doFinal(blob.copyOfRange(12, blob.size))
    } catch (_: Exception) { null }
}
