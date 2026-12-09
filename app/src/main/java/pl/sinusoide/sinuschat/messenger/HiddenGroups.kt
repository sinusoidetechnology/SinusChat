package pl.sinusoide.sinuschat.messenger

import android.content.Context
import android.util.Base64
import android.util.Log
import com.google.crypto.tink.subtle.Ed25519Sign
import com.google.crypto.tink.subtle.Ed25519Verify
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import pl.sinusoide.sinuschat.crypto.E2EManager
import pl.sinusoide.sinuschat.crypto.GroupMeta
import pl.sinusoide.sinuschat.crypto.ProfileCrypto
import pl.sinusoide.sinuschat.crypto.SecurePrefs
import pl.sinusoide.sinuschat.network.ApiClient
import pl.sinusoide.sinuschat.setup.SetupActivity
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

object HiddenGroups {

    private const val TAG = "HiddenGroups"
    private const val PREFS = "hidden_groups"
    private const val MEMBER_LABEL = "SinusChat g2 member v1|"
    private const val PQ_LABEL = "SinusChat g2 pq v1"
    private val JSON_TYPE = "application/json; charset=utf-8".toMediaType()
    private val ID_RE = Regex("^g_[0-9a-f]{32}$")
    private val lock = Any()

    const val ROLE_MEMBER = 0
    const val ROLE_ADMIN = 1
    const val ROLE_OWNER = 2
    const val KIND_GROUP = "group"
    const val KIND_CUSTOM = "custom"
    const val KIND_COMMUNITY = "community"

    class Member(val id: String, val key: String, var role: Int, var hash: String? = null, var profileKey: String? = null)

    class State(
        val groupId: String,
        var kind: String = KIND_GROUP,
        var perms: JSONObject = JSONObject(),
        var seq: Int = 0,
        var max: Int = 250,
        val members: MutableMap<String, Member> = LinkedHashMap(),
        var info: JSONObject = JSONObject(),
        val keys: MutableMap<String, String> = HashMap(),
        val colors: MutableMap<String, String> = HashMap(),
        var lastKick: Int = 0,
        var dissolved: Boolean = false,
    ) {
        fun memberHashes(): List<String> = members.values.mapNotNull { it.hash }
        fun roleOf(hash: String): Int? = members.values.firstOrNull { it.hash == hash }?.role
        fun name(): String = info.optString("name")
        fun perm(key: String): Boolean = perms.optBoolean(key, true)
    }

    fun isHidden(id: String?): Boolean = id != null && ID_RE.matches(id)

    fun joined(ctx: Context): Set<String> = try {
        prefs(ctx).getStringSet("joined", emptySet())?.toSet() ?: emptySet()
    } catch (_: Exception) { emptySet() }

    private fun setJoined(ctx: Context, groupId: String, on: Boolean) = synchronized(lock) {
        val cur = joined(ctx).toMutableSet()
        if (on) cur.add(groupId) else cur.remove(groupId)
        prefs(ctx).edit().putStringSet("joined", cur).apply()
        GroupVault.schedulePush(ctx)
    }

    fun seedB64(ctx: Context, groupId: String): String? = prefs(ctx).getString("seed_$groupId", null)

    fun restore(ctx: Context, groupId: String, master: ByteArray, seed: ByteArray) {
        GroupMeta.saveProfileKey(ctx, groupId, master)
        prefs(ctx).edit().putString("seed_$groupId", b64(seed)).remove("state_$groupId").remove("lost_sent_$groupId").commit()
        pl.sinusoide.sinuschat.util.GroupEnded.clear(ctx, groupId)
        setJoined(ctx, groupId, true)
        val st = sync(ctx, groupId)
        val reason = endedReason(ctx, groupId)
        if (reason != null) pl.sinusoide.sinuschat.util.GroupEnded.mark(ctx, groupId, reason)
        if (st != null && reason == null) {
            refreshSelf(ctx, groupId)
            val now = sync(ctx, groupId) ?: st
            applyProfileKeys(ctx, now)
            pl.sinusoide.sinuschat.util.GroupRoster.reconcile(ctx, groupId, now.memberHashes())
            val me = SetupActivity.getUserPhoneHash(ctx)
            if ((now.memberHashes() - me).isNotEmpty()) {
                try {
                    pl.sinusoide.sinuschat.crypto.GroupKeyManager.distributeMyKey(ctx, groupId, me, now.memberHashes())
                } catch (e: Exception) { Log.w(TAG, "Klucz po odtworzeniu: ${e.message}") }
            }
        }
        ctx.sendBroadcast(android.content.Intent("pl.sinusoide.sinuschat.REFRESH_CONVERSATIONS").setPackage(ctx.packageName))
    }

    const val KIND_LOST = "g2_lost"
    private const val LOST_GAP_MS = 24L * 60 * 60 * 1000

    fun reportLost(ctx: Context, groupId: String, to: String) {
        if (to.isEmpty() || GroupMeta.profileKey(ctx, groupId) != null || !GroupVault.settled(ctx)) return
        val me = SetupActivity.getUserPhoneHash(ctx).ifEmpty { return }
        if (to == me) return
        val p = prefs(ctx)
        val now = System.currentTimeMillis()
        synchronized(lock) {
            if (now - p.getLong("lost_sent_$groupId", 0L) < LOST_GAP_MS) return
            p.edit().putLong("lost_sent_$groupId", now).commit()
        }
        val inner = JSONObject().put("g", groupId).toString().toByteArray(Charsets.UTF_8)
        val payload = pl.sinusoide.sinuschat.crypto.SignalProtocol.encrypt(ctx, to, inner) ?: return
        val body = JSONObject()
            .put("conversationId", MessageRepository.conversationId(me, to))
            .put("messageId", java.util.UUID.randomUUID().toString())
            .put("kind", KIND_LOST)
            .put("recipientHash", to)
            .put("payloadB64", b64(payload.toString().toByteArray(Charsets.UTF_8)))
        pl.sinusoide.sinuschat.crypto.SealedSender.post(ctx, body)
    }

    fun onLost(ctx: Context, from: String, groupId: String) {
        if (groupId !in joined(ctx) || endedReason(ctx, groupId) != null) return
        val st = fresh(ctx, groupId) ?: return
        if (st.roleOf(from) == null) return
        prefs(ctx).edit().putBoolean("lost_${groupId}_$from", true).apply()
        val me = SetupActivity.getUserPhoneHash(ctx)
        val canAdd = (st.roleOf(me) ?: 0) >= ROLE_ADMIN
        val name = pl.sinusoide.sinuschat.util.GroupSystemMessages.nameOf(ctx, from)
        val text = ctx.getString(if (canAdd) pl.sinusoide.sinuschat.R.string.group_member_lost_admin
            else pl.sinusoide.sinuschat.R.string.group_member_lost, name)
        val day = System.currentTimeMillis() / LOST_GAP_MS
        pl.sinusoide.sinuschat.util.GroupSystemMessages.insert(ctx, groupId, text,
            idSuffix = "g2lost_${groupId.takeLast(12)}_${from.take(12)}_$day", type = "sys_group_change")
        ctx.sendBroadcast(android.content.Intent(ChatActivity.GROUP_SETTINGS_CHANGED).setPackage(ctx.packageName)
            .putExtra("groupId", groupId))
    }

    fun isLost(ctx: Context, groupId: String, hash: String): Boolean =
        prefs(ctx).getBoolean("lost_${groupId}_$hash", false)

    fun readd(ctx: Context, groupId: String, hash: String): Boolean {
        if (cached(ctx, groupId)?.roleOf(hash) != null && !remove(ctx, groupId, hash, ban = false)) return false
        pl.sinusoide.sinuschat.crypto.SignalProtocol.markGroupRotation(ctx, groupId)
        val ok = invitePerson(ctx, groupId, hash)
        if (ok) prefs(ctx).edit().remove("lost_${groupId}_$hash").apply()
        sync(ctx, groupId)
        return ok
    }

    fun rows(ctx: Context): List<JSONObject> = joined(ctx).mapNotNull { id ->
        val st = cached(ctx, id) ?: return@mapNotNull null
        if (st.dissolved) return@mapNotNull null
        JSONObject().put("id", id).put("is_group", true)
            .put("group_name", st.name().ifEmpty { ctx.getString(pl.sinusoide.sinuschat.R.string.group) })
            .put("group_avatar_color", st.info.optString("color", "#5288C1"))
            .put("avatar_url", st.info.optString("avatar").ifEmpty { null } ?: JSONObject.NULL)
            .put("other_hash", JSONObject.NULL)
            .put("unread_count", 0)
            .put("last_message_at", 0L)
    }

    fun endedReason(ctx: Context, groupId: String): String? {
        val st = cached(ctx, groupId) ?: return null
        if (st.dissolved) return pl.sinusoide.sinuschat.util.GroupEnded.DELETED
        val me = myId(ctx, groupId) ?: return null
        if (st.seq > 0 && st.members.isNotEmpty() && me !in st.members) return pl.sinusoide.sinuschat.util.GroupEnded.KICKED
        return null
    }

    private val lastSync = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private const val SYNC_FRESH_MS = 30_000L

    fun fresh(ctx: Context, groupId: String): State? {
        val now = System.currentTimeMillis()
        if (now - (lastSync[groupId] ?: 0L) < SYNC_FRESH_MS) cached(ctx, groupId)?.let { return it }
        return sync(ctx, groupId) ?: cached(ctx, groupId)
    }

    fun newId(): String {
        val b = ByteArray(16).also { SecureRandom().nextBytes(it) }
        return "g_" + b.joinToString("") { "%02x".format(it) }
    }

    private fun prefs(ctx: Context) = SecurePrefs.get(ctx, PREFS)

    private fun b64(b: ByteArray) = Base64.encodeToString(b, Base64.NO_WRAP)
    private fun unb64(s: String) = Base64.decode(s, Base64.NO_WRAP)

    private fun hmacHex(key: ByteArray, data: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }

    fun sha256Hex(data: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }

    fun master(ctx: Context, groupId: String): ByteArray? = GroupMeta.profileKey(ctx, groupId)

    fun memberId(master: ByteArray, accountHash: String): String = hmacHex(master, MEMBER_LABEL + accountHash)

    private fun seed(ctx: Context, groupId: String): ByteArray = synchronized(lock) {
        val p = prefs(ctx)
        p.getString("seed_$groupId", null)?.let { return unb64(it) }
        val s = ByteArray(32).also { SecureRandom().nextBytes(it) }
        p.edit().putString("seed_$groupId", b64(s)).commit()
        s
    }

    private val pqKeys = java.util.concurrent.ConcurrentHashMap<String, Pair<ByteArray, ByteArray>>()

    private fun pqKey(ctx: Context, groupId: String): Pair<ByteArray, ByteArray> {
        val s = seed(ctx, groupId)
        val tag = sha256Hex(s)
        pqKeys[tag]?.let { return it }
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(s, "HmacSHA256"))
        val pair = pl.sinusoide.sinuschat.crypto.PqSig.fromSeed(mac.doFinal(PQ_LABEL.toByteArray(Charsets.UTF_8)))
        pqKeys[tag] = pair
        return pair
    }

    fun myKey(ctx: Context, groupId: String): String =
        b64(Ed25519Sign.KeyPair.newKeyPairFromSeed(seed(ctx, groupId)).publicKey) + "." + b64(pqKey(ctx, groupId).first)

    private fun sign(ctx: Context, groupId: String, text: String): String {
        val data = text.toByteArray(Charsets.UTF_8)
        val ed = b64(Ed25519Sign(seed(ctx, groupId)).sign(data))
        val pq = pl.sinusoide.sinuschat.crypto.PqSig.signRaw(pqKey(ctx, groupId).second, data)?.let { b64(it) }.orEmpty()
        return "$ed.$pq"
    }

    private fun verify(keyB64: String, text: String, sigB64: String): Boolean = try {
        val k = keyB64.split('.')
        val s = sigB64.split('.')
        if (k.size != 2 || s.size != 2) false
        else {
            val data = text.toByteArray(Charsets.UTF_8)
            Ed25519Verify(unb64(k[0])).verify(unb64(s[0]), data)
            pl.sinusoide.sinuschat.crypto.PqSig.verifyRaw(unb64(k[1]), data, unb64(s[1]))
        }
    } catch (_: Exception) { false }

    fun seal(master: ByteArray, json: JSONObject): String? =
        E2EManager.encrypt(json.toString(), master)?.let { b64(it.toByteArray(Charsets.UTF_8)) }

    fun open(master: ByteArray, enc: String?): JSONObject? {
        if (enc.isNullOrEmpty()) return null
        return try {
            E2EManager.decrypt(String(unb64(enc), Charsets.UTF_8), master)?.let { JSONObject(it) }
        } catch (_: Exception) { null }
    }

    private fun entryText(groupId: String, o: String, enc: String?) = "g2|$groupId|$o|${enc.orEmpty()}"

    private fun entry(ctx: Context, groupId: String, op: JSONObject, enc: String?): JSONObject {
        val o = op.toString()
        return JSONObject().put("o", o).apply { if (enc != null) put("enc", enc) }
            .put("sig", sign(ctx, groupId, entryText(groupId, o, enc)))
    }

    private fun dParam(payload: JSONObject) = b64(payload.toString().toByteArray(Charsets.UTF_8))

    class Reply(val code: Int, val json: JSONObject?)

    private val lastTs = java.util.concurrent.atomic.AtomicLong(0)

    private fun nextTs(): Long {
        val now = System.currentTimeMillis()
        return lastTs.updateAndGet { prev -> if (now > prev) now else prev + 1 }
    }

    private fun post(ctx: Context, path: String, payload: JSONObject, groupId: String?, member: String?): Reply {
        val d = dParam(payload)
        val builder = Request.Builder().url("${ApiClient.BASE_URL}$path")
            .post(JSONObject().put("d", d).toString().toRequestBody(JSON_TYPE))
        if (groupId != null && member != null) {
            val ts = nextTs()
            builder.header("x-g2-member", member).header("x-g2-ts", ts.toString())
                .header("x-g2-sig", sign(ctx, groupId, "POST $path $ts $d"))
        }
        return try {
            groupClient(ctx).newCall(builder.build()).execute().use { resp ->
                Reply(resp.code, resp.body?.string()?.let { runCatching { JSONObject(it) }.getOrNull() })
            }
        } catch (e: Exception) {
            Log.w(TAG, "$path: ${e.message}")
            Reply(0, null)
        }
    }

    @Volatile private var groupHttp: Pair<okhttp3.OkHttpClient, okhttp3.OkHttpClient>? = null

    private fun groupClient(ctx: Context): okhttp3.OkHttpClient {
        val base = ApiClient.httpClient(ctx)
        groupHttp?.let { (b, g) -> if (b === base) return g }
        val g = base.newBuilder()
            .connectionPool(okhttp3.ConnectionPool(2, 20, java.util.concurrent.TimeUnit.SECONDS))
            .build()
        groupHttp = base to g
        return g
    }

    private fun myId(ctx: Context, groupId: String): String? {
        val m = master(ctx, groupId) ?: return null
        val me = SetupActivity.getUserPhoneHash(ctx).ifEmpty { return null }
        return memberId(m, me)
    }

    private fun idText(groupId: String, memberId: String, key: String) = "g2id|$groupId|$memberId|$key"

    private fun selfRecord(ctx: Context, groupId: String, memberId: String): JSONObject {
        val rec = JSONObject().put("h", SetupActivity.getUserPhoneHash(ctx)).put("pk", ProfileCrypto.myKeyB64(ctx))
            .put("c", pl.sinusoide.sinuschat.util.AvatarHelper.getMyColor(ctx))
        val text = idText(groupId, memberId, myKey(ctx, groupId)).toByteArray(Charsets.UTF_8)
        E2EManager.myPrivateKeyBytes(ctx)?.let { priv ->
            val sig = org.signal.libsignal.protocol.ecc.ECPrivateKey(priv).calculateSignature(text)
            rec.put("s", b64(sig))
        }
        pl.sinusoide.sinuschat.crypto.PqSig.sign(ctx, text)?.let { rec.put("ps", b64(it)) }
        return rec
    }

    private fun identityOk(ctx: Context, groupId: String, memberId: String, key: String, rec: JSONObject): Boolean {
        val h = rec.optString("h").ifEmpty { return false }
        val sig = rec.optString("s").ifEmpty { return false }
        val pub = if (h == SetupActivity.getUserPhoneHash(ctx)) E2EManager.getMyPublicKey(ctx)
            else pl.sinusoide.sinuschat.util.PeerKeyCache.getKey(ctx, h) ?: E2EManager.fetchAndCacheKey(ctx, h)
        pub ?: return false
        val text = idText(groupId, memberId, key).toByteArray(Charsets.UTF_8)
        val classical = try {
            org.signal.libsignal.protocol.ecc.ECPublicKey(unb64(pub)).verifySignature(text, unb64(sig))
        } catch (_: Exception) { false }
        if (!classical) return false
        if (h == SetupActivity.getUserPhoneHash(ctx)) return true
        val dsa = pl.sinusoide.sinuschat.crypto.PqSig.peerKey(ctx, h, pub)
            ?: run { E2EManager.fetchAndCacheKey(ctx, h); pl.sinusoide.sinuschat.crypto.PqSig.peerKey(ctx, h, pub) }
            ?: return false
        val ps = rec.optString("ps").ifEmpty { return false }
        return try { pl.sinusoide.sinuschat.crypto.PqSig.verifyRaw(dsa, text, unb64(ps)) } catch (_: Exception) { false }
    }

    fun create(ctx: Context, kind: String, info: JSONObject, perms: JSONObject?, memberHashes: List<String>,
               groupId: String = newId(), master: ByteArray = GroupMeta.newKey()): String? {
        GroupMeta.saveProfileKey(ctx, groupId, master)
        val me = SetupActivity.getUserPhoneHash(ctx)
        val myMember = memberId(master, me)
        val op = JSONObject().put("t", "info").put("m", myMember).put("k", myKey(ctx, groupId))
        val enc = seal(master, JSONObject(info.toString()).put("owner", selfRecord(ctx, groupId, myMember))) ?: return null
        val body = JSONObject().put("id", groupId).put("kind", kind).put("m", myMember).put("k", myKey(ctx, groupId))
            .put("entry", entry(ctx, groupId, op, enc)).apply { if (perms != null) put("perms", perms) }
        val r = post(ctx, "/api/g2/create", body, null, null)
        if (r.json?.optBoolean("ok") != true) {
            GroupMeta.forget(ctx, groupId)
            return null
        }
        setJoined(ctx, groupId, true)
        sync(ctx, groupId)
        for (h in memberHashes.distinct().filter { it != me }) {
            if (!invitePerson(ctx, groupId, h)) Log.w(TAG, "Nie zaproszono członka przy tworzeniu")
        }
        return groupId
    }

    const val KIND_INVITE = "g2_invite"

    fun invitePerson(ctx: Context, groupId: String, hash: String): Boolean {
        val master = master(ctx, groupId) ?: return false
        val me = SetupActivity.getUserPhoneHash(ctx)
        if ((cached(ctx, groupId)?.roleOf(me) ?: 0) >= ROLE_ADMIN) {
            change(ctx, groupId, JSONObject().put("t", "unban").put("m", memberId(master, hash)), null, notify = false)
        }
        val secret = newInvite(ctx, groupId, once = true) ?: return false
        val st = cached(ctx, groupId)
        val inner = JSONObject().put("g", groupId).put("mk", b64(master)).put("s", secret)
            .put("kind", st?.kind ?: KIND_GROUP).put("n", st?.name().orEmpty())
        val payload = pl.sinusoide.sinuschat.crypto.SignalProtocol.encrypt(ctx, hash, inner.toString().toByteArray(Charsets.UTF_8))
            ?: return false
        val body = JSONObject()
            .put("conversationId", MessageRepository.conversationId(me, hash))
            .put("messageId", java.util.UUID.randomUUID().toString())
            .put("kind", KIND_INVITE)
            .put("recipientHash", hash)
            .put("payloadB64", b64(payload.toString().toByteArray(Charsets.UTF_8)))
        return pl.sinusoide.sinuschat.crypto.SealedSender.post(ctx, body) != null
    }

    const val KIND_SYNC = "g2_sync"

    const val ERR_OFFLINE = "offline"
    const val ERR_DENIED = "denied"
    @Volatile var lastError: String? = null

    private val changeLocks = java.util.concurrent.ConcurrentHashMap<String, Any>()

    fun change(ctx: Context, groupId: String, op: JSONObject, enc: String?, notify: Boolean = true,
               extra: List<String> = emptyList()): Boolean = synchronized(changeLocks.getOrPut(groupId) { Any() }) {
        changeLocked(ctx, groupId, op, enc, notify, extra)
    }

    private fun changeLocked(ctx: Context, groupId: String, op: JSONObject, enc: String?, notify: Boolean,
                             extra: List<String>): Boolean {
        lastError = null
        val me = myId(ctx, groupId) ?: return false
        val t0 = System.currentTimeMillis()
        sync(ctx, groupId)
        if ((lastSync[groupId] ?: 0L) < t0) { lastError = ERR_OFFLINE; return false }
        val before = cached(ctx, groupId)?.memberHashes().orEmpty()
        val r = post(ctx, "/api/g2/$groupId/change", entry(ctx, groupId, op, enc), groupId, me)
        if (r.code == 404) markGone(ctx, groupId)
        if (r.code == 0) lastError = ERR_OFFLINE
        else if (r.code in 400..499) lastError = ERR_DENIED
        val ok = r.json?.optBoolean("ok") == true
        if (ok && notify) {
            val targets = (before + extra).distinct() - SetupActivity.getUserPhoneHash(ctx)
            if (targets.isNotEmpty()) {
                pl.sinusoide.sinuschat.crypto.SealedSender.postMulti(ctx, groupId, java.util.UUID.randomUUID().toString(),
                    KIND_SYNC, b64("{}".toByteArray()), targets)
            }
        }
        return ok
    }

    fun remove(ctx: Context, groupId: String, hash: String, ban: Boolean): Boolean {
        val master = master(ctx, groupId) ?: return false
        return change(ctx, groupId, JSONObject().put("t", "remove").put("m", memberId(master, hash)).put("ban", ban), null,
            extra = listOf(hash))
    }

    fun onSyncNotice(ctx: Context, groupId: String) {
        if (groupId !in joined(ctx)) return
        val st = sync(ctx, groupId)
        val reason = endedReason(ctx, groupId)
        if (reason != null) pl.sinusoide.sinuschat.util.GroupEnded.mark(ctx, groupId, reason)
        else if (st != null && st.memberHashes().isNotEmpty()) {
            applyProfileKeys(ctx, st)
            pl.sinusoide.sinuschat.util.GroupRoster.reconcile(ctx, groupId, st.memberHashes())
        }
        ctx.sendBroadcast(android.content.Intent("pl.sinusoide.sinuschat.REFRESH_CONVERSATIONS").setPackage(ctx.packageName))
        ctx.sendBroadcast(android.content.Intent(ChatActivity.GROUP_SETTINGS_CHANGED).setPackage(ctx.packageName)
            .putExtra("groupId", groupId))
    }

    fun leave(ctx: Context, groupId: String): Boolean {
        val me = myId(ctx, groupId) ?: return false
        return change(ctx, groupId, JSONObject().put("t", "remove").put("m", me), null)
    }

    fun setRole(ctx: Context, groupId: String, hash: String, admin: Boolean): Boolean {
        val master = master(ctx, groupId) ?: return false
        return change(ctx, groupId, JSONObject().put("t", "role").put("m", memberId(master, hash))
            .put("r", if (admin) ROLE_ADMIN else ROLE_MEMBER), null)
    }

    fun setPerms(ctx: Context, groupId: String, perms: JSONObject): Boolean =
        change(ctx, groupId, JSONObject().put("t", "perms").put("p", perms), null)

    fun setInfo(ctx: Context, groupId: String, info: JSONObject): Boolean {
        val master = master(ctx, groupId) ?: return false
        return change(ctx, groupId, JSONObject().put("t", "info"), seal(master, info))
    }

    fun refreshSelf(ctx: Context, groupId: String): Boolean {
        val master = master(ctx, groupId) ?: return false
        val me = myId(ctx, groupId) ?: return false
        return change(ctx, groupId, JSONObject().put("t", "me").put("k", myKey(ctx, groupId)), seal(master, selfRecord(ctx, groupId, me)))
    }

    fun dissolve(ctx: Context, groupId: String): Boolean =
        change(ctx, groupId, JSONObject().put("t", "dissolve"), null)

    fun newInvite(ctx: Context, groupId: String, once: Boolean = false): String? {
        val secret = b64(ByteArray(24).also { SecureRandom().nextBytes(it) }).replace('+', '-').replace('/', '_').trimEnd('=')
        val ok = change(ctx, groupId, JSONObject().put("t", "invite")
            .put("h", sha256Hex(secret.toByteArray(Charsets.UTF_8))).put("once", once), null, notify = false)
        return if (ok) secret else null
    }

    fun groupLink(ctx: Context, groupId: String, reset: Boolean): String? =
        synchronized(changeLocks.getOrPut(groupId) { Any() }) { groupLinkLocked(ctx, groupId, reset) }

    private fun groupLinkLocked(ctx: Context, groupId: String, reset: Boolean): String? {
        if (reset) revokeInvites(ctx, groupId)
        val p = prefs(ctx)
        val st = fresh(ctx, groupId)
        val stale = st != null && p.getInt("link_seq_$groupId", 0) < st.lastKick
        val secret = p.getString("link_$groupId", null)?.takeIf { !stale }
            ?: b64(ByteArray(24).also { SecureRandom().nextBytes(it) }).replace('+', '-').replace('/', '_').trimEnd('=')
        val ok = change(ctx, groupId, JSONObject().put("t", "invite")
            .put("h", sha256Hex(secret.toByteArray(Charsets.UTF_8))).put("once", false), null, notify = false)
        if (!ok) return null
        p.edit().putString("link_$groupId", secret).putInt("link_seq_$groupId", (cached(ctx, groupId)?.seq ?: 0) + 1).apply()
        return secret
    }

    fun hasLink(ctx: Context, groupId: String): Boolean {
        val p = prefs(ctx)
        if (p.getString("link_$groupId", null) == null) return false
        val kick = cached(ctx, groupId)?.lastKick ?: 0
        return p.getInt("link_seq_$groupId", 0) >= kick
    }

    fun revokeInvites(ctx: Context, groupId: String): Boolean {
        val ok = change(ctx, groupId, JSONObject().put("t", "uninvite").put("h", "*"), null, notify = false)
        if (ok) prefs(ctx).edit().remove("link_$groupId").apply()
        return ok
    }

    fun refreshColors(ctx: Context) {
        val color = pl.sinusoide.sinuschat.util.AvatarHelper.getMyColor(ctx)
        val p = prefs(ctx)
        for (gid in joined(ctx)) {
            if (p.getString("selfc_$gid", null) == color) continue
            if (endedReason(ctx, gid) != null) continue
            if (refreshSelf(ctx, gid)) p.edit().putString("selfc_$gid", color).apply()
        }
    }

    fun join(ctx: Context, groupId: String, master: ByteArray, secret: String): Boolean {
        GroupMeta.saveProfileKey(ctx, groupId, master)
        val me = SetupActivity.getUserPhoneHash(ctx)
        val myMember = memberId(master, me)
        val op = JSONObject().put("t", "add").put("m", myMember).put("k", myKey(ctx, groupId))
        val body = JSONObject().put("invite", secret).put("entry", entry(ctx, groupId, op, seal(master, selfRecord(ctx, groupId, myMember))))
        val r = post(ctx, "/api/g2/$groupId/join", body, null, null)
        if (r.json?.optBoolean("ok") != true) return false
        cached(ctx, groupId)?.let { old ->
            if (old.dissolved || old.members.isNotEmpty()) prefs(ctx).edit().remove("state_$groupId").commit()
        }
        pl.sinusoide.sinuschat.util.GroupEnded.clear(ctx, groupId)
        setJoined(ctx, groupId, true)
        val st = sync(ctx, groupId)
        if (st != null) {
            applyProfileKeys(ctx, st)
            val others = st.memberHashes() - me
            if (others.isNotEmpty()) {
                pl.sinusoide.sinuschat.crypto.SealedSender.postMulti(ctx, groupId, java.util.UUID.randomUUID().toString(),
                    KIND_SYNC, b64("{}".toByteArray()), others)
                try {
                    pl.sinusoide.sinuschat.crypto.GroupKeyManager.distributeMyKey(ctx, groupId, me, st.memberHashes())
                } catch (e: Exception) { Log.w(TAG, "Klucz po dołączeniu: ${e.message}") }
            }
        }
        return true
    }

    fun peek(ctx: Context, groupId: String, master: ByteArray, secret: String): State? {
        val r = post(ctx, "/api/g2/$groupId/log", JSONObject().put("since", 0).put("invite", secret), null, null)
        val json = r.json?.takeIf { r.code == 200 } ?: return null
        return replay(ctx, State(groupId), groupId, master, json)
    }

    private fun markGone(ctx: Context, groupId: String) {
        val st = cached(ctx, groupId) ?: State(groupId)
        st.dissolved = true
        save(ctx, st)
    }

    fun cached(ctx: Context, groupId: String): State? = try {
        prefs(ctx).getString("state_$groupId", null)?.let { fromJson(groupId, JSONObject(it)) }
    } catch (_: Exception) { null }

    fun sync(ctx: Context, groupId: String): State? =
        synchronized(changeLocks.getOrPut(groupId) { Any() }) { syncLocked(ctx, groupId) }

    private fun logRequest(ctx: Context, groupId: String, me: String, since: Int): Reply {
        val r = post(ctx, "/api/g2/$groupId/log", JSONObject().put("since", since), groupId, me)
        if (r.code != 403) return r
        try { Thread.sleep(1500) } catch (_: InterruptedException) { return r }
        return post(ctx, "/api/g2/$groupId/log", JSONObject().put("since", since), groupId, me)
    }

    private fun syncLocked(ctx: Context, groupId: String): State? {
        val master = master(ctx, groupId) ?: return null
        val me = myId(ctx, groupId) ?: return null
        val prev = cached(ctx, groupId) ?: State(groupId)
        var st = prev
        var guard = 0
        var recovered = false
        while (guard++ < 40) {
            val r = logRequest(ctx, groupId, me, st.seq)
            if (r.code == 404) {
                markGone(ctx, groupId)
                pl.sinusoide.sinuschat.util.GroupEnded.mark(ctx, groupId, pl.sinusoide.sinuschat.util.GroupEnded.DELETED)
                return cached(ctx, groupId)
            }
            if (r.code == 403 && r.json?.optString("code") == "not_member") {
                st.members.remove(me)
                if (st.seq == 0) st.seq = 1
                save(ctx, st)
                pl.sinusoide.sinuschat.util.GroupEnded.mark(ctx, groupId, pl.sinusoide.sinuschat.util.GroupEnded.KICKED)
                return st
            }
            val json = r.json?.takeIf { r.code == 200 } ?: return prev
            if (!recovered && st.seq > 0 && me !in st.members && serverHasMember(json, me)) {
                recovered = true
                st = State(groupId)
                continue
            }
            val before = st.seq
            st = replay(ctx, st, groupId, master, json, announce = prev.seq > 0 && !recovered)
            save(ctx, st)
            lastSync[groupId] = System.currentTimeMillis()
            applyLocal(ctx, st)
            if (st.seq >= json.optInt("seq", st.seq) || st.seq == before) break
        }
        if (recovered && me in st.members) {
            pl.sinusoide.sinuschat.util.GroupEnded.clear(ctx, groupId)
            ctx.applicationContext.sendBroadcast(android.content.Intent("pl.sinusoide.sinuschat.REFRESH_CONVERSATIONS").setPackage(ctx.packageName))
        }
        if (!st.dissolved) pl.sinusoide.sinuschat.util.GroupThemeSync.reconcileAsync(ctx, groupId, st.info)
        return st
    }

    private fun serverHasMember(json: JSONObject, me: String): Boolean {
        val arr = json.optJSONArray("members") ?: return false
        for (i in 0 until arr.length()) if (arr.optJSONObject(i)?.optString("m") == me) return true
        return false
    }

    private val kickRecheck = java.util.concurrent.ConcurrentHashMap<String, Long>()

    fun recheckKicked(ctx: Context, groupId: String) {
        if (!isHidden(groupId) || st0Dissolved(ctx, groupId)) return
        val now = System.currentTimeMillis()
        if (now - (kickRecheck[groupId] ?: 0L) < 15 * 60_000L) return
        kickRecheck[groupId] = now
        sync(ctx, groupId)
    }

    private fun st0Dissolved(ctx: Context, groupId: String): Boolean = cached(ctx, groupId)?.dissolved == true

    private fun replay(ctx: Context, st: State, groupId: String, master: ByteArray, json: JSONObject, announce: Boolean = false): State {
        st.kind = json.optString("kind", st.kind)
        json.optJSONObject("perms")?.let { st.perms = it }
        st.max = json.optInt("max", st.max)
        val server = json.optJSONArray("members") ?: JSONArray()
        for (i in 0 until server.length()) {
            val m = server.optJSONObject(i) ?: continue
            st.keys[m.optString("m")] = m.optString("k")
        }
        val log = json.optJSONArray("log") ?: JSONArray()
        for (i in 0 until log.length()) {
            val e = log.optJSONObject(i) ?: continue
            val seq = e.optInt("seq")
            if (seq <= st.seq) continue
            val o = e.optString("o")
            val op = runCatching { JSONObject(o) }.getOrNull() ?: continue
            val author = e.optString("a")
            val enc = e.optString("enc").takeIf { it.isNotEmpty() && it != "null" }
            if (op.optString("t") == "info" && op.has("k") && st.keys[op.optString("m")] == null) {
                st.keys[op.optString("m")] = op.optString("k")
            }
            if (op.optString("t") == "add" && author == op.optString("m")) st.keys[author] = op.optString("k")
            val key = st.keys[author] ?: st.members[author]?.key
            if (key == null || !verify(key, entryText(groupId, o, enc), e.optString("sig"))) {
                Log.w(TAG, "Wpis $seq z nieprawidłowym podpisem — pomijam")
                st.seq = seq
                continue
            }
            val infoBefore = if (announce) JSONObject(st.info.toString()) else null
            val removedHash = if (op.optString("t") == "remove") st.members[op.optString("m")]?.hash else null
            applyEntry(ctx, st, groupId, master, author, op, enc)
            if (announce) announceEntry(ctx, st, groupId, seq, author, op, infoBefore!!, removedHash)
            st.seq = seq
        }
        for (i in 0 until server.length()) {
            val m = server.optJSONObject(i) ?: continue
            val id = m.optString("m")
            val existing = st.members[id]
            if (existing == null) st.members[id] = Member(id, m.optString("k"), m.optInt("r"))
            else existing.role = m.optInt("r")
        }
        val present = (0 until server.length()).mapNotNull { server.optJSONObject(it)?.optString("m") }.toSet()
        if (present.isNotEmpty()) st.members.keys.retainAll(present)
        return st
    }

    private fun announceEntry(ctx: Context, st: State, groupId: String, seq: Int, author: String, op: JSONObject,
                              before: JSONObject, removedHash: String? = null) {
        val me = myId(ctx, groupId)
        val sys = object {
            fun insert(c: Context, g: String, text: String, idSuffix: String, type: String = "sys_group_change") {
                pl.sinusoide.sinuschat.util.GroupSystemMessages.insert(c, g, text, idSuffix = idSuffix, type = type)
                if (author != me) pl.sinusoide.sinuschat.util.MessageNotifier.showChatInfo(c, g, "", text)
            }
            fun nameOf(c: Context, h: String) = pl.sinusoide.sinuschat.util.GroupSystemMessages.nameOf(c, h)
        }
        val authorHash = st.members[author]?.hash.orEmpty()
        val tag = "g2_${groupId.takeLast(12)}_$seq"
        when (op.optString("t")) {
            "info" -> {
                val after = st.info
                if (after.has("ttl") && (after.optLong("ttl", 0L) != before.optLong("ttl", 0L) || !before.has("ttl"))) {
                    sys.insert(ctx, groupId, ctx.getString(pl.sinusoide.sinuschat.R.string.disappearing_update_sys_msg,
                        pl.sinusoide.sinuschat.util.DisappearingMessages.label(ctx, after.optLong("ttl", 0L))),
                        idSuffix = tag + "_ttl", type = "sys_disappearing_change")
                }
                if (after.has("theme") && author != me && (after.optString("theme") != before.optString("theme") ||
                        after.optString("themeImg") != before.optString("themeImg") || !before.has("theme"))) {
                    val label = pl.sinusoide.sinuschat.util.ChatThemeSync.reqLabel(ctx, after.optString("theme"))
                    sys.insert(ctx, groupId, if (authorHash.isNotEmpty())
                        ctx.getString(pl.sinusoide.sinuschat.R.string.group_theme_changed_by_sys, sys.nameOf(ctx, authorHash), label)
                    else ctx.getString(pl.sinusoide.sinuschat.R.string.group_theme_set_sys, label),
                        idSuffix = tag + "_theme", type = pl.sinusoide.sinuschat.util.ChatThemeSync.SYS_TYPE)
                }
                val visual = listOf("name", "color", "avatar", "desc").any { k -> after.opt(k)?.toString() != before.opt(k)?.toString() }
                if (visual && author != me && before.length() > 0) {
                    sys.insert(ctx, groupId, if (authorHash.isNotEmpty())
                        ctx.getString(pl.sinusoide.sinuschat.R.string.group_settings_changed_by_sys, sys.nameOf(ctx, authorHash))
                    else ctx.getString(pl.sinusoide.sinuschat.R.string.group_settings_changed_sys), idSuffix = tag + "_info")
                }
            }
            "role" -> {
                val target = st.members[op.optString("m")]?.hash ?: return
                sys.insert(ctx, groupId, ctx.getString(
                    if (op.optInt("r") >= ROLE_ADMIN) pl.sinusoide.sinuschat.R.string.group_admin_granted_sys
                    else pl.sinusoide.sinuschat.R.string.group_admin_revoked_sys, sys.nameOf(ctx, target)),
                    idSuffix = tag + "_role")
            }
            "remove" -> {
                val h = removedHash ?: return
                if (h == SetupActivity.getUserPhoneHash(ctx)) return
                pl.sinusoide.sinuschat.util.GroupRoster.onLeft(ctx, groupId, h)
                val notices = pl.sinusoide.sinuschat.util.GroupNotices
                if (!notices.allows(ctx, groupId, notices.LEAVE)) return
                val kicked = author != op.optString("m")
                sys.insert(ctx, groupId, ctx.getString(
                    if (kicked) pl.sinusoide.sinuschat.R.string.group_member_removed_sys
                    else pl.sinusoide.sinuschat.R.string.group_member_left_sys, sys.nameOf(ctx, h)),
                    idSuffix = tag + "_rm")
            }
            "perms" -> if (author != me) sys.insert(ctx, groupId,
                ctx.getString(pl.sinusoide.sinuschat.R.string.group_settings_changed_sys), idSuffix = tag + "_perms")
        }
    }

    private fun applyEntry(ctx: Context, st: State, groupId: String, master: ByteArray, author: String, op: JSONObject, enc: String?) {
        val payload = open(master, enc)
        fun bind(m: Member, rec: JSONObject) {
            val h = rec.optString("h")
            if (h.isEmpty() || memberId(master, h) != m.id) return
            if (!identityOk(ctx, groupId, m.id, st.keys[m.id] ?: m.key, rec)) return
            m.hash = h
            m.profileKey = rec.optString("pk").ifEmpty { m.profileKey }
            rec.optString("c").takeIf { it.startsWith("#") && it.length in 4..9 }?.let { st.colors[h] = it }
        }
        when (op.optString("t")) {
            "info" -> payload?.let { p ->
                val owner = p.optJSONObject("owner")
                if (owner != null) {
                    val m = st.members.getOrPut(author) { Member(author, st.keys[author].orEmpty(), ROLE_OWNER) }
                    m.role = ROLE_OWNER
                    bind(m, owner)
                }
                val merged = JSONObject(st.info.toString())
                for (k in p.keys()) if (k != "owner") merged.put(k, p.get(k))
                st.info = merged
            }
            "add" -> {
                val id = op.optString("m")
                val m = st.members.getOrPut(id) { Member(id, op.optString("k"), ROLE_MEMBER) }
                if (author == id) payload?.let { bind(m, it) }
            }
            "me" -> {
                val m = st.members[author] ?: return
                op.optString("k").takeIf { it.isNotEmpty() }?.let { st.keys[author] = it }
                payload?.let { bind(m, it) }
            }
            "remove" -> {
                st.members.remove(op.optString("m"))
                if (author != op.optString("m")) st.lastKick = st.seq + 1
            }
            "role" -> st.members[op.optString("m")]?.role = op.optInt("r")
            "perms" -> op.optJSONObject("p")?.let { p -> for (k in p.keys()) st.perms.put(k, p.get(k)) }
        }
    }

    fun postIfHidden(ctx: Context, body: JSONObject): Boolean? {
        val groupId = body.optString("conversationId")
        if (!isHidden(groupId)) return null
        val to = body.optString("recipientHash").ifEmpty { return false }
        val r = pl.sinusoide.sinuschat.crypto.SealedSender.postMulti(ctx, groupId,
            body.optString("messageId").ifEmpty { java.util.UUID.randomUUID().toString() },
            body.optString("kind"), body.optString("payloadB64"), listOf(to))
        return r.ok && r.failed.isEmpty()
    }

    fun post(ctx: Context, groupId: String, messageId: String, kind: String, payloadB64: String): JSONObject? {
        val me = SetupActivity.getUserPhoneHash(ctx)
        var st = fresh(ctx, groupId) ?: return null
        if (st.dissolved) return null
        applyProfileKeys(ctx, st)
        val members = st.memberHashes() - me
        if (members.isEmpty()) return JSONObject().put("ok", true).put("createdAt", System.currentTimeMillis())
        val r = pl.sinusoide.sinuschat.crypto.SealedSender.postMulti(ctx, groupId, messageId, kind, payloadB64, members)
        if (!r.ok) return null
        if (r.failed.isNotEmpty()) {
            st = sync(ctx, groupId) ?: st
            applyProfileKeys(ctx, st)
            val retry = r.failed.filter { it in st.memberHashes() }
            if (retry.isNotEmpty()) pl.sinusoide.sinuschat.crypto.SealedSender.postMulti(ctx, groupId, messageId, kind, payloadB64, retry)
        }
        return JSONObject().put("ok", true).apply { if (r.createdAt > 0L) put("createdAt", r.createdAt) }
    }

    private fun applyLocal(ctx: Context, st: State) {
        if (st.info.has("ttl")) {
            val ttl = st.info.optLong("ttl", 0L)
            val trigger = st.info.optString("trigger", pl.sinusoide.sinuschat.util.DisappearingMessages.TRIGGER_READ)
            if (pl.sinusoide.sinuschat.util.DisappearingMessages.getTtl(ctx, st.groupId) != ttl)
                pl.sinusoide.sinuschat.util.DisappearingMessages.setTtl(ctx, st.groupId, ttl, trigger)
        }
        st.name().takeIf { it.isNotEmpty() }?.let { pl.sinusoide.sinuschat.util.ContactCache.saveName(ctx, st.groupId, it) }
        st.info.optString("color").takeIf { it.isNotEmpty() }?.let {
            pl.sinusoide.sinuschat.util.AvatarHelper.setContactColor(ctx, st.groupId, it)
        }
        applyProfileKeys(ctx, st)
    }

    fun kindOf(kind: String?): String = when (kind) {
        KIND_COMMUNITY, "comm" -> KIND_COMMUNITY
        KIND_CUSTOM -> KIND_CUSTOM
        else -> KIND_GROUP
    }

    fun rememberLegacy(ctx: Context, groupId: String, admin: Boolean, community: Boolean, name: String, color: String) {
        if (isHidden(groupId)) return
        try {
            prefs(ctx).edit().putString("legacy_$groupId", JSONObject().put("admin", admin)
                .put("kind", if (community) KIND_COMMUNITY else KIND_GROUP).put("name", name).put("color", color).toString()).apply()
        } catch (_: Exception) {}
    }

    fun legacy(ctx: Context, groupId: String): JSONObject? = try {
        prefs(ctx).getString("legacy_$groupId", null)?.let { JSONObject(it) }
    } catch (_: Exception) { null }

    fun markRecreated(ctx: Context, groupId: String) {
        val l = legacy(ctx, groupId) ?: return
        prefs(ctx).edit().putString("legacy_$groupId", l.put("recreated", true).toString()).apply()
    }

    fun applyProfileKeys(ctx: Context, st: State) {
        val me = SetupActivity.getUserPhoneHash(ctx)
        for ((h, c) in st.colors) if (h != me) pl.sinusoide.sinuschat.util.AvatarHelper.setContactColor(ctx, h, c)
        for (m in st.members.values) {
            val h = m.hash ?: continue
            val pk = m.profileKey ?: continue
            if (h == SetupActivity.getUserPhoneHash(ctx)) continue
            if (ProfileCrypto.contactKey(ctx, h) == null) ProfileCrypto.receiveKey(ctx, h, pk)
        }
    }

    private fun save(ctx: Context, st: State) {
        prefs(ctx).edit().putString("state_${st.groupId}", toJson(st).toString()).apply()
    }

    fun forget(ctx: Context, groupId: String) {
        setJoined(ctx, groupId, false)
        prefs(ctx).edit().remove("state_$groupId").remove("seed_$groupId").apply()
    }

    private fun toJson(st: State): JSONObject = JSONObject()
        .put("kind", st.kind).put("perms", st.perms).put("seq", st.seq).put("max", st.max)
        .put("info", st.info).put("dissolved", st.dissolved)
        .put("keys", JSONObject(st.keys as Map<*, *>))
        .put("colors", JSONObject(st.colors as Map<*, *>))
        .put("lastKick", st.lastKick)
        .put("members", JSONArray().apply {
            for (m in st.members.values) put(JSONObject().put("id", m.id).put("k", m.key).put("r", m.role)
                .put("h", m.hash ?: JSONObject.NULL).put("pk", m.profileKey ?: JSONObject.NULL))
        })

    private fun fromJson(groupId: String, j: JSONObject): State {
        val st = State(groupId, j.optString("kind", KIND_GROUP), j.optJSONObject("perms") ?: JSONObject(),
            j.optInt("seq"), j.optInt("max", 250), info = j.optJSONObject("info") ?: JSONObject(),
            dissolved = j.optBoolean("dissolved"))
        j.optJSONObject("keys")?.let { k -> for (key in k.keys()) st.keys[key] = k.optString(key) }
        j.optJSONObject("colors")?.let { k -> for (key in k.keys()) st.colors[key] = k.optString(key) }
        st.lastKick = j.optInt("lastKick")
        val arr = j.optJSONArray("members") ?: JSONArray()
        for (i in 0 until arr.length()) {
            val m = arr.optJSONObject(i) ?: continue
            st.members[m.optString("id")] = Member(m.optString("id"), m.optString("k"), m.optInt("r"),
                m.optString("h").takeIf { it.isNotEmpty() && it != "null" },
                m.optString("pk").takeIf { it.isNotEmpty() && it != "null" })
        }
        return st
    }
}
