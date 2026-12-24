package pl.sinusoide.sinuschat.network

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException

class SessionKeeper(
    baseUrl: String,
    private val current: () -> String?,
    private val save: (old: String, fresh: String) -> Unit,
    private val now: () -> Long
) : Interceptor {

    sealed interface Outcome {
        data class Fresh(val token: String) : Outcome
        data object Refused : Outcome
        data object Offline : Outcome
    }

    private val api = baseUrl.toHttpUrl()
    private val refreshUrl = api.newBuilder().encodedPath(REFRESH_PATH).build()
    private var refused: Pair<String, Long>? = null

    fun expired(token: String): Boolean = expiryMs(token)?.let { it <= now() + EARLY_MS } ?: false

    @Synchronized
    fun renew(token: String, send: (Request) -> Response): Outcome {
        val held = current() ?: return Outcome.Refused
        if (held != token && !expired(held)) return Outcome.Fresh(held)
        refused?.let { (old, at) -> if (old == held && now() - at in 0 until REFUSED_MS) return Outcome.Refused }
        val request = Request.Builder().url(refreshUrl)
            .header(HEADER, BEARER + held)
            .post("{}".toRequestBody(JSON))
            .build()
        return try {
            send(request).use { resp ->
                val fresh = if (resp.isSuccessful) TOKEN.find(resp.body?.string().orEmpty())?.groupValues?.get(1) else null
                when {
                    !fresh.isNullOrBlank() -> {
                        save(held, fresh)
                        Outcome.Fresh(fresh)
                    }
                    resp.code in REFUSED_CODES -> {
                        refused = held to now()
                        Outcome.Refused
                    }
                    else -> Outcome.Offline
                }
            }
        } catch (_: IOException) {
            Outcome.Offline
        }
    }

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val given = request.header(HEADER)?.takeIf { it.startsWith(BEARER) }?.removePrefix(BEARER)
        val ours = request.url.host == api.host && request.url.port == api.port && request.url.encodedPath !in OPEN_PATHS
        if (given.isNullOrBlank() || !ours) return chain.proceed(request)

        var used: String = given
        if (expired(given)) (renew(given, chain::proceed) as? Outcome.Fresh)?.let { used = it.token }
        val resp = chain.proceed(if (used == given) request else request.withToken(used))
        if (resp.code != 401 || request.body?.isOneShot() == true) return resp
        if (!expired(used) && !resp.peekBody(PEEK).string().contains(EXPIRED_CODE)) return resp
        val answer = resp.body?.string().orEmpty()
        val type = resp.body?.contentType()
        resp.close()
        val fresh = (renew(used, chain::proceed) as? Outcome.Fresh)?.token
        if (fresh == null || fresh == used) return resp.newBuilder().body(okhttp3.ResponseBody.create(type, answer)).build()
        return chain.proceed(request.withToken(fresh))
    }

    private fun Request.withToken(token: String) = newBuilder().header(HEADER, BEARER + token).build()

    companion object {
        const val EXPIRED_CODE = "token_expired"
        private const val REFRESH_PATH = "/api/token/refresh"
        private const val HEADER = "Authorization"
        private const val BEARER = "Bearer "
        private const val EARLY_MS = 60_000L
        private const val REFUSED_MS = 10 * 60_000L
        private const val PEEK = 2048L
        private val REFUSED_CODES = setOf(401, 403, 404, 409)
        private val OPEN_PATHS = setOf(REFRESH_PATH, "/api/register", "/api/auth/verify")
        private val JSON = "application/json; charset=utf-8".toMediaType()
        private val TOKEN = Regex("\"token\"\\s*:\\s*\"([^\"\\\\]+)\"")
        private val EXP = Regex("\"exp\"\\s*:\\s*(\\d{1,15})")

        fun expiryMs(token: String): Long? = runCatching {
            val json = String(java.util.Base64.getUrlDecoder().decode(token.split(".")[1]), Charsets.UTF_8)
            EXP.find(json)?.groupValues?.get(1)?.toLong()?.times(1000L)
        }.getOrNull()?.takeIf { it > 0L }
    }
}
