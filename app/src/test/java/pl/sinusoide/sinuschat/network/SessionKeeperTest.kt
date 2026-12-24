package pl.sinusoide.sinuschat.network

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.Base64
import java.util.Collections
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class SessionKeeperTest {

    private val start = 1_800_000_000_000L
    private var now = start
    @Volatile private var held: String? = null
    private val seen: MutableList<String> = Collections.synchronizedList(mutableListOf())
    private var refresh: () -> Pair<Int, String> = { 200 to "{\"token\":\"$fresh\"}" }
    private var strict = true

    private fun token(expMs: Long, tag: String): String {
        val body = Base64.getUrlEncoder().withoutPadding().encodeToString("{\"sub\":\"$tag\",\"exp\":${expMs / 1000}}".toByteArray())
        return "h.$body.$tag"
    }

    private val old = token(start - 1_000, "old")
    private val fresh = token(start + 30L * 24 * 3600 * 1000, "fresh")

    private val keeper = SessionKeeper(
        "https://api.example.test",
        current = { held },
        save = { was, now -> if (held == was) held = now },
        now = { now }
    )

    private val client = OkHttpClient.Builder().addInterceptor(keeper).addInterceptor { chain ->
        val req = chain.request()
        val sent = req.header("Authorization").orEmpty().removePrefix("Bearer ")
        seen += "${req.url.encodedPath} ${sent.substringAfterLast('.')}"
        val (code, text) = when {
            req.url.encodedPath == "/api/token/refresh" -> refresh()
            sent == old && strict -> 401 to "{\"error\":\"x\",\"code\":\"token_expired\"}"
            else -> 200 to "{\"ok\":true}"
        }
        Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(code).message("m")
            .body(text.toResponseBody("application/json".toMediaType())).build()
    }.build()

    private fun get(path: String, token: String?, host: String = "api.example.test"): Pair<Int, String> {
        val req = Request.Builder().url("https://$host$path").apply { token?.let { header("Authorization", "Bearer $it") } }.build()
        return client.newCall(req).execute().use { it.code to it.body!!.string() }
    }

    @Test
    fun expiredSessionIsRenewedBeforeTheRequest() {
        held = old
        assertEquals(200, get("/api/a", old).first)
        assertEquals(listOf("/api/token/refresh old", "/api/a fresh"), seen.toList())
        assertEquals(fresh, held)
        seen.clear()
        assertEquals(200, get("/api/b", old).first)
        assertEquals(listOf("/api/b fresh"), seen.toList())
    }

    @Test
    fun wrongPhoneClockIsCoveredByTheAnswer() {
        held = old
        now = start - 3_600_000
        val body = "{\"a\":1}".toRequestBody("application/json".toMediaType())
        val req = Request.Builder().url("https://api.example.test/api/a").header("Authorization", "Bearer $old").post(body).build()
        client.newCall(req).execute().use { assertEquals(200, it.code) }
        assertEquals(listOf("/api/a old", "/api/token/refresh old", "/api/a fresh"), seen.toList())
    }

    @Test
    fun refusalKeepsTheAnswerAndDoesNotRepeat() {
        held = old
        refresh = { 401 to "{\"error\":\"Brak autoryzacji\"}" }
        val (code, text) = get("/api/a", old)
        assertEquals(401, code)
        assertTrue("token_expired" in text)
        get("/api/b", old)
        assertEquals(1, seen.count { it.startsWith("/api/token/refresh") })
        assertEquals(old, held)
        now += 11 * 60_000
        refresh = { 200 to "{\"token\":\"$fresh\"}" }
        assertEquals(200, get("/api/c", old).first)
        assertEquals(fresh, held)
    }

    @Test
    fun oldServerStillAcceptsTheOldSessionWhenRefreshFails() {
        held = old
        strict = false
        refresh = { throw IOException("offline") }
        assertEquals(200, get("/api/a", old).first)
        assertEquals("/api/a old", seen.last())
        assertEquals(old, held)
        refresh = { 500 to "" }
        assertTrue(keeper.renew(old) { client.newCall(it).execute() } is SessionKeeper.Outcome.Offline)
    }

    @Test
    fun nothingIsSentElsewhereOrWithoutASession() {
        held = old
        get("/file", old, host = "example.org")
        get("/api/register", old)
        get("/api/a", null)
        assertEquals(listOf("/file old", "/api/register old", "/api/a "), seen.toList())
        seen.clear()
        held = null
        assertEquals(401, get("/api/a", old).first)
        assertEquals(listOf("/api/a old"), seen.toList())
    }

    @Test
    fun manyRequestsRenewOnce() {
        held = old
        val pool = Executors.newFixedThreadPool(8)
        val codes = (1..24).map { i -> pool.submit<Int> { get("/api/$i", old).first } }.map { it.get(20, TimeUnit.SECONDS) }
        pool.shutdown()
        assertTrue(codes.all { it == 200 })
        assertEquals(1, seen.count { it.startsWith("/api/token/refresh") })
    }

    @Test
    fun expiryIsReadFromTheToken() {
        assertEquals(start - 1_000, SessionKeeper.expiryMs(old))
        assertNull(SessionKeeper.expiryMs("byle co"))
        assertFalse(keeper.expired("byle co"))
        assertTrue(keeper.expired(old))
        assertFalse(keeper.expired(fresh))
    }
}
