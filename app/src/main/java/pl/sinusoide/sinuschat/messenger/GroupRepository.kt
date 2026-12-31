package pl.sinusoide.sinuschat.messenger

import pl.sinusoide.sinuschat.util.optStringOrNull

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import pl.sinusoide.sinuschat.crypto.GroupKeyManager
import pl.sinusoide.sinuschat.data.SinusChatDatabase
import pl.sinusoide.sinuschat.network.ApiClient
import pl.sinusoide.sinuschat.setup.SetupActivity
import pl.sinusoide.sinuschat.util.AppExecutor
import pl.sinusoide.sinuschat.util.ConversationCache
import pl.sinusoide.sinuschat.util.DisappearingMessages
import pl.sinusoide.sinuschat.util.MediaManager

data class GroupInfo(
    val id: String,
    val name: String,
    val description: String = "",
    val avatarColor: String = "#5288C1",
    val createdBy: String = "",
    val members: List<GroupMember> = emptyList(),
    val activeCount: Int = 0,
    val disappearingTtlMs: Long = 0L,
    val disappearingTrigger: String = DisappearingMessages.TRIGGER_READ,
    val amIAdmin: Boolean = false,
    val perms: GroupPerms = GroupPerms(),
    val avatarUrl: String? = null,
    val isCommunity: Boolean = false,
    val hasInviteLink: Boolean = false
)

data class GroupPerms(
    val editSettings: Boolean = true,
    val sendMessages: Boolean = true,
    val addMembers:   Boolean = true,
    val callGroup:    Boolean = true,
    val noticeJoin:   Boolean = true,
    val noticeLeave:  Boolean = true,
    val noticeEmail:  Boolean = true,
    val noticeKey:    Boolean = true
) {
    fun toJson(): JSONObject = JSONObject()
        .put("editSettings", editSettings)
        .put("sendMessages", sendMessages)
        .put("addMembers",   addMembers)
        .put("callGroup",    callGroup)
        .put("noticeJoin",   noticeJoin)
        .put("noticeLeave",  noticeLeave)
        .put("noticeEmail",  noticeEmail)
        .put("noticeKey",    noticeKey)

    companion object {
        fun from(o: JSONObject?): GroupPerms {
            if (o == null) return GroupPerms()
            return GroupPerms(
                editSettings = o.optBoolean("editSettings", true),
                sendMessages = o.optBoolean("sendMessages", true),
                addMembers   = o.optBoolean("addMembers",   true),
                callGroup    = o.optBoolean("callGroup",    true),
                noticeJoin   = o.optBoolean("noticeJoin",   true),
                noticeLeave  = o.optBoolean("noticeLeave",  true),
                noticeEmail  = o.optBoolean("noticeEmail",  true),
                noticeKey    = o.optBoolean("noticeKey",    true)
            )
        }
    }
}

data class GroupMember(
    val userHash: String,
    val displayName: String = "",
    val avatarUrl: String? = null,
    val avatarColor: String = "#5288C1",
    val isAdmin: Boolean = false
)

object GroupRepository {

    const val CAP_GROUP_SEALED = "group_sealed"
    const val KIND_REACT = "group_react"
    const val KIND_EDIT = "group_edit"
    val SEALED_GROUP_KINDS = setOf("msg", "group_attach", KIND_REACT, KIND_EDIT)
    private const val PATCH_SKM = "xskm"
    private const val PATCH_ENC = "xenc"
    const val VOICE_FILE = "voice.ogg"

    private const val TAG = "GroupRepository"

    fun createGroup(
        context: Context,
        name: String,
        description: String = "",
        memberHashes: List<String>,
        avatarColor: String = "#5288C1",
        avatarUrl: String? = null,
        kind: String? = null,
        avatarUri: android.net.Uri? = null,
        onPhotoFailed: (() -> Unit)? = null,
        onResult: (groupId: String?) -> Unit
    ) {
        AppExecutor.io {
            try {
                val hiddenId = HiddenGroups.newId()
                val master = pl.sinusoide.sinuschat.crypto.GroupMeta.newKey()
                val hiddenPhoto = avatarUri?.let { uri ->
                    pl.sinusoide.sinuschat.util.FileUploader.uploadGroupAvatarBlocking(context, uri, master) ?: run {
                        AppExecutor.main { onPhotoFailed?.invoke() ?: onResult(null) }
                        return@io
                    }
                } ?: avatarUrl
                val info = JSONObject().put("name", name).put("desc", description).put("color", avatarColor)
                    .apply { if (hiddenPhoto != null) put("avatar", hiddenPhoto) }
                val created = HiddenGroups.create(context, HiddenGroups.kindOf(kind), info, null, memberHashes, hiddenId, master)
                AppExecutor.main { onResult(created) }
                return@io
            } catch (e: Exception) {
                Log.e(TAG, "createGroup error", e)
                AppExecutor.main { onResult(null) }
                return@io
            }
            try {
                val profileKey = if (memberHashes.all { hasNewProtocol(context, it) })
                    pl.sinusoide.sinuschat.crypto.GroupMeta.newKey() else null
                val photoUrl = avatarUri?.let { uri ->
                    pl.sinusoide.sinuschat.util.FileUploader.uploadGroupAvatarBlocking(context, uri, profileKey) ?: run {
                        AppExecutor.main { onPhotoFailed?.invoke() ?: onResult(null) }
                        return@io
                    }
                } ?: avatarUrl
                val body = JSONObject().apply {
                    put("name", profileKey?.let { pl.sinusoide.sinuschat.crypto.GroupMeta.seal(it, name) } ?: name)
                    put("description", profileKey?.let {
                        if (description.isEmpty()) "" else pl.sinusoide.sinuschat.crypto.GroupMeta.seal(it, description)
                    } ?: description)
                    put("avatarColor", avatarColor)
                    if (photoUrl != null) put("avatarUrl", photoUrl)
                    if (kind != null) put("kind", kind)
                    put("members", JSONArray(memberHashes))
                    put("aks", JSONObject().apply {
                        for (h in memberHashes) accessKeyFor(context, h)?.let { put(h, it) }
                    })
                }
                val resp = ApiClient.post("/api/groups/create", body, context)
                val groupId = resp?.optString("groupId")?.takeIf { it.isNotEmpty() }
                Log.d(TAG, "Created group: $groupId")
                if (groupId != null && profileKey != null) {
                    pl.sinusoide.sinuschat.crypto.GroupMeta.saveProfileKey(context, groupId, profileKey)
                    val myHash = SetupActivity.getUserPhoneHash(context)
                    GroupKeyManager.distributeMyKey(context, groupId, myHash, memberHashes + myHash)
                }
                AppExecutor.main { onResult(groupId) }
            } catch (e: Exception) {
                Log.e(TAG, "createGroup error", e)
                AppExecutor.main { onResult(null) }
            }
        }
    }

    fun failMessage(context: Context): String = context.getString(when (HiddenGroups.lastError) {
        HiddenGroups.ERR_OFFLINE -> pl.sinusoide.sinuschat.R.string.group_change_offline
        HiddenGroups.ERR_DENIED -> pl.sinusoide.sinuschat.R.string.group_change_denied
        else -> pl.sinusoide.sinuschat.R.string.error_save_settings
    })

    fun getGroupInfo(
        context: Context,
        groupId: String,
        onResult: (GroupInfo?) -> Unit
    ) {
        AppExecutor.io {
            if (HiddenGroups.isHidden(groupId)) {
                val info = try { hiddenInfo(context, groupId) } catch (e: Exception) { Log.e(TAG, "hiddenInfo", e); null }
                info?.let { saveInfoCache(context, it) }
                AppExecutor.main { onResult(info) }
                return@io
            }
            try {
                val raw = ApiClient.getWithCode("/api/groups/$groupId", context)
                if (raw == null || raw.first == 0 || raw.first >= 500) {
                    val cachedInfo = loadInfoCache(context, groupId)
                    AppExecutor.main { onResult(cachedInfo) }
                    return@io
                }
                val resp = runCatching { JSONObject(raw.second) }.getOrNull()?.takeIf { raw.first in 200..299 }
                if (resp == null) { AppExecutor.main { onResult(null) }; return@io }

                val myHash = SetupActivity.getUserPhoneHash(context)
                val membersArr = resp.optJSONArray("members") ?: JSONArray()
                val realNames = HashMap<String, String>()
                val members = (0 until membersArr.length()).map { i ->
                    val m = membersArr.getJSONObject(i)
                    val memberHash = m.optString("user_hash")
                    val real = pl.sinusoide.sinuschat.crypto.ProfileCrypto.openName(context, memberHash, m.optStringOrNull("display_name"))
                        ?: pl.sinusoide.sinuschat.util.ContactCache.realName(context, memberHash) ?: ""
                    realNames[memberHash] = real
                    GroupMember(
                        userHash    = memberHash,
                        displayName = pl.sinusoide.sinuschat.util.ContactCache.display(context, memberHash, real) ?: real,
                        avatarUrl   = pl.sinusoide.sinuschat.crypto.ProfileCrypto.displayAvatar(context, m.optString("user_hash"), m.optStringOrNull("avatar_url")),
                        avatarColor = m.optStringOrNull("avatar_color") ?: "#5288C1",
                        isAdmin     = m.optBoolean("is_admin", false)
                    )
                }
                members.forEach { m ->
                    val real = realNames[m.userHash].orEmpty()
                    if (real.isNotEmpty()) {
                        pl.sinusoide.sinuschat.util.ContactCache.saveName(context, m.userHash, real)
                    }
                }
                pl.sinusoide.sinuschat.util.GroupNotices.save(context, groupId, permsOf(resp))
                resp.optJSONArray("moved")?.let { moved ->
                    for (k in 0 until moved.length()) {
                        val mv = moved.optJSONObject(k) ?: continue
                        pl.sinusoide.sinuschat.util.GroupRoster.applyMove(context, groupId, mv.optString("from"), mv.optString("to"))
                    }
                }
                pl.sinusoide.sinuschat.util.GroupRoster.reconcile(context, groupId, members.map { it.userHash })
                members.forEach { m ->
                    if (m.userHash != myHash) {
                        pl.sinusoide.sinuschat.util.AvatarHelper.setContactColor(context, m.userHash, m.avatarColor)
                    }
                }
                resp.optStringOrNull("avatar_color")?.let {
                    pl.sinusoide.sinuschat.util.AvatarHelper.setContactColor(context, groupId, it)
                }
                val info = GroupInfo(
                    id          = resp.optString("id"),
                    name        = pl.sinusoide.sinuschat.crypto.GroupMeta.open(context, groupId,
                        resp.optString("name"), context.getString(pl.sinusoide.sinuschat.R.string.group)),
                    description = pl.sinusoide.sinuschat.crypto.GroupMeta.open(context, groupId,
                        resp.optString("description"), ""),
                    avatarColor = resp.optStringOrNull("avatar_color") ?: "#5288C1",
                    createdBy   = resp.optString("created_by"),
                    members     = members,
                    activeCount = resp.optInt("activeCount", 0),
                    disappearingTtlMs = resp.optLong("disappearing_ttl_ms", 0L),
                    disappearingTrigger = resp.optString("disappearing_trigger", DisappearingMessages.TRIGGER_READ),
                    amIAdmin    = members.any { it.userHash == myHash && it.isAdmin },
                    perms       = GroupPerms.from(permsOf(resp)),
                    avatarUrl   = resp.optStringOrNull("avatar_url"),
                    isCommunity = resp.optBoolean("is_community", false),
                    hasInviteLink = resp.optBoolean("has_invite_link", false)
                )
                pl.sinusoide.sinuschat.util.ContactCache.saveAvatarUrl(context, groupId, info.avatarUrl)
                HiddenGroups.rememberLegacy(context, groupId, info.amIAdmin, info.isCommunity, info.name, info.avatarColor)
                saveInfoCache(context, info)
                AppExecutor.main { onResult(info) }
            } catch (e: Exception) {
                Log.e(TAG, "getGroupInfo error", e)
                AppExecutor.main { onResult(null) }
            }
        }
    }

    private fun hiddenInfo(context: Context, groupId: String): GroupInfo? {
        val st = HiddenGroups.sync(context, groupId) ?: HiddenGroups.cached(context, groupId) ?: return null
        if (st.dissolved || HiddenGroups.endedReason(context, groupId) != null) return null
        val myHash = SetupActivity.getUserPhoneHash(context)
        val members = st.members.values.mapNotNull { m ->
            val h = m.hash ?: return@mapNotNull null
            val real = pl.sinusoide.sinuschat.util.ContactCache.realName(context, h)
                ?: if (h == myHash) SetupActivity.getUserDisplayName(context) else ""
            GroupMember(
                userHash = h,
                displayName = pl.sinusoide.sinuschat.util.ContactCache.display(context, h, real) ?: real,
                avatarUrl = pl.sinusoide.sinuschat.crypto.ProfileCrypto.displayAvatar(context, h,
                    pl.sinusoide.sinuschat.util.ContactCache.getAvatarUrl(context, h)),
                avatarColor = pl.sinusoide.sinuschat.util.AvatarHelper.getContactColor(context, h),
                isAdmin = m.role >= HiddenGroups.ROLE_ADMIN
            )
        }
        pl.sinusoide.sinuschat.util.GroupNotices.save(context, groupId, st.perms)
        pl.sinusoide.sinuschat.util.GroupRoster.reconcile(context, groupId, members.map { it.userHash })
        val owner = st.members.values.firstOrNull { it.role == HiddenGroups.ROLE_OWNER }?.hash.orEmpty()
        val info = GroupInfo(
            id = groupId,
            name = st.name().ifEmpty { context.getString(pl.sinusoide.sinuschat.R.string.group) },
            description = st.info.optString("desc"),
            avatarColor = st.info.optString("color", "#5288C1"),
            createdBy = owner,
            members = members,
            activeCount = 0,
            disappearingTtlMs = st.info.optLong("ttl", 0L),
            disappearingTrigger = st.info.optString("trigger", DisappearingMessages.TRIGGER_READ),
            amIAdmin = (st.roleOf(myHash) ?: 0) >= HiddenGroups.ROLE_ADMIN,
            perms = GroupPerms.from(st.perms),
            avatarUrl = st.info.optString("avatar").ifEmpty { null },
            isCommunity = st.kind == HiddenGroups.KIND_COMMUNITY,
            hasInviteLink = HiddenGroups.hasLink(context, groupId)
        )
        pl.sinusoide.sinuschat.util.ContactCache.saveAvatarUrl(context, groupId, info.avatarUrl)
        return info
    }

    private fun infoPrefs(context: Context) = pl.sinusoide.sinuschat.crypto.SecurePrefs.get(context, "group_info_cache")

    private fun saveInfoCache(context: Context, info: GroupInfo) {
        try {
            val j = JSONObject()
                .put("id", info.id).put("name", info.name).put("description", info.description)
                .put("avatarColor", info.avatarColor).put("createdBy", info.createdBy)
                .put("activeCount", info.activeCount).put("ttl", info.disappearingTtlMs)
                .put("trigger", info.disappearingTrigger).put("amIAdmin", info.amIAdmin)
                .put("perms", info.perms.toJson()).put("avatarUrl", info.avatarUrl ?: JSONObject.NULL)
                .put("isCommunity", info.isCommunity).put("hasInviteLink", info.hasInviteLink)
                .put("members", JSONArray().apply {
                    for (m in info.members) put(JSONObject().put("h", m.userHash).put("n", m.displayName)
                        .put("a", m.avatarUrl ?: JSONObject.NULL).put("c", m.avatarColor).put("admin", m.isAdmin))
                })
            infoPrefs(context).edit().putString(info.id, j.toString()).apply()
        } catch (_: Exception) {}
    }

    fun loadInfoCache(context: Context, groupId: String): GroupInfo? = try {
        infoPrefs(context).getString(groupId, null)?.let { raw ->
            val j = JSONObject(raw)
            val arr = j.optJSONArray("members") ?: JSONArray()
            GroupInfo(
                id = groupId,
                name = j.optString("name"),
                description = j.optString("description"),
                avatarColor = j.optString("avatarColor", "#5288C1"),
                createdBy = j.optString("createdBy"),
                members = (0 until arr.length()).mapNotNull { i ->
                    val m = arr.optJSONObject(i) ?: return@mapNotNull null
                    GroupMember(m.optString("h"), m.optString("n"),
                        m.optString("a").takeIf { it.isNotEmpty() && it != "null" },
                        m.optString("c", "#5288C1"), m.optBoolean("admin"))
                },
                activeCount = j.optInt("activeCount"),
                disappearingTtlMs = j.optLong("ttl"),
                disappearingTrigger = j.optString("trigger", DisappearingMessages.TRIGGER_READ),
                amIAdmin = j.optBoolean("amIAdmin"),
                perms = GroupPerms.from(j.optJSONObject("perms")),
                avatarUrl = j.optString("avatarUrl").takeIf { it.isNotEmpty() && it != "null" },
                isCommunity = j.optBoolean("isCommunity"),
                hasInviteLink = j.optBoolean("hasInviteLink")
            )
        }
    } catch (_: Exception) { null }

    fun permsOf(resp: JSONObject): JSONObject? {
        resp.optJSONObject("perms")?.let { return it }
        val raw = resp.optString("perms", "")
        if (raw.isEmpty() || raw == "null") return null
        return try { JSONObject(raw) } catch (_: Exception) { null }
    }

    fun setPermissions(
        context: Context,
        groupId: String,
        perms: GroupPerms,
        onResult: (Boolean) -> Unit = {}
    ) {
        AppExecutor.io {
            if (HiddenGroups.isHidden(groupId)) {
                val ok = HiddenGroups.setPerms(context, groupId, perms.toJson())
                AppExecutor.main { onResult(ok) }
                return@io
            }
            val resp = ApiClient.post("/api/groups/$groupId/settings",
                JSONObject().put("perms", perms.toJson()), context)
            AppExecutor.main { onResult(resp != null) }
        }
    }

    private fun accessKeyFor(context: Context, hash: String): String? =
        pl.sinusoide.sinuschat.crypto.ProfileCrypto.contactKey(context, hash)?.let {
            android.util.Base64.encodeToString(pl.sinusoide.sinuschat.crypto.SealedSender.accessKey(it), android.util.Base64.NO_WRAP)
        }

    fun addMember(
        context: Context,
        groupId: String,
        userHash: String,
        onResult: (Boolean) -> Unit
    ) {
        AppExecutor.io {
            if (HiddenGroups.isHidden(groupId)) {
                val ok = HiddenGroups.invitePerson(context, groupId, userHash)
                AppExecutor.main { onResult(ok) }
                return@io
            }
            val resp = ApiClient.post(
                "/api/groups/$groupId/add",
                JSONObject().put("userHash", userHash).apply { accessKeyFor(context, userHash)?.let { put("ak", it) } },
                context
            )
            val ok = resp?.optBoolean("ok") == true
            if (ok) {
                try {
                    GroupKeyManager.distributeMyKey(context, groupId,
                        SetupActivity.getUserPhoneHash(context), listOf(userHash))
                } catch (e: Exception) { Log.w(TAG, "Klucze dla nowej osoby: ${e.message}") }
            }
            AppExecutor.main { onResult(ok) }
        }
    }

    fun kickMember(context: Context, groupId: String, userHash: String, onResult: (Boolean) -> Unit) {
        AppExecutor.io {
            if (HiddenGroups.isHidden(groupId)) {
                val ok = HiddenGroups.remove(context, groupId, userHash, ban = false)
                if (ok) {
                    pl.sinusoide.sinuschat.crypto.SignalProtocol.markGroupRotation(context, groupId)
                    HiddenGroups.sync(context, groupId)
                }
                AppExecutor.main { onResult(ok) }
                return@io
            }
            val resp = ApiClient.post("/api/groups/$groupId/kick",
                JSONObject().put("userHash", userHash), context)
            AppExecutor.main { onResult(resp?.optBoolean("ok") == true) }
        }
    }

    fun readdMember(context: Context, groupId: String, userHash: String, onResult: (Boolean) -> Unit) {
        AppExecutor.io {
            val ok = HiddenGroups.isHidden(groupId) && HiddenGroups.readd(context, groupId, userHash)
            AppExecutor.main { onResult(ok) }
        }
    }

    fun setAdmin(context: Context, groupId: String, userHash: String, makeAdmin: Boolean, onResult: (Boolean) -> Unit) {
        AppExecutor.io {
            if (HiddenGroups.isHidden(groupId)) {
                val ok = HiddenGroups.setRole(context, groupId, userHash, makeAdmin)
                if (ok) HiddenGroups.sync(context, groupId)
                AppExecutor.main { onResult(ok) }
                return@io
            }
            val resp = ApiClient.post("/api/groups/$groupId/admin",
                JSONObject().put("userHash", userHash).put("makeAdmin", makeAdmin), context)
            AppExecutor.main { onResult(resp?.optBoolean("ok") == true) }
        }
    }

    fun setDisappearing(context: Context, groupId: String, ttlMs: Long, trigger: String, onResult: (Boolean) -> Unit) {
        AppExecutor.io {
            if (HiddenGroups.isHidden(groupId)) {
                val ok = HiddenGroups.setInfo(context, groupId, JSONObject().put("ttl", ttlMs).put("trigger", trigger))
                if (ok) DisappearingMessages.setTtl(context, groupId, ttlMs, trigger)
                AppExecutor.main { onResult(ok) }
                return@io
            }
            val resp = ApiClient.post("/api/groups/$groupId/settings",
                JSONObject().apply {
                    put("disappearingTtlMs", ttlMs)
                    put("disappearingTrigger", trigger)
                }, context)
            val ok = resp?.optBoolean("ok") == true
            if (ok) {
                DisappearingMessages.setTtl(context, groupId, ttlMs, trigger)
            }
            AppExecutor.main { onResult(ok) }
        }
    }

    fun leaveGroup(
        context: Context,
        groupId: String,
        silent: Boolean = false,
        onResult: (Boolean) -> Unit
    ) {
        AppExecutor.io {
            val ok = if (HiddenGroups.isHidden(groupId)) {
                HiddenGroups.leave(context, groupId).also { if (it) HiddenGroups.forget(context, groupId) }
            } else ApiClient.post("/api/groups/$groupId/leave",
                JSONObject().put("silent", silent), context)?.optBoolean("ok") == true
            if (ok) {
                try {
                    SinusChatDatabase.getInstance(context)
                        .messageDao().clearConversation(groupId)
                } catch (_: Exception) {}
                try { MediaManager.clearConversationMedia(context, groupId) } catch (_: Exception) {}
                try { ConversationCache.remove(context, groupId) } catch (_: Exception) {}
                GroupKeyManager.clearGroup(context, groupId)
            }
            AppExecutor.main { onResult(ok) }
        }
    }

    fun updateGroup(
        context: Context,
        groupId: String,
        name: String? = null,
        description: String? = null,
        avatarUrl: String? = null,
        avatarColor: String? = null,
        onResult: (Boolean) -> Unit
    ) {
        AppExecutor.io {
            if (HiddenGroups.isHidden(groupId)) {
                val info = JSONObject()
                if (name != null) info.put("name", name)
                if (description != null) info.put("desc", description)
                if (avatarUrl != null) info.put("avatar", avatarUrl)
                if (avatarColor != null) info.put("color", avatarColor)
                val ok = info.length() == 0 || HiddenGroups.setInfo(context, groupId, info)
                if (ok) HiddenGroups.sync(context, groupId)
                AppExecutor.main { onResult(ok) }
                return@io
            }
            val body = JSONObject()
            if (name != null) body.put("name", pl.sinusoide.sinuschat.crypto.GroupMeta.sealIfKeyed(context, groupId, name))
            if (description != null) body.put("description",
                if (description.isEmpty()) "" else pl.sinusoide.sinuschat.crypto.GroupMeta.sealIfKeyed(context, groupId, description))
            if (avatarUrl != null) body.put("avatarUrl", avatarUrl)
            if (avatarColor != null) body.put("avatarColor", avatarColor)
            val resp = ApiClient.post("/api/groups/$groupId/update", body, context)
            AppExecutor.main { onResult(resp?.optBoolean("ok") == true) }
        }
    }

    fun isGroup(id: String) = id.startsWith("g_") || id.startsWith("group:")

    class SendAccess(val canWrite: Boolean, val memberHashes: List<String>, val allSignal: Boolean = false)

    fun sendAccessBlocking(context: Context, groupId: String): SendAccess? {
        if (HiddenGroups.isHidden(groupId)) {
            val st = HiddenGroups.fresh(context, groupId) ?: return null
            if (st.dissolved) return null
            val me = SetupActivity.getUserPhoneHash(context)
            val role = st.roleOf(me) ?: return null
            val canWrite = if (st.kind == HiddenGroups.KIND_COMMUNITY) role == HiddenGroups.ROLE_OWNER
                else role >= HiddenGroups.ROLE_ADMIN || st.perm("sendMessages")
            HiddenGroups.applyProfileKeys(context, st)
            return SendAccess(canWrite, st.memberHashes(), true)
        }
        val resp = ApiClient.getObject("/api/groups/$groupId", context) ?: return null
        val myHash = SetupActivity.getUserPhoneHash(context)
        val arr = resp.optJSONArray("members") ?: JSONArray()
        var admin = false
        var allSignal = true
        val hashes = (0 until arr.length()).mapNotNull { i ->
            val m = arr.optJSONObject(i) ?: return@mapNotNull null
            val h = m.optString("user_hash")
            if (h == myHash && m.optBoolean("is_admin", false)) admin = true
            if (h != myHash && !m.optBoolean("signal", false)) allSignal = false
            h.ifEmpty { null }
        }
        pl.sinusoide.sinuschat.util.GroupRoster.reconcile(context, groupId, hashes)
        return SendAccess(admin || GroupPerms.from(permsOf(resp)).sendMessages, hashes, allSignal)
    }

    fun hasNewProtocol(context: Context, userHash: String): Boolean =
        ApiClient.getObject("/api/user/$userHash", context)?.optBoolean("signal", false) == true

    fun sendTextBlocking(context: Context, groupId: String, myHash: String, text: String,
                         replyId: String? = null, replyText: String? = null, id: String? = null,
                         preview: String? = null): Boolean =
        sendEntityBlocking(context, pl.sinusoide.sinuschat.data.MessageEntity(
            id = id ?: java.util.UUID.randomUUID().toString(), conversationId = groupId, senderHash = myHash, text = text,
            timestampMs = System.currentTimeMillis(),
            status = pl.sinusoide.sinuschat.data.MessageEntity.STATUS_PENDING,
            type = pl.sinusoide.sinuschat.data.MessageEntity.TYPE_TEXT,
            replyToId = replyId, replyToText = replyText, preview = preview))

    fun sendEntityBlocking(context: Context, msg: pl.sinusoide.sinuschat.data.MessageEntity): Boolean {
        val msgId = msg.id
        val groupId = msg.conversationId
        val dao = SinusChatDatabase.getInstance(context).messageDao()
        MessageRepository.claim(msgId)
        try {
            dao.insert(msg)
            return SendLane.hold(groupId) {
                val payload = JSONObject().put("senderHash", msg.senderHash).put("timestamp", msg.timestampMs)
                val sealed = if (sendEarlierBlocking(context, msg))
                    GroupKeyManager.sealForGroup(context, groupId, Accounts.wireText(context, msg), "enc", sideOf(msg)) else null
                val resp = if (sealed != null) postGroupEvent(context, groupId, msgId, "msg", merge(payload, sealed)) else null
                val ok = resp != null
                serverTime(resp)?.let { dao.updateTimestamp(msgId, it) }
                dao.updateStatus(msgId,
                    if (ok) pl.sinusoide.sinuschat.data.MessageEntity.STATUS_SENT
                    else pl.sinusoide.sinuschat.data.MessageEntity.STATUS_FAILED)
                ok
            }
        } finally { MessageRepository.release(msgId) }
    }

    private fun waitingTexts(context: Context, groupId: String, myHash: String) =
        SinusChatDatabase.getInstance(context).messageDao().getPendingOutgoing(groupId).filter {
            it.senderHash == myHash && Accounts.wireType(it) == pl.sinusoide.sinuschat.data.MessageEntity.TYPE_TEXT
        }

    fun sendWaitingBlocking(context: Context, groupId: String, myHash: String): Boolean =
        waitingTexts(context, groupId, myHash).all { resendPendingTextBlocking(context, it) }

    fun sendEarlierBlocking(context: Context, msg: pl.sinusoide.sinuschat.data.MessageEntity): Boolean =
        SendLane.before(waitingTexts(context, msg.conversationId, msg.senderHash), msg.id, msg.timestampMs,
            { it.id }, { it.timestampMs }).all { resendPendingTextBlocking(context, it) }

    private fun resendPendingTextBlocking(context: Context, msg: pl.sinusoide.sinuschat.data.MessageEntity): Boolean {
        if (!MessageRepository.claim(msg.id)) return false
        try {
            val dao = SinusChatDatabase.getInstance(context).messageDao()
            if (dao.getById(msg.id)?.status != pl.sinusoide.sinuschat.data.MessageEntity.STATUS_PENDING) return true
            val sealed = GroupKeyManager.sealForGroup(context, msg.conversationId, Accounts.wireText(context, msg), "enc", sideOf(msg))
                ?: return false
            val payload = JSONObject().put("senderHash", msg.senderHash).put("timestamp", msg.timestampMs)
            val resp = postGroupEvent(context, msg.conversationId, msg.id, "msg", merge(payload, sealed)) ?: return false
            serverTime(resp)?.let { dao.updateTimestamp(msg.id, it) }
            dao.updateStatus(msg.id, pl.sinusoide.sinuschat.data.MessageEntity.STATUS_SENT)
            return true
        } finally {
            MessageRepository.release(msg.id)
        }
    }

    fun sendAttachmentBlocking(
        context: Context, groupId: String, myHash: String,
        messageId: String, fileId: String, fileKeyPlain: String, fileName: String, albumId: String? = null
    ): Boolean {
        val sentAt = System.currentTimeMillis()
        val meta = JSONObject().put("fileId", fileId).put("fileKey", fileKeyPlain).put("fileName", fileName)
        albumId?.let { meta.put("albumId", it) }
        pl.sinusoide.sinuschat.util.VideoThumbs.ensure(context, groupId, messageId, fileName)
            ?.let { pl.sinusoide.sinuschat.util.VideoThumbs.putInto(meta, it) }
        val sealed = GroupKeyManager.sealForGroup(context, groupId, meta.toString(), "encAttach") ?: return false
        val payload = merge(JSONObject().put("senderHash", myHash).put("timestamp", sentAt), sealed)
        val resp = postGroupEvent(context, groupId, messageId, "group_attach", payload)
        val ok = resp != null
        SinusChatDatabase.getInstance(context).messageDao().insert(pl.sinusoide.sinuschat.data.MessageEntity(
            id = messageId, conversationId = groupId, senderHash = myHash, text = "", timestampMs = serverTime(resp) ?: sentAt,
            status = if (ok) pl.sinusoide.sinuschat.data.MessageEntity.STATUS_SENT
                     else pl.sinusoide.sinuschat.data.MessageEntity.STATUS_FAILED,
            type = pl.sinusoide.sinuschat.data.MessageEntity.TYPE_ATTACHMENT,
            fileId = fileId, fileKey = fileKeyPlain, attachmentName = fileName, albumId = albumId))
        return ok
    }

    fun voiceDownloads(context: Context, groupId: String, myHash: String): Int =
        pl.sinusoide.sinuschat.util.GroupRoster.members(context, groupId)?.count { it != myHash }?.takeIf { it > 0 }
            ?.let { (it * 2).coerceAtMost(500) } ?: 50

    fun sendVoiceBlocking(
        context: Context, groupId: String, myHash: String, fileId: String, fileKey: String,
        durationSeconds: Int, localFile: java.io.File?, id: String? = null
    ): Boolean {
        val msgId = id ?: java.util.UUID.randomUUID().toString()
        val dao = SinusChatDatabase.getInstance(context).messageDao()
        val seconds = durationSeconds.coerceAtLeast(1)
        localFile?.let { MediaManager.keepVoice(context, groupId, msgId, it) }
        dao.insert(pl.sinusoide.sinuschat.data.MessageEntity(
            id = msgId, conversationId = groupId, senderHash = myHash, text = "", timestampMs = System.currentTimeMillis(),
            status = pl.sinusoide.sinuschat.data.MessageEntity.STATUS_PENDING,
            type = pl.sinusoide.sinuschat.data.MessageEntity.TYPE_VOICE,
            fileId = fileId, fileKey = fileKey, attachmentName = "${seconds}s"))
        val meta = JSONObject().put("fileId", fileId).put("fileKey", fileKey).put("fileName", VOICE_FILE).put("voice", seconds)
        val sealed = GroupKeyManager.sealForGroup(context, groupId, meta.toString(), "encAttach")
        val resp = sealed?.let {
            postGroupEvent(context, groupId, msgId, "group_attach",
                merge(JSONObject().put("senderHash", myHash).put("timestamp", System.currentTimeMillis()), it))
        }
        val ok = resp != null
        serverTime(resp)?.let { dao.updateTimestamp(msgId, it) }
        dao.updateStatus(msgId,
            if (ok) pl.sinusoide.sinuschat.data.MessageEntity.STATUS_SENT
            else pl.sinusoide.sinuschat.data.MessageEntity.STATUS_FAILED)
        return ok
    }

    fun voiceSeconds(meta: JSONObject): Int? =
        if (meta.has("voice")) meta.optInt("voice", 0).coerceIn(0, 24 * 3600) else null

    fun canonicalId(localId: String, myHash: String): String = localId.removeSuffix("_" + myHash.take(16))

    fun incomingTarget(context: Context, groupId: String, raw: String, senderHash: String, myHash: String): String? =
        localTarget(context, groupId, raw.removeSuffix("_" + senderHash.take(16)), myHash)

    fun localTarget(context: Context, groupId: String, canonical: String, myHash: String): String? {
        if (canonical.isEmpty() || canonical.length > 200) return null
        val dao = SinusChatDatabase.getInstance(context).messageDao()
        val sealed = canonical + "_" + myHash.take(16)
        dao.getById(sealed)?.takeIf { it.conversationId == groupId }?.let { return it.id }
        return dao.getById(canonical)?.takeIf { it.conversationId == groupId }?.id
    }

    fun setReaction(context: Context, groupId: String, myHash: String, targetLocalId: String, emoji: String?) {
        AppExecutor.send {
            try {
                MessageRepository.applyReactionPatchBlocking(context, groupId, targetLocalId, myHash, emoji)
                sendPatchBlocking(context, groupId, myHash, KIND_REACT, canonicalId(targetLocalId, myHash), emoji.orEmpty())
            } catch (e: Exception) {
                Log.w(TAG, "reakcja w grupie: ${e.message}")
            }
        }
    }

    fun editMessage(context: Context, groupId: String, myHash: String, targetLocalId: String, newText: String) {
        AppExecutor.send {
            try {
                MessageRepository.applyEditPatchBlocking(context, groupId, myHash, targetLocalId, newText)
                sendPatchBlocking(context, groupId, myHash, KIND_EDIT, canonicalId(targetLocalId, myHash), newText)
            } catch (e: Exception) {
                Log.w(TAG, "edycja w grupie: ${e.message}")
            }
        }
    }

    fun sendPatchBlocking(context: Context, groupId: String, myHash: String, kind: String, target: String, body: String): Boolean {
        val sealed = GroupKeyManager.sealForGroup(context, groupId, body, PATCH_ENC) ?: return false
        sealed.optString("skm").takeIf { it.isNotEmpty() }?.let {
            sealed.remove("skm")
            sealed.put(PATCH_SKM, it)
        }
        val payload = JSONObject().put("senderHash", myHash).put("timestamp", System.currentTimeMillis())
            .put("targetMessageId", target)
        return postGroupEvent(context, groupId, java.util.UUID.randomUUID().toString(), kind, merge(payload, sealed)) != null
    }

    fun openPatch(context: Context, groupId: String, myHash: String, senderHash: String, payload: JSONObject): String? {
        payload.optString(PATCH_SKM).takeIf { it.isNotEmpty() }?.let { skm ->
            return when (val r = pl.sinusoide.sinuschat.crypto.SignalProtocol.groupDecrypt(context, senderHash, skm)) {
                is pl.sinusoide.sinuschat.crypto.SignalProtocol.GroupOpened.Ok -> r.bytes.toString(Charsets.UTF_8)
                pl.sinusoide.sinuschat.crypto.SignalProtocol.GroupOpened.NoKey -> {
                    GroupKeyManager.requestKeyFrom(context, groupId, myHash, senderHash, v2 = true)
                    null
                }
                else -> null
            }
        }
        val enc = payload.optString(PATCH_ENC).takeIf { it.isNotEmpty() } ?: return null
        return GroupKeyManager.decryptFromMember(context, groupId, senderHash, enc) ?: run {
            GroupKeyManager.requestKeyFrom(context, groupId, myHash, senderHash)
            null
        }
    }

    fun sendCaptionCompanionBlocking(context: Context, msg: pl.sinusoide.sinuschat.data.MessageEntity) {
        val side = sideJson(msg.replyToId, msg.replyToText, null, capOf = msg.id)
        val sealed = GroupKeyManager.sealForGroup(context, msg.conversationId, msg.text, "enc", side) ?: return
        val payload = JSONObject().put("senderHash", msg.senderHash).put("timestamp", msg.timestampMs)
        postGroupEvent(context, msg.conversationId, msg.id + MessageRepository.CAPTION_SUFFIX, "msg", merge(payload, sealed))
    }

    fun sideOf(msg: pl.sinusoide.sinuschat.data.MessageEntity): String? {
        val side = sideJson(msg.replyToId, msg.replyToText, MessageRepository.wireTranslation(msg))
        return (side?.let { JSONObject(it) } ?: JSONObject()).also { Accounts.putInto(it, msg) }.takeIf { it.length() > 0 }?.toString()
    }

    fun sideJson(replyId: String?, replyText: String?, translation: JSONObject?, capOf: String? = null): String? {
        if (replyId == null && translation == null && capOf == null) return null
        val o = JSONObject()
        replyId?.let { o.put("id", it).put("text", replyText.orEmpty()) }
        translation?.let { o.put("tr", it) }
        capOf?.let { o.put("capOf", it) }
        return o.toString()
    }

    fun merge(into: JSONObject, from: JSONObject): JSONObject {
        for (k in from.keys()) into.put(k, from.get(k))
        return into
    }

    fun serverTime(resp: JSONObject?): Long? = resp?.optLong("createdAt", 0L)?.takeIf { it > 0L }

    fun postGroupEvent(context: Context, groupId: String, messageId: String, kind: String, payload: JSONObject): JSONObject? {
        val payloadB64 = android.util.Base64.encodeToString(
            payload.toString().toByteArray(Charsets.UTF_8), android.util.Base64.NO_WRAP)
        if (HiddenGroups.isHidden(groupId)) return HiddenGroups.post(context, groupId, messageId, kind, payloadB64)
        return null
    }
}
