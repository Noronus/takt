package app.takt.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionPool
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class ApiException(message: String, val status: Int = 0) : Exception(message)

private val JSON_TYPE = "application/json; charset=utf-8".toMediaType()

/** LAN, VPN (incl. NetBird 100.64.0.0/10) and local names. Only these may be reached without TLS. */
fun isPrivateHost(host: String): Boolean {
    val h = host.lowercase().trimEnd('.')
    if (h == "localhost" || !h.contains('.') && !h.contains(':')) return true
    if (listOf(".local", ".lan", ".home.arpa", ".internal", ".netbird.cloud", ".netbird.selfhosted").any { h.endsWith(it) }) return true
    val p = h.split('.').mapNotNull { it.toIntOrNull() }
    if (p.size == 4 && h.count { it == '.' } == 3) {
        val (a, b) = p
        return a == 10 || a == 127 || (a == 172 && b in 16..31) || (a == 192 && b == 168) || (a == 100 && b in 64..127)
    }
    // IPv6 literal: loopback, unique local fc00::/7, link-local fe80::/10
    val v6 = h.trim('[', ']')
    return v6 == "::1" || v6.startsWith("fc") || v6.startsWith("fd") || v6.startsWith("fe8") || v6.startsWith("fe9") || v6.startsWith("fea") || v6.startsWith("feb")
}

/**
 * Small HTTP client tuned for bad mobile networks: short timeouts, a few quick retries
 * with backoff, every call cancellable. The UI never waits on this without a cache.
 */
class Api(private val prefs: Prefs) {
    val json = Json { ignoreUnknownKeys = true; coerceInputValues = true; explicitNulls = false }

    private val client = OkHttpClient.Builder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(7, TimeUnit.SECONDS)
        .writeTimeout(5, TimeUnit.SECONDS)
        .callTimeout(12, TimeUnit.SECONDS)
        .connectionPool(ConnectionPool(4, 2, TimeUnit.MINUTES))
        .retryOnConnectionFailure(true)
        .build()

    /** The LAN/VPN address did not answer: skip it until then (reset when the network changes). */
    @Volatile private var localDownUntil = 0L
    /** "LAN/VPN" or "Internet": which address answered last, for the settings screen. */
    @Volatile var lastRoute: String = ""
        private set

    /** Call when the device switches networks (Wi-Fi, mobile, VPN): the LAN/VPN address is tried again. */
    fun networkChanged() { localDownUntil = 0L }

    // the LAN/VPN address answers fast or not at all: give up quickly, then take the internet address
    private val localClient by lazy {
        client.newBuilder()
            .connectTimeout(1500, TimeUnit.MILLISECONDS)
            .callTimeout(8, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .build()
    }

    private fun url(path: String, params: Map<String, String?>, server: String = prefs.server): String {
        val base = server.trimEnd('/')
        if (base.isBlank()) throw ApiException("Kein Server eingestellt (Einstellungen)")
        val parsed = (base + path).toHttpUrlOrNull() ?: throw ApiException("Server-URL ungültig")
        // plain HTTP only inside LAN/VPN: over the internet the token would travel readable
        if (!parsed.isHttps && !isPrivateHost(parsed.host)) throw ApiException("Unverschlüsselt nur im LAN/VPN – Adresse mit https:// eingeben")
        val b = parsed.newBuilder()
        params.forEach { (k, v) -> if (v != null) b.addQueryParameter(k, v) }
        return b.build().toString()
    }

    private suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) { if (cont.isActive) cont.resumeWithException(e) }
            override fun onResponse(call: Call, response: Response) { cont.resume(response) }
        })
        cont.invokeOnCancellation { runCatching { cancel() } }
    }

    /**
     * Returns body text, or null for 304. Retries network errors and 5xx up to [attempts] times.
     * Runs entirely on the IO dispatcher: reading the body is blocking network I/O.
     */
    suspend fun get(path: String, params: Map<String, String?> = emptyMap(), etag: String? = null, attempts: Int = 3): Pair<String?, String?> =
        withContext(Dispatchers.IO) { exchange(path, params, etag, attempts, null) }

    /**
     * POSTs a JSON body (feedback with screenshots, several MB) and returns the answer. Longer timeouts than for
     * the small GET answers. Retried like [get], so the body must make a repeat harmless (the server dedupes by id).
     */
    suspend fun postJson(path: String, body: String, attempts: Int = 2): String =
        withContext(Dispatchers.IO) { exchange(path, emptyMap(), null, attempts, body.toRequestBody(JSON_TYPE)).first ?: "" }

    // uploads take long on a slow mobile network: 8 screenshots are a few MB
    private val uploadClient by lazy {
        client.newBuilder().writeTimeout(30, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).callTimeout(120, TimeUnit.SECONDS).build()
    }
    private val uploadLocalClient by lazy {
        localClient.newBuilder().writeTimeout(30, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).callTimeout(120, TimeUnit.SECONDS).build()
    }

    private suspend fun exchange(path: String, params: Map<String, String?>, etag: String?, attempts: Int, post: RequestBody?): Pair<String?, String?> {
        // LAN/VPN address first, as long as it answers: inside the VPN the public address may be refused by the
        // proxy (the request arrives there from a private address that has no country)
        val local = prefs.localServer
        if (local.isNotBlank() && System.currentTimeMillis() >= localDownUntil) {
            try {
                val lu = url(path, params, local)
                val rb = Request.Builder().url(lu)
                if (prefs.token.isNotBlank()) rb.header("Authorization", "Bearer ${prefs.token}")
                if (etag != null) rb.header("If-None-Match", etag)
                if (post != null) rb.post(post)
                (if (post != null) uploadLocalClient else localClient).newCall(rb.build()).await().use { r ->
                    if (r.code == 304) { lastRoute = "LAN/VPN"; return null to etag }
                    val body = r.body?.string() ?: ""
                    if (r.isSuccessful) { lastRoute = "LAN/VPN"; return body to r.header("ETag") }
                    // the server itself answered: its error counts (a wrong token is wrong on both addresses)
                    if (r.code in 400..499) throw ApiException(errorText(body) ?: "Server-Fehler ${r.code}", r.code)
                }
            } catch (e: ApiException) {
                if (e.status in 400..499) throw e
                localDownUntil = System.currentTimeMillis() + 60_000
            } catch (e: IOException) {
                localDownUntil = System.currentTimeMillis() + 60_000
            }
        }
        val u = url(path, params)
        var last: Exception? = null
        repeat(attempts) { i ->
            if (i > 0) delay(if (i == 1) 400L else 1500L)
            try {
                val rb = Request.Builder().url(u)
                if (prefs.token.isNotBlank()) rb.header("Authorization", "Bearer ${prefs.token}")
                if (etag != null) rb.header("If-None-Match", etag)
                if (post != null) rb.post(post)
                (if (post != null) uploadClient else client).newCall(rb.build()).await().use { r ->
                    if (r.code == 304) { lastRoute = "Internet"; return null to etag }
                    val body = r.body?.string() ?: ""
                    if (r.isSuccessful) { lastRoute = "Internet"; return body to r.header("ETag") }
                    val msg = errorText(body)
                        // no JSON error: not from Takt but from the proxy in front (country or IP block list)
                        ?: if (r.code == 403) "Vom Proxy abgelehnt (Land oder IP gesperrt). Anderes Netz probieren oder in den Einstellungen die Adresse im LAN/VPN eintragen."
                        else "Server-Fehler ${r.code}"
                    val ex = ApiException(msg, r.code)
                    if (r.code in 400..499) throw ex
                    last = ex
                }
            } catch (e: ApiException) {
                if (e.status in 400..499) throw e
                last = e
            } catch (e: IOException) {
                last = e
            }
        }
        throw ApiException(friendly(last))
    }

    /** The "error" text of a JSON error answer from Takt, or null if the body is something else. */
    private fun errorText(body: String): String? =
        runCatching { json.parseToJsonElement(body).let { (it as? kotlinx.serialization.json.JsonObject)?.get("error")?.toString()?.trim('"') } }.getOrNull()

    private fun friendly(e: Exception?): String = when (e) {
        is ApiException -> e.message ?: "Fehler"
        is java.net.SocketTimeoutException -> "Zeitüberschreitung – Netz zu langsam"
        is java.net.UnknownHostException, is java.net.ConnectException, is java.net.NoRouteToHostException ->
            "Server nicht erreichbar (VPN an?)"
        else -> e?.message ?: "Netzwerkfehler"
    }

    suspend inline fun <reified T> getJson(path: String, params: Map<String, String?> = emptyMap(), attempts: Int = 3): T {
        val (body, _) = get(path, params, attempts = attempts)
        return withContext(Dispatchers.Default) { json.decodeFromString<T>(body ?: throw ApiException("leere Antwort")) }
    }
}
