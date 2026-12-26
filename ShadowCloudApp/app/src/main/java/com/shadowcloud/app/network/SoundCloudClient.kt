package com.shadowcloud.app.network

import android.util.Base64
import android.util.Log
import com.shadowcloud.app.data.Comment
import com.shadowcloud.app.data.DiagnosticResult
import com.shadowcloud.app.data.DpiStrategy
import com.shadowcloud.app.data.Playlist
import com.shadowcloud.app.data.ResolveResult
import com.shadowcloud.app.data.SettingsStore
import com.shadowcloud.app.data.StreamCodec
import com.shadowcloud.app.data.StreamInfo
import com.shadowcloud.app.data.Track
import com.shadowcloud.app.data.Transcoding
import com.shadowcloud.app.data.UserProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.TimeUnit

/**
 * Reverse-engineered SoundCloud API v2 client ported from soundiya's `src/soundcloud.rs`.
 *
 * - Works anonymously by default (scrapes and caches the 32-char web `client_id`).
 * - Supports account login via classic (`2-...`) or JWT (`eyJ...`) OAuth tokens.
 * - Routes every request dynamically through [DpiBypassProxy] when DPI bypass is enabled.
 */
class SoundCloudClient(
    private val proxy: DpiBypassProxy,
    private val settingsStore: SettingsStore
) {

    companion object {
        private const val TAG = "SoundCloudClient"
        const val API = "https://api-v2.soundcloud.com"
        const val MOBILE_API = "https://api-mobile.soundcloud.com"
        const val AUTH_API = "https://api-auth.soundcloud.com"
        const val AUTH_WEB = "https://secure.soundcloud.com/web-auth"
        const val HOME = "https://soundcloud.com/"
        const val ASSETS = "https://a-v2.sndcdn.com/assets/"
        const val ANDROID_CLIENT_ID = "SSdQ80vM8nLPhbDBylHl2JFK6ElhBr9B"
        private const val OBFUSCATED_CLIENT_SECRET = "Pg0bIiANHi88RxlgQWAnFAcyAR4kMgYlMGMYL20eMGs="
        private const val OBFUSCATOR_KEY = "VkIjYfvMq2U4v0IdSD1vtjuncSVbXnhZtOloUMiR773TMhx1yeYhN8YLnkrx"
        const val ANDROID_APP_ID = 384050
        const val REDIRECT_URI = "sc://auth"

        private fun deobfuscateSecret(encoded: String = OBFUSCATED_CLIENT_SECRET): String {
            val decoded = String(Base64.decode(encoded, Base64.DEFAULT), Charsets.UTF_8)
            val sb = StringBuilder()
            val len = minOf(decoded.length, OBFUSCATOR_KEY.length)
            for (i in 0 until len) {
                sb.append((decoded[i].code xor OBFUSCATOR_KEY[i].code).toChar())
            }
            return sb.toString()
        }

        private fun authSignatureHeader(clientId: String, secret: String): String {
            val raw = "$clientId:$secret".toByteArray(Charsets.UTF_8)
            val digest = MessageDigest.getInstance("SHA-256").digest(raw)
            return Base64.encodeToString(digest, Base64.NO_WRAP or Base64.URL_SAFE or Base64.NO_PADDING)
        }
        private const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
        private const val REJECTED_COOLDOWN_MS = 10L * 60L * 1000L
        private const val REFRESH_BUFFER_MS = 2L * 60L * 1000L

        data class PkcePair(val verifier: String, val challenge: String)
        data class TokenPair(val accessToken: String, val refreshToken: String?, val expiresAtMs: Long)

        /**
         * Generates an S256 PKCE verifier/challenge pair matching `Hasher.smali`.
         */
        fun generatePkcePair(): PkcePair {
            val bytes = ByteArray(32)
            SecureRandom().nextBytes(bytes)
            val verifier = Base64.encodeToString(bytes, Base64.NO_WRAP or Base64.URL_SAFE or Base64.NO_PADDING)
            val digest = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))
            val challenge = Base64.encodeToString(digest, Base64.NO_WRAP or Base64.URL_SAFE or Base64.NO_PADDING)
            return PkcePair(verifier, challenge)
        }

        /**
         * Builds the official Android OAuth 2.0 + PKCE web-auth URL reverse-engineered
         * from `WebAuthenticationHandler.smali`.
         */
        fun buildPkceAuthUrl(
            codeChallenge: String,
            deviceId: String,
            locale: String = "ru",
            clientId: String = ANDROID_CLIENT_ID
        ): String {
            fun enc(v: String) = URLEncoder.encode(v, "UTF-8")
            return "$AUTH_WEB?" +
                "client_id=${enc(clientId)}" +
                "&app_id=$ANDROID_APP_ID" +
                "&device_id=${enc(deviceId)}" +
                "&start_view=sign_in" +
                "&redirect_uri=${enc(REDIRECT_URI)}" +
                "&response_type=code" +
                "&code_challenge=${enc(codeChallenge)}" +
                "&code_challenge_method=S256" +
                "&ui_evo=true&stand_alone=true&tracking=local&show_confirmation=true&theme=dark" +
                "&locale=${enc(locale)}"
        }

        fun validClientId(id: String): Boolean =
            id.length == 32 && id.all { it.isLetterOrDigit() && it.code < 128 }

        /**
         * Extracts an OAuth token from a bare token, `Authorization: OAuth ...`,
         * a cURL command, or an `oauth_token=` cookie string.
         */
        fun cleanToken(input: String): String? {
            val flat = input.map { ch ->
                if (ch in ";=\"',:\\^") ' ' else ch
            }.joinToString("")
            val parts = flat.split(Regex("\\s+")).filter { it.isNotEmpty() }

            fun looksLikeClassic(p: String): Boolean {
                val segs = p.split('-')
                return segs.size >= 4 && segs.take(3).all { s -> s.isNotEmpty() && s.all { it.isDigit() } }
            }

            fun looksLikeJwt(p: String): Boolean {
                val segs = p.split('.')
                return p.startsWith("eyJ") && p.length >= 40 && segs.size == 3 &&
                    segs.all { s -> s.isNotEmpty() && s.all { it.isLetterOrDigit() || it == '-' || it == '_' } }
            }

            return parts.firstOrNull(::looksLikeClassic) ?: parts.firstOrNull(::looksLikeJwt)
        }
    }

    @Volatile
    var upstreamProxy: String = ""

    private fun parseUpstreamProxy(): Proxy? {
        val raw = upstreamProxy.trim()
        if (raw.isEmpty()) return null
        return try {
            val isSocks = raw.startsWith("socks5://", ignoreCase = true) || raw.startsWith("socks://", ignoreCase = true)
            val stripped = raw
                .removePrefix("socks5://").removePrefix("socks://")
                .removePrefix("http://").removePrefix("https://")
                .trimEnd('/')
            val colon = stripped.lastIndexOf(':')
            if (colon <= 0 || colon == stripped.lastIndex) return null
            val host = stripped.substring(0, colon).trim('[', ']')
            val port = stripped.substring(colon + 1).toIntOrNull() ?: return null
            Proxy(
                if (isSocks) Proxy.Type.SOCKS else Proxy.Type.HTTP,
                java.net.InetSocketAddress(host, port)
            )
        } catch (_: Exception) {
            null
        }
    }

    private val dynamicProxySelector = object : ProxySelector() {
        override fun select(uri: URI?): List<Proxy> {
            parseUpstreamProxy()?.let { return listOf(it) }
            val p = proxy.javaProxy()
            return if (p != null) listOf(p) else listOf(Proxy.NO_PROXY)
        }

        override fun connectFailed(uri: URI?, sa: SocketAddress?, ioe: IOException?) {
            Log.w(TAG, "Proxy connect failed for $uri: ${ioe?.message}")
        }
    }

    val httpClient: OkHttpClient = OkHttpClient.Builder()
        .proxySelector(dynamicProxySelector)
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .addInterceptor { chain ->
            val builder = chain.request().newBuilder()
                .header("User-Agent", USER_AGENT)
            // When DPI bypass is active, don't reuse connections across requests so each
            // new handshake goes through the ClientHello splitter cleanly.
            if (upstreamProxy.isBlank() && proxy.enabled && proxy.strategy != DpiStrategy.PLAIN) {
                builder.header("Connection", "close")
            }
            chain.proceed(builder.build())
        }
        .build()

    val mediaHttpClient: OkHttpClient = OkHttpClient.Builder()
        .proxySelector(dynamicProxySelector)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.SECONDS) // Long audio streams have no whole-read timeout
        .followRedirects(true)
        .addInterceptor { chain ->
            val req = chain.request().newBuilder()
                .header("User-Agent", USER_AGENT)
                .build()
            chain.proceed(req)
        }
        .build()

    // Separate low-concurrency client for artwork images so blocked CDN hosts (e.g. i1.sndcdn.com)
    // can never starve ExoPlayer audio streaming or API calls.
    val imageHttpClient: OkHttpClient = OkHttpClient.Builder()
        .proxySelector(dynamicProxySelector)
        .dispatcher(okhttp3.Dispatcher().apply {
            maxRequests = 6
            maxRequestsPerHost = 2
        })
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .followRedirects(true)
        .addInterceptor { chain ->
            val req = chain.request().newBuilder()
                .header("User-Agent", USER_AGENT)
                .build()
            chain.proceed(req)
        }
        .build()

    private val clientIdMutex = Mutex()
    private val refreshMutex = Mutex()

    @Volatile
    private var cachedClientId: String? = ANDROID_CLIENT_ID

    @Volatile
    private var oauthToken: String? = null

    @Volatile
    private var refreshToken: String? = null

    @Volatile
    private var tokenExpiresAtMs: Long = 0L

    @Volatile
    private var cachedUserId: Long? = null

    @Volatile
    private var tokenRejectedAt: Long = 0L

    fun syncFromSettings(
        clientId: String?,
        token: String?,
        refreshToken: String? = null,
        expiresAtMs: Long = 0L
    ) {
        if (!clientId.isNullOrBlank() && validClientId(clientId)) {
            cachedClientId = clientId
        }
        if (token != oauthToken) {
            oauthToken = token?.takeIf { it.isNotBlank() }
            cachedUserId = null
            tokenRejectedAt = 0L
        }
        if (!refreshToken.isNullOrBlank()) {
            this.refreshToken = refreshToken
        } else if (token.isNullOrBlank()) {
            this.refreshToken = null
        }
        if (expiresAtMs > 0L) {
            this.tokenExpiresAtMs = expiresAtMs
        } else if (token.isNullOrBlank()) {
            this.tokenExpiresAtMs = 0L
        }
    }

    /**
     * Exchanges an OAuth 2.0 PKCE authorization code (`sc://auth?code=...`) for
     * an access token + refresh token pair via `POST https://api-mobile.soundcloud.com/oauth/token`.
     */
    suspend fun exchangeAuthCode(
        code: String,
        codeVerifier: String,
        clientId: String = ANDROID_CLIENT_ID
    ): TokenPair = withContext(Dispatchers.IO) {
        val body = FormBody.Builder()
            .add("grant_type", "authorization_code")
            .add("client_id", clientId)
            .add("code", code)
            .add("redirect_uri", REDIRECT_URI)
            .add("code_verifier", codeVerifier)
            .build()
        val secret = deobfuscateSecret()
        val authHeader = authSignatureHeader(clientId, secret)
        val endpoints = listOf("$AUTH_API/oauth/token", "https://secure.soundcloud.com/oauth/token", "$MOBILE_API/oauth/token")
        var lastError = ""
        for (endpoint in endpoints) {
            val req = Request.Builder()
                .url(endpoint)
                .header("Accept-Charset", "UTF-8")
                .header("Authorization", authHeader)
                .header("Content-Type", "application/x-www-form-urlencoded")
                .post(body)
                .build()
            httpClient.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                Log.i("ShadowCloudAuth", "Token exchange $endpoint -> HTTP ${resp.code}")
                if (resp.isSuccessful) {
                    val json = JSONObject(raw)
                    val access = json.optString("access_token", "")
                    if (access.isBlank()) throw IOException("Ответ /oauth/token не содержит access_token")
                    val refresh = json.optString("refresh_token", "").takeIf { it.isNotBlank() }
                    val expiresIn = json.optLong("expires_in", 86400L)
                    val expiresAt = System.currentTimeMillis() + expiresIn * 1000L
                    oauthToken = access
                    refreshToken = refresh
                    tokenExpiresAtMs = expiresAt
                    tokenRejectedAt = 0L
                    return@withContext TokenPair(access, refresh, expiresAt)
                }
                Log.e("ShadowCloudAuth", "Token exchange $endpoint error: $raw")
                lastError = "HTTP ${resp.code}: $raw"
                if (resp.code != 404) {
                    throw IOException("OAuth token exchange $lastError")
                }
            }
        }
        throw IOException("OAuth token exchange failed: $lastError")
    }

    /**
     * Refreshes an expiring access token using `refresh_token` against
     * `POST https://api-mobile.soundcloud.com/oauth/token` (matching `ApiMobileAuthTokenRefresh.smali`).
     */
    suspend fun refreshAccessToken(force: Boolean = false): String? = refreshMutex.withLock {
        val rt = refreshToken ?: return@withLock null
        val now = System.currentTimeMillis()
        if (!force && tokenExpiresAtMs > 0L && now + REFRESH_BUFFER_MS < tokenExpiresAtMs) {
            return@withLock oauthToken
        }
        withContext(Dispatchers.IO) {
            try {
                val body = FormBody.Builder()
                    .add("grant_type", "refresh_token")
                    .add("client_id", ANDROID_CLIENT_ID)
                    .add("refresh_token", rt)
                    .build()
                val req = Request.Builder()
                    .url("$AUTH_API/oauth/token")
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .post(body)
                    .build()
                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        Log.w(TAG, "Token refresh failed: HTTP ${resp.code}")
                        return@withContext null
                    }
                    val json = JSONObject(resp.body?.string().orEmpty())
                    val newAccess = json.optString("access_token", "").takeIf { it.isNotBlank() }
                        ?: return@withContext null
                    val newRefresh = json.optString("refresh_token", "").takeIf { it.isNotBlank() } ?: rt
                    val expiresIn = json.optLong("expires_in", 86400L)
                    val expiresAt = System.currentTimeMillis() + expiresIn * 1000L
                    oauthToken = newAccess
                    refreshToken = newRefresh
                    tokenExpiresAtMs = expiresAt
                    tokenRejectedAt = 0L
                    settingsStore.setOAuthToken(newAccess, refreshToken = newRefresh, expiresAtMs = expiresAt)
                    Log.i(TAG, "OAuth token refreshed successfully")
                    newAccess
                }
            } catch (e: Exception) {
                Log.w(TAG, "Token refresh exception: ${e.message}")
                null
            }
        }
    }

    fun isLoggedIn(): Boolean = !oauthToken.isNullOrBlank()

    suspend fun getClientId(forceRefresh: Boolean = false): String = clientIdMutex.withLock {
        if (!forceRefresh) {
            cachedClientId?.let { return@withLock it }
        }
        val scraped = scrapeClientId()
        cachedClientId = scraped
        settingsStore.setClientId(scraped)
        scraped
    }

    private suspend fun scrapeClientId(): String = withContext(Dispatchers.IO) {
        val page = fetchText(HOME)
        val scriptRegex = Regex("""<script[^>]+src="([^"]+)"""")
        val scripts = scriptRegex.findAll(page)
            .map { it.groupValues[1] }
            .filter { it.startsWith(ASSETS) && it.endsWith(".js") }
            .toList()
            .reversed()

        var lastError = ""
        for (src in scripts) {
            try {
                val js = fetchText(src)
                findClientId(js)?.let { return@withContext it }
            } catch (e: Exception) {
                lastError = e.message.orEmpty()
            }
        }
        throw IOException(
            if (lastError.isEmpty()) "Не удалось найти client_id SoundCloud"
            else "Не удалось найти client_id SoundCloud ($lastError)"
        )
    }

    private fun findClientId(js: String): String? {
        val patterns = listOf("client_id:\"", "client_id=\"", "\"client_id\":\"")
        for (pattern in patterns) {
            var from = 0
            while (true) {
                val idx = js.indexOf(pattern, from)
                if (idx < 0) break
                val start = idx + pattern.length
                if (start + 32 <= js.length) {
                    val candidate = js.substring(start, start + 32)
                    if (validClientId(candidate)) return candidate
                }
                from = start
            }
        }
        return null
    }

    private fun fetchText(url: String): String {
        var lastError: Exception? = null
        repeat(2) {
            try {
                val req = Request.Builder().url(url).get().build()
                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        throw IOException("HTTP ${resp.code}")
                    }
                    return resp.body?.string().orEmpty()
                }
            } catch (e: Exception) {
                lastError = e
            }
        }
        throw lastError ?: IOException("Request failed: $url")
    }

    private suspend fun apiCall(
        method: String,
        url: String,
        params: List<Pair<String, String>> = emptyList(),
        requireAuth: Boolean = false
    ): String = withContext(Dispatchers.IO) {
        val rawToken = oauthToken
        if (requireAuth && rawToken.isNullOrBlank()) {
            throw IOException("Требуется вход в аккаунт")
        }
        if (!rawToken.isNullOrBlank() && !refreshToken.isNullOrBlank() &&
            tokenExpiresAtMs > 0L && System.currentTimeMillis() + REFRESH_BUFFER_MS >= tokenExpiresAtMs
        ) {
            refreshAccessToken(force = false)
        }
        val effectiveToken = oauthToken
        val recentlyRejected = tokenRejectedAt > 0 &&
            (System.currentTimeMillis() - tokenRejectedAt) < REJECTED_COOLDOWN_MS
        val tokenToTry = if (!requireAuth && recentlyRejected && method == "GET") null else effectiveToken

        val attempts = if (!tokenToTry.isNullOrBlank() && method == "GET" && !requireAuth) 3 else 2
        var lastError = ""
        for (attempt in 0 until attempts) {
            val id = getClientId(forceRefresh = attempt > 0 && lastError.contains("401"))
            val urlBuilder = url.toHttpUrl().newBuilder()
                .addQueryParameter("client_id", id)
            for ((k, v) in params) {
                urlBuilder.addQueryParameter(k, v)
            }
            val reqBuilder = Request.Builder().url(urlBuilder.build())
            when (method) {
                "GET" -> reqBuilder.get()
                "PUT" -> reqBuilder.put("".toRequestBody("application/json".toMediaType()))
                "POST" -> reqBuilder.post("".toRequestBody("application/json".toMediaType()))
                "DELETE" -> reqBuilder.delete()
                else -> reqBuilder.method(method, null)
            }
            if (!tokenToTry.isNullOrBlank() && (requireAuth || attempt < 2)) {
                reqBuilder.header("Authorization", "OAuth $tokenToTry")
            }
            try {
                httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                    if (resp.isSuccessful) {
                        if (attempt >= 2 && !tokenToTry.isNullOrBlank()) {
                            tokenRejectedAt = System.currentTimeMillis()
                        }
                        return@withContext resp.body?.string().orEmpty()
                    }
                    lastError = if (resp.code == 401 || resp.code == 403) "HTTP 401" else "HTTP ${resp.code}"
                    if (resp.code !in listOf(401, 403, 429) && resp.code < 500) {
                        break
                    }
                }
            } catch (e: Exception) {
                lastError = e.message ?: e.javaClass.simpleName
            }
        }
        throw IOException("$url: $lastError")
    }

    suspend fun getMe(): UserProfile {
        val text = apiCall("GET", "$API/me", requireAuth = true)
        val json = JSONObject(text)
        val user = parseUser(json) ?: throw IOException("SoundCloud отклонил токен")
        cachedUserId = user.id
        return user
    }

    suspend fun getMyId(): Long {
        cachedUserId?.let { return it }
        return getMe().id
    }

    suspend fun getCharts(genre: String = "all-music", trending: Boolean = true, limit: Int = 30): List<Track> {
        return if (genre == "all-music") {
            val text = apiCall(
                "GET",
                "$API/charts",
                listOf(
                    "kind" to if (trending) "trending" else "top",
                    "genre" to "soundcloud:genres:all-music",
                    "limit" to limit.toString()
                )
            )
            val arr = JSONObject(text).optJSONArray("collection") ?: return emptyList()
            val items = mutableListOf<JSONObject>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                items.add(obj.optJSONObject("track") ?: obj)
            }
            completeTracks(items)
        } else {
            val tag = when (genre) {
                "jazzblues" -> "jazz"
                "danceedm" -> "edm"
                else -> genre
            }
            val params = mutableListOf(
                "q" to tag,
                "filter.genre_or_tag" to tag,
                "limit" to limit.toString(),
                if (trending) "filter.created_at" to "last_week" else "sort" to "popular"
            )
            val text = apiCall("GET", "$API/search/tracks", params)
            val arr = JSONObject(text).optJSONArray("collection") ?: return emptyList()
            completeTracks(arr.toObjectList())
        }
    }

    suspend fun searchTracks(query: String, limit: Int = 30): List<Track> {
        val text = apiCall(
            "GET",
            "$API/search/tracks",
            listOf("q" to query, "limit" to limit.toString(), "offset" to "0")
        )
        val arr = JSONObject(text).optJSONArray("collection") ?: return emptyList()
        return completeTracks(arr.toObjectList())
    }

    suspend fun searchPlaylists(query: String, limit: Int = 20): List<Playlist> {
        val text = apiCall(
            "GET",
            "$API/search/playlists",
            listOf("q" to query, "limit" to limit.toString(), "offset" to "0")
        )
        val arr = JSONObject(text).optJSONArray("collection") ?: return emptyList()
        return arr.toObjectList().mapNotNull(::parsePlaylist)
    }

    suspend fun searchUsers(query: String, limit: Int = 20): List<UserProfile> {
        val text = apiCall(
            "GET",
            "$API/search/users",
            listOf("q" to query, "limit" to limit.toString(), "offset" to "0")
        )
        val arr = JSONObject(text).optJSONArray("collection") ?: return emptyList()
        return arr.toObjectList().mapNotNull(::parseUser)
    }

    suspend fun getRelatedTracks(trackId: Long, limit: Int = 25): List<Track> {
        val text = apiCall("GET", "$API/tracks/$trackId/related", listOf("limit" to limit.toString()))
        val arr = JSONObject(text).optJSONArray("collection") ?: return emptyList()
        return completeTracks(arr.toObjectList())
    }

    suspend fun getLikedTracks(limit: Int = 50): List<Track> {
        val userId = getMyId()
        val text = apiCall(
            "GET",
            "$API/users/$userId/track_likes",
            listOf("limit" to limit.toString(), "offset" to "0"),
            requireAuth = true
        )
        val arr = JSONObject(text).optJSONArray("collection") ?: return emptyList()
        val items = mutableListOf<JSONObject>()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            item.optJSONObject("track")?.let { items.add(it) }
        }
        return completeTracks(items)
    }

    suspend fun getMyPlaylists(limit: Int = 50): List<Playlist> {
        val userId = getMyId()
        val text = apiCall(
            "GET",
            "$API/users/$userId/playlists/liked_and_owned",
            listOf("limit" to limit.toString()),
            requireAuth = true
        )
        val arr = JSONObject(text).optJSONArray("collection") ?: return emptyList()
        return arr.toObjectList().mapNotNull { item ->
            parsePlaylist(item.optJSONObject("playlist") ?: item)
        }
    }

    suspend fun getMyFollowings(limit: Int = 50): List<UserProfile> {
        val userId = getMyId()
        val text = apiCall(
            "GET",
            "$API/users/$userId/followings",
            listOf("limit" to limit.toString()),
            requireAuth = true
        )
        val arr = JSONObject(text).optJSONArray("collection") ?: return emptyList()
        return arr.toObjectList().mapNotNull(::parseUser)
    }

    suspend fun getPlaylistDetail(playlistId: Long, limit: Int = 100): Playlist {
        val text = apiCall("GET", "$API/playlists/$playlistId")
        val json = JSONObject(text)
        val base = parsePlaylist(json) ?: throw IOException("Плейлист не найден")
        val tracksArr = json.optJSONArray("tracks") ?: JSONArray()
        val tracks = completeTracks(tracksArr.toObjectList().take(limit))
        return base.copy(tracks = tracks)
    }

    suspend fun getUserDetail(userId: Long): UserProfile {
        val text = apiCall("GET", "$API/users/$userId")
        return parseUser(JSONObject(text)) ?: throw IOException("Исполнитель не найден")
    }

    suspend fun getUserTracks(userId: Long, limit: Int = 30): List<Track> {
        val text = apiCall("GET", "$API/users/$userId/tracks", listOf("limit" to limit.toString()))
        val arr = JSONObject(text).optJSONArray("collection") ?: return emptyList()
        return completeTracks(arr.toObjectList())
    }

    suspend fun getUserPlaylists(userId: Long, limit: Int = 20): List<Playlist> {
        val text = apiCall("GET", "$API/users/$userId/playlists", listOf("limit" to limit.toString()))
        val arr = JSONObject(text).optJSONArray("collection") ?: return emptyList()
        return arr.toObjectList().mapNotNull(::parsePlaylist)
    }

    suspend fun getTrackComments(trackId: Long, limit: Int = 40): List<Comment> {
        val text = apiCall(
            "GET",
            "$API/tracks/$trackId/comments",
            listOf("limit" to limit.toString(), "threaded" to "0")
        )
        val arr = JSONObject(text).optJSONArray("collection") ?: return emptyList()
        return arr.toObjectList().mapNotNull { obj ->
            val id = obj.optLong("id", 0L)
            val body = obj.optString("body", "").trim()
            if (id == 0L || body.isEmpty()) return@mapNotNull null
            val user = obj.optJSONObject("user")
            Comment(
                id = id,
                body = body,
                timestampMs = obj.optLong("timestamp", 0L),
                username = user?.optString("username", "User") ?: "User",
                avatarUrl = user?.optString("avatar_url")?.takeIf { it.isNotBlank() && it != "null" }
            )
        }.sortedBy { it.timestampMs }
    }

    suspend fun resolveUrl(url: String, limit: Int = 50): ResolveResult {
        val text = apiCall("GET", "$API/resolve", listOf("url" to url))
        val json = JSONObject(text)
        return when (json.optString("kind")) {
            "track" -> {
                val track = completeTracks(listOf(json)).firstOrNull()
                    ?: throw IOException("Трек недоступен для воспроизведения")
                ResolveResult.SingleTrack(track)
            }
            "playlist", "system-playlist" -> {
                val base = parsePlaylist(json) ?: throw IOException("Плейлист недоступен")
                val tracks = completeTracks((json.optJSONArray("tracks") ?: JSONArray()).toObjectList().take(limit))
                ResolveResult.PlaylistResult(base.copy(tracks = tracks))
            }
            "user" -> {
                val user = parseUser(json) ?: throw IOException("Пользователь не найден")
                val tracks = getUserTracks(user.id, limit)
                ResolveResult.UserResult(user, tracks)
            }
            else -> throw IOException("Неподдерживаемая ссылка SoundCloud")
        }
    }

    /**
     * Posts a JSON payload to SoundCloud's official mobile API (`https://api-mobile.soundcloud.com`).
     * Used for `/likes/tracks/create`, `/likes/tracks/delete`, `/likes/playlists/create`, etc.,
     * matching `DeltaSyncer.smali`.
     */
    private suspend fun mobileApiPost(path: String, jsonBody: JSONObject): Boolean = withContext(Dispatchers.IO) {
        if (oauthToken.isNullOrBlank()) return@withContext false
        if (!refreshToken.isNullOrBlank() && tokenExpiresAtMs > 0L &&
            System.currentTimeMillis() + REFRESH_BUFFER_MS >= tokenExpiresAtMs
        ) {
            refreshAccessToken(force = false)
        }
        val token = oauthToken ?: return@withContext false
        val body = jsonBody.toString().toRequestBody("application/json; charset=utf-8".toMediaType())
        val req = Request.Builder()
            .url("$MOBILE_API$path")
            .header("Authorization", "OAuth $token")
            .header("Content-Type", "application/json; charset=utf-8")
            .header("Accept", "application/json")
            .post(body)
            .build()
        try {
            httpClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) return@withContext true
                if (resp.code == 401 && !refreshToken.isNullOrBlank()) {
                    val refreshed = refreshAccessToken(force = true) ?: return@withContext false
                    val retryReq = req.newBuilder().header("Authorization", "OAuth $refreshed").build()
                    httpClient.newCall(retryReq).execute().use { retryResp ->
                        return@withContext retryResp.isSuccessful
                    }
                }
                Log.w(TAG, "mobileApiPost $path failed: HTTP ${resp.code}")
                false
            }
        } catch (e: Exception) {
            Log.w(TAG, "mobileApiPost $path error: ${e.message}")
            false
        }
    }

    private fun buildLikesPayload(urn: String): JSONObject = JSONObject().apply {
        put("likes", JSONArray().apply {
            put(JSONObject().apply { put("target_urn", urn) })
        })
    }

    /**
     * Likes a track using the official Android mobile API endpoint
     * `POST https://api-mobile.soundcloud.com/likes/tracks/create` first,
     * falling back to `api-v2` `PUT /users/{id}/track_likes/{trackId}`.
     */
    suspend fun likeTrack(trackId: Long): Boolean {
        if (mobileApiPost("/likes/tracks/create", buildLikesPayload("soundcloud:tracks:$trackId"))) {
            return true
        }
        return try {
            val userId = getMyId()
            apiCall("PUT", "$API/users/$userId/track_likes/$trackId", requireAuth = true)
            true
        } catch (e: Exception) {
            Log.w(TAG, "Remote like failed: ${e.message}")
            false
        }
    }

    suspend fun unlikeTrack(trackId: Long): Boolean {
        if (mobileApiPost("/likes/tracks/delete", buildLikesPayload("soundcloud:tracks:$trackId"))) {
            return true
        }
        return try {
            val userId = getMyId()
            apiCall("DELETE", "$API/users/$userId/track_likes/$trackId", requireAuth = true)
            true
        } catch (e: Exception) {
            Log.w(TAG, "Remote unlike failed: ${e.message}")
            false
        }
    }

    suspend fun likePlaylist(playlistId: Long): Boolean {
        return mobileApiPost("/likes/playlists/create", buildLikesPayload("soundcloud:playlists:$playlistId"))
    }

    suspend fun unlikePlaylist(playlistId: Long): Boolean {
        return mobileApiPost("/likes/playlists/delete", buildLikesPayload("soundcloud:playlists:$playlistId"))
    }

    suspend fun followUser(userId: Long): Boolean {
        return try {
            apiCall("PUT", "$API/me/followings/$userId", requireAuth = true)
            true
        } catch (e: Exception) {
            Log.w(TAG, "Follow failed: ${e.message}")
            false
        }
    }

    suspend fun unfollowUser(userId: Long): Boolean {
        return try {
            apiCall("DELETE", "$API/me/followings/$userId", requireAuth = true)
            true
        } catch (e: Exception) {
            Log.w(TAG, "Unfollow failed: ${e.message}")
            false
        }
    }

    suspend fun repostTrack(trackId: Long): Boolean {
        return try {
            apiCall("PUT", "$API/me/track_reposts/$trackId", requireAuth = true)
            true
        } catch (e: Exception) {
            Log.w(TAG, "Repost failed: ${e.message}")
            false
        }
    }

    suspend fun unrepostTrack(trackId: Long): Boolean {
        return try {
            apiCall("DELETE", "$API/me/track_reposts/$trackId", requireAuth = true)
            true
        } catch (e: Exception) {
            Log.w(TAG, "Unrepost failed: ${e.message}")
            false
        }
    }

    private val jsonHeaders: Map<String, String>
        get() = mapOf("Accept" to "application/json")

    private suspend fun ensureFreshToken(): String? {
        val raw = oauthToken ?: return null
        if (!refreshToken.isNullOrBlank() && tokenExpiresAtMs > 0L &&
            System.currentTimeMillis() + REFRESH_BUFFER_MS >= tokenExpiresAtMs
        ) {
            refreshAccessToken(force = false)
        }
        return oauthToken ?: raw
    }

    private suspend fun mobileApiRequest(
        method: String,
        path: String,
        jsonBody: JSONObject? = null
    ): Pair<Int, String> = withContext(Dispatchers.IO) {
        val token = ensureFreshToken() ?: return@withContext (401 to "Требуется вход в аккаунт")
        val clientId = getClientId()
        val url = "$MOBILE_API$path".toHttpUrl().newBuilder()
            .addQueryParameter("client_id", clientId)
            .build()
        val mediaType = "application/json; charset=utf-8".toMediaType()
        fun buildReq(tok: String): Request {
            val b = Request.Builder()
                .url(url)
                .header("Authorization", "OAuth $tok")
                .header("Accept", "application/json")
            when (method) {
                "POST" -> b.post((jsonBody?.toString() ?: "{}").toRequestBody(mediaType))
                "PUT" -> b.put((jsonBody?.toString() ?: "{}").toRequestBody(mediaType))
                "DELETE" -> b.delete()
                else -> b.get()
            }
            return b.build()
        }
        try {
            httpClient.newCall(buildReq(token)).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                if (resp.code == 401 && !refreshToken.isNullOrBlank()) {
                    val refreshed = refreshAccessToken(force = true)
                    if (!refreshed.isNullOrBlank()) {
                        httpClient.newCall(buildReq(refreshed)).execute().use { retry ->
                            val retryText = retry.body?.string().orEmpty()
                            return@withContext retry.code to retryText
                        }
                    }
                }
                resp.code to text
            }
        } catch (e: Exception) {
            Log.w(TAG, "mobileApiRequest $method $path error: ${e.message}")
            -1 to (e.message ?: "Network error")
        }
    }

    /**
     * Fetches SoundCloud's home curated selections / radio stations (`/mixed-selections`),
     * supporting both regular `playlist` and `system-playlist` items (matching
     * `ApiMixedSelectionSectionItem` in the official APK).
     */
    suspend fun getHomeSelections(limit: Int = 10): List<Pair<String, List<Playlist>>> {
        return try {
            val text = apiCall("GET", "$API/mixed-selections", listOf("limit" to limit.toString()))
            val arr = JSONObject(text).optJSONArray("collection") ?: return emptyList()
            val out = mutableListOf<Pair<String, List<Playlist>>>()
            for (i in 0 until arr.length()) {
                val section = arr.optJSONObject(i) ?: continue
                val title = section.optString("title", "").trim()
                if (title.isBlank()) continue
                val items = section.optJSONObject("items")?.optJSONArray("collection") ?: continue
                val pls = items.toObjectList().mapNotNull(::parseMixedSelectionItem)
                if (pls.isNotEmpty()) out.add(title to pls)
            }
            out
        } catch (e: Exception) {
            Log.w(TAG, "getHomeSelections failed: ${e.message}")
            emptyList()
        }
    }

    private fun parseMixedSelectionItem(obj: JSONObject): Playlist? {
        val kind = obj.optString("kind", "")
        if (kind == "system-playlist") {
            val urn = obj.optString("urn", "").ifBlank { obj.optString("id", "") }
            if (urn.isBlank()) return null
            val title = obj.optString("title", "Подборка")
            val art = obj.optString("calculated_artwork_url", "")
                .takeIf { it.isNotBlank() && it != "null" }
                ?: obj.optString("artwork_url", "").takeIf { it.isNotBlank() && it != "null" }
            val syntheticId = urn.hashCode().toLong()
            return Playlist(
                id = if (syntheticId == 0L) 1L else kotlin.math.abs(syntheticId),
                title = title,
                artist = "SoundCloud Mix",
                artworkUrl = art,
                trackCount = obj.optInt("track_count", 0),
                isSystemPlaylist = true,
                urn = urn,
                description = obj.optString("description", "").takeIf { it != "null" } ?: ""
            )
        }
        return parsePlaylist(obj)
    }

    /**
     * Fetches the signed-in user's personal stream feed (`/stream` from `StreamDataSource.smali`):
     * new tracks & reposts from artists they follow.
     */
    suspend fun getStreamTracks(limit: Int = 25): List<Track> {
        if (!isLoggedIn()) return emptyList()
        return try {
            val text = apiCall("GET", "$API/stream", listOf("limit" to limit.toString()), requireAuth = true)
            val arr = JSONObject(text).optJSONArray("collection") ?: return emptyList()
            val trackObjs = mutableListOf<JSONObject>()
            for (i in 0 until arr.length()) {
                val entry = arr.optJSONObject(i) ?: continue
                val t = entry.optJSONObject("track")
                if (t != null) {
                    trackObjs.add(t)
                } else if (entry.optString("kind") == "track") {
                    trackObjs.add(entry)
                }
            }
            completeTracks(trackObjs).distinctBy { it.id }
        } catch (e: Exception) {
            Log.w(TAG, "getStreamTracks failed: ${e.message}")
            emptyList()
        }
    }

    /**
     * Fetches suggested tracks (similar to recently played / liked tracks, or top chart track).
     */
    suspend fun getSuggestedTracks(seedTrackId: Long? = null, limit: Int = 20): List<Track> {
        return try {
            val seed = seedTrackId ?: getCharts("all-music", trending = true, limit = 5).firstOrNull()?.id ?: return emptyList()
            getRelatedTracks(seed, limit)
        } catch (e: Exception) {
            Log.w(TAG, "getSuggestedTracks failed: ${e.message}")
            emptyList()
        }
    }

    /**
     * Searches curated SoundCloud radio stations / playlists for a mood or genre.
     */
    suspend fun getRadioStations(query: String = "radio mix", limit: Int = 12): List<Playlist> {
        return try {
            searchPlaylists(query, limit)
        } catch (_: Exception) {
            emptyList()
        }
    }

    /**
     * Fetches details for a regular playlist OR a `system-playlist` URN.
     */
    suspend fun getSystemPlaylistDetail(urn: String, limit: Int = 80): Playlist {
        val encoded = java.net.URLEncoder.encode(urn, "UTF-8")
        val text = try {
            apiCall("GET", "$API/system-playlists/$encoded")
        } catch (_: Exception) {
            val (code, body) = mobileApiRequest("GET", "/playlists/$encoded/info")
            if (code !in 200..299) throw IOException("Подборка недоступна (HTTP $code)")
            body
        }
        val json = JSONObject(text)
        val base = parseMixedSelectionItem(json) ?: Playlist(
            id = kotlin.math.abs(urn.hashCode().toLong()).coerceAtLeast(1L),
            title = json.optString("title", "Подборка SoundCloud"),
            artist = "SoundCloud",
            artworkUrl = json.optString("calculated_artwork_url", "").takeIf { it.isNotBlank() && it != "null" },
            isSystemPlaylist = true,
            urn = urn
        )
        val tracksArr = json.optJSONArray("tracks") ?: JSONArray()
        val tracks = completeTracks(tracksArr.toObjectList().take(limit))
        return base.copy(tracks = tracks, trackCount = if (base.trackCount > 0) base.trackCount else tracks.size)
    }

    /**
     * Creates a new playlist using the official Android mobile API endpoint
     * `POST https://api-mobile.soundcloud.com/playlists` (from `DefaultPlaylistOperations.smali`).
     * Request body: `{"playlist":{"title":"...","public":false},"track_urns":["soundcloud:tracks:..."]}`
     * Response body: `{"playlist":{...}}` (`ApiPlaylistWrapper`).
     */
    suspend fun createPlaylist(
        title: String,
        isPrivate: Boolean = true,
        initialTrackIds: List<Long> = emptyList()
    ): Playlist? {
        val payload = JSONObject().apply {
            put("playlist", JSONObject().apply {
                put("title", title.trim())
                put("public", !isPrivate)
            })
            put("track_urns", JSONArray().apply {
                initialTrackIds.forEach { put("soundcloud:tracks:$it") }
            })
        }
        val (code, raw) = mobileApiRequest("POST", "/playlists", payload)
        Log.i(TAG, "createPlaylist -> HTTP $code")
        if (code in 200..299) {
            return try {
                val root = JSONObject(raw)
                parsePlaylist(root.optJSONObject("playlist") ?: root)
            } catch (e: Exception) {
                Log.w(TAG, "createPlaylist parse error: ${e.message}")
                null
            }
        }
        Log.w(TAG, "createPlaylist mobile failed ($code): $raw, trying api-v2 fallback")
        return withContext(Dispatchers.IO) {
            val token = ensureFreshToken() ?: return@withContext null
            val clientId = getClientId()
            val v2Payload = JSONObject().apply {
                put("playlist", JSONObject().apply {
                    put("title", title.trim())
                    put("sharing", if (isPrivate) "private" else "public")
                    put("tracks", JSONArray().apply { initialTrackIds.forEach { put(it) } })
                })
            }
            val url = "$API/playlists".toHttpUrl().newBuilder().addQueryParameter("client_id", clientId).build()
            val req = Request.Builder()
                .url(url)
                .header("Authorization", "OAuth $token")
                .header("Content-Type", "application/json; charset=utf-8")
                .post(v2Payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            try {
                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        Log.w(TAG, "createPlaylist v2 HTTP ${resp.code}")
                        return@withContext null
                    }
                    val root = JSONObject(resp.body?.string().orEmpty())
                    parsePlaylist(root.optJSONObject("playlist") ?: root)
                }
            } catch (e: Exception) {
                Log.w(TAG, "createPlaylist v2 error: ${e.message}")
                null
            }
        }
    }

    /**
     * Deletes a playlist via `DELETE https://api-mobile.soundcloud.com/playlists/{playlistUrn}`.
     */
    suspend fun deletePlaylist(playlistId: Long): Pair<Boolean, String> {
        val urn = "soundcloud:playlists:$playlistId"
        val (code, raw) = mobileApiRequest("DELETE", "/playlists/$urn")
        Log.i(TAG, "deletePlaylist($urn) -> HTTP $code")
        return if (code in 200..299) {
            true to "Плейлист удалён"
        } else {
            false to "HTTP $code ${raw.take(80)}"
        }
    }

    /**
     * Adds a track to a playlist using the official Android mobile API endpoint
     * reverse-engineered from `DefaultPlaylistOperations$addTracksToPlaylist$1$1$1.smali`:
     * `POST https://api-mobile.soundcloud.com/playlists/{playlistUrn}/tracks`
     * with JSON body `{"track_urn":"soundcloud:tracks:<trackId>"}`.
     */
    suspend fun addTrackToPlaylist(playlistId: Long, trackId: Long): Pair<Boolean, String> {
        val playlistUrn = "soundcloud:playlists:$playlistId"
        val trackUrn = "soundcloud:tracks:$trackId"
        val payload = JSONObject().apply { put("track_urn", trackUrn) }
        val (code, raw) = mobileApiRequest("POST", "/playlists/$playlistUrn/tracks", payload)
        Log.i(TAG, "addTrackToPlaylist($playlistUrn, $trackUrn) -> HTTP $code")
        if (code in 200..299) return true to "Добавлено в плейлист"
        Log.w(TAG, "addTrackToPlaylist mobile failed ($code): $raw")
        // Fallback to api-v2 PUT /playlists/{id}
        return try {
            val detail = getPlaylistDetail(playlistId, limit = 500)
            val ids = detail.tracks.map { it.id }.toMutableList()
            if (trackId !in ids) ids.add(trackId)
            if (updatePlaylistTracksV2(playlistId, ids)) {
                true to "Добавлено в плейлист"
            } else {
                false to "Ошибка HTTP $code (возможно, это чужой плейлист)"
            }
        } catch (e: Exception) {
            false to "Ошибка HTTP $code: ${e.message}"
        }
    }

    /**
     * Removes a track from a playlist using the official Android mobile API endpoint
     * reverse-engineered from `DefaultPlaylistOperations$removeTrackFromPlaylist$1$1.smali`:
     * `DELETE https://api-mobile.soundcloud.com/playlists/{playlistUrn}/tracks/{trackUrn}`.
     */
    suspend fun removeTrackFromPlaylist(playlistId: Long, trackId: Long): Pair<Boolean, String> {
        val playlistUrn = "soundcloud:playlists:$playlistId"
        val trackUrn = "soundcloud:tracks:$trackId"
        val (code, raw) = mobileApiRequest("DELETE", "/playlists/$playlistUrn/tracks/$trackUrn")
        Log.i(TAG, "removeTrackFromPlaylist($playlistUrn, $trackUrn) -> HTTP $code")
        if (code in 200..299) return true to "Удалено из плейлиста"
        Log.w(TAG, "removeTrackFromPlaylist mobile failed ($code): $raw")
        // Fallback to api-v2 PUT /playlists/{id}
        return try {
            val detail = getPlaylistDetail(playlistId, limit = 500)
            val ids = detail.tracks.map { it.id }.filter { it != trackId }
            if (updatePlaylistTracksV2(playlistId, ids)) {
                true to "Удалено из плейлиста"
            } else {
                val msg = when (code) {
                    403 -> "Нет прав (не ваш плейлист)"
                    401 -> "Сессия истекла, войдите снова"
                    else -> "Ошибка HTTP $code"
                }
                false to msg
            }
        } catch (e: Exception) {
            false to "Ошибка HTTP $code: ${e.message}"
        }
    }

    /**
     * Replaces the track ID list via `PUT https://api-v2.soundcloud.com/playlists/{id}` (fallback).
     */
    private suspend fun updatePlaylistTracksV2(playlistId: Long, trackIds: List<Long>): Boolean = withContext(Dispatchers.IO) {
        val token = ensureFreshToken() ?: return@withContext false
        val clientId = getClientId()
        val payload = JSONObject().apply {
            put("playlist", JSONObject().apply {
                put("tracks", JSONArray().apply { trackIds.forEach { put(it) } })
            })
        }
        val url = "$API/playlists/$playlistId".toHttpUrl().newBuilder()
            .addQueryParameter("client_id", clientId)
            .build()
        val req = Request.Builder()
            .url(url)
            .header("Authorization", "OAuth $token")
            .header("Content-Type", "application/json; charset=utf-8")
            .put(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        try {
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    Log.w(TAG, "updatePlaylistTracksV2 HTTP ${resp.code}")
                }
                resp.isSuccessful
            }
        } catch (e: Exception) {
            Log.w(TAG, "updatePlaylistTracksV2 error: ${e.message}")
            false
        }
    }

    suspend fun fetchTrack(trackId: Long): Track? {
        return try {
            val text = apiCall("GET", "$API/tracks/$trackId")
            parseTrack(JSONObject(text))
        } catch (e: Exception) {
            Log.w(TAG, "fetchTrack($trackId) failed: ${e.message}")
            null
        }
    }

    private val artworkMemCache = object : android.util.LruCache<String, ByteArray>(32) {}

    /**
     * Fetches, downsamples (<= 512px JPEG), and caches artwork bytes via the DPI-bypassing
     * imageHttpClient so HyperOS Dynamic Island, One UI Now Bar, and MediaStyle notifications
     * always get fresh cover art quickly without exceeding Binder TransactionTooLarge limits.
     */
    suspend fun fetchArtworkBytes(url: String?): ByteArray? = withContext(Dispatchers.IO) {
        if (url.isNullOrBlank()) return@withContext null
        val safeUrl = url.replace("http://", "https://")
        artworkMemCache.get(safeUrl)?.let { return@withContext it }
        try {
            val req = Request.Builder().url(safeUrl).build()
            imageHttpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext null
                val raw = resp.body?.bytes() ?: return@withContext null
                if (raw.size < 128 || raw.size > 4 * 1024 * 1024) return@withContext null
                val compact = try {
                    val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    android.graphics.BitmapFactory.decodeByteArray(raw, 0, raw.size, bounds)
                    var sample = 1
                    while (bounds.outWidth / sample > 512 || bounds.outHeight / sample > 512) {
                        sample *= 2
                    }
                    val opts = android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }
                    val bmp = android.graphics.BitmapFactory.decodeByteArray(raw, 0, raw.size, opts)
                    if (bmp != null) {
                        val out = java.io.ByteArrayOutputStream()
                        bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, out)
                        bmp.recycle()
                        out.toByteArray()
                    } else raw
                } catch (_: Exception) {
                    raw
                }
                artworkMemCache.put(safeUrl, compact)
                compact
            }
        } catch (e: Exception) {
            Log.w(TAG, "fetchArtworkBytes failed for $safeUrl: ${e.message}")
            null
        }
    }

    /**
     * Resolves a playable HLS AAC, Opus, or MP3 URL for [track].
     * Automatically refreshes track metadata from `/tracks/{id}` if transcodings are empty,
     * stale, or `track_authorization` expired.
     */
    suspend fun resolveStream(track: Track, preferHighQuality: Boolean = true): StreamInfo {
        suspend fun tryResolve(candidate: Track): Pair<StreamInfo?, String> {
            val ranked = candidate.transcodings
                .mapNotNull { t -> t.rank(preferHighQuality)?.let { (score, codec) -> Triple(score, codec, t) } }
                .sortedByDescending { it.first }

            if (ranked.isEmpty()) {
                val hasOnlyDrm = candidate.transcodings.isNotEmpty() &&
                    candidate.transcodings.all { it.protocol.contains("encrypted", ignoreCase = true) }
                val msg = if (hasOnlyDrm) {
                    "Трек защищён DRM (только по подписке Go+)"
                } else {
                    "Нет доступного аудиопотока для этого трека"
                }
                return null to msg
            }

            var lastError = ""
            for ((_, codec, transcoding) in ranked) {
                try {
                    val params = if (candidate.authorization.isNotBlank()) {
                        listOf("track_authorization" to candidate.authorization)
                    } else {
                        emptyList()
                    }
                    val text = apiCall("GET", transcoding.url, params)
                    val url = JSONObject(text).optString("url", "")
                    if (url.isNotBlank()) {
                        return StreamInfo(
                            url = url,
                            hls = transcoding.protocol == "hls",
                            codec = codec
                        ) to ""
                    }
                } catch (e: Exception) {
                    lastError = e.message.orEmpty()
                }
            }
            return null to lastError.ifEmpty { "Не удалось получить ссылку на поток" }
        }

        val (firstInfo, firstErr) = tryResolve(track)
        if (firstInfo != null) return firstInfo

        // Retry with freshly fetched track metadata (fixes expired track_authorization or stale cached stubs).
        val fresh = if (track.id > 0L) fetchTrack(track.id) else null
        if (fresh != null) {
            val (secondInfo, secondErr) = tryResolve(fresh)
            if (secondInfo != null) return secondInfo
            throw IOException(secondErr.ifEmpty { firstErr })
        }

        throw IOException(firstErr)
    }

    /**
     * Completes bare track stubs (which only contain `id`) in batches of 50 via `/tracks?ids=...`.
     */
    private suspend fun completeTracks(items: List<JSONObject>): List<Track> {
        val parsed = MutableList<Track?>(items.size) { i -> parseTrack(items[i]) }
        val missingIds = items.indices
            .filter { parsed[it] == null }
            .mapNotNull { items[it].optLong("id", 0L).takeIf { id -> id > 0L } }
            .distinct()

        for (chunk in missingIds.chunked(50)) {
            try {
                val text = apiCall("GET", "$API/tracks", listOf("ids" to chunk.joinToString(",")))
                val arr = JSONArray(text)
                val fullMap = arr.toObjectList().mapNotNull(::parseTrack).associateBy { it.id }
                for (i in items.indices) {
                    if (parsed[i] == null) {
                        val id = items[i].optLong("id", 0L)
                        parsed[i] = fullMap[id]
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "completeTracks chunk failed: ${e.message}")
            }
        }
        return parsed.filterNotNull()
    }

    suspend fun runDiagnostics(): List<DiagnosticResult> {
        val results = mutableListOf<DiagnosticResult>()

        results.add(
            DiagnosticResult(
                step = "DPI-прокси",
                ok = proxy.isRunning(),
                detail = if (!proxy.enabled) {
                    "Выключен в настройках (прямое соединение)"
                } else if (proxy.isRunning()) {
                    "127.0.0.1:${proxy.port} • стратегия: ${proxy.strategy.label}"
                } else {
                    "Не запущен"
                }
            )
        )

        var start = System.currentTimeMillis()
        val id = cachedClientId ?: ANDROID_CLIENT_ID
        results.add(
            DiagnosticResult(
                step = "Client ID (Android API)",
                ok = true,
                detail = "OK (${id.take(6)}…${id.takeLast(4)})",
                latencyMs = System.currentTimeMillis() - start
            )
        )

        start = System.currentTimeMillis()
        val firstTrack = try {
            val tracks = searchTracks("ambient", limit = 5)
            results.add(
                DiagnosticResult(
                    step = "Поиск API v2 (api-v2.soundcloud.com)",
                    ok = tracks.isNotEmpty(),
                    detail = if (tracks.isNotEmpty()) "${tracks.size} треков: ${tracks.first().title}" else "Пустой ответ",
                    latencyMs = System.currentTimeMillis() - start
                )
            )
            tracks.firstOrNull()
        } catch (e: Exception) {
            results.add(
                DiagnosticResult(
                    step = "Поиск API v2 (api-v2.soundcloud.com)",
                    ok = false,
                    detail = e.message ?: "Ошибка",
                    latencyMs = System.currentTimeMillis() - start
                )
            )
            null
        }

        if (firstTrack != null) {
            start = System.currentTimeMillis()
            try {
                val stream = resolveStream(firstTrack)
                results.add(
                    DiagnosticResult(
                        step = "Ссылка на аудиопоток",
                        ok = true,
                        detail = "${if (stream.hls) "HLS" else "Progressive"} ${stream.codec.name}",
                        latencyMs = System.currentTimeMillis() - start
                    )
                )
            } catch (e: Exception) {
                results.add(
                    DiagnosticResult(
                        step = "Ссылка на аудиопоток",
                        ok = false,
                        detail = e.message ?: "Ошибка",
                        latencyMs = System.currentTimeMillis() - start
                    )
                )
            }
        }

        start = System.currentTimeMillis()
        if (isLoggedIn()) {
            try {
                val me = getMe()
                results.add(
                    DiagnosticResult(
                        step = "Аккаунт",
                        ok = true,
                        detail = "Вошли как ${me.username}",
                        latencyMs = System.currentTimeMillis() - start
                    )
                )
            } catch (e: Exception) {
                results.add(
                    DiagnosticResult(
                        step = "Аккаунт",
                        ok = false,
                        detail = "Токен отклонён: ${e.message}",
                        latencyMs = System.currentTimeMillis() - start
                    )
                )
            }
        } else {
            results.add(
                DiagnosticResult(
                    step = "Аккаунт",
                    ok = true,
                    detail = "Анонимный режим (войдите в Настройках для лайков)"
                )
            )
        }

        return results
    }

    private fun parseTrack(obj: JSONObject): Track? {
        val id = obj.optLong("id", 0L)
        if (id == 0L) return null
        val policy = obj.optString("policy", "")
        if (policy == "BLOCK" || policy == "SNIP") return null
        val media = obj.optJSONObject("media") ?: return null
        val transArr = media.optJSONArray("transcodings") ?: return null
        val transcodings = mutableListOf<Transcoding>()
        for (i in 0 until transArr.length()) {
            val t = transArr.optJSONObject(i) ?: continue
            val url = t.optString("url", "")
            val fmt = t.optJSONObject("format") ?: continue
            val protocol = fmt.optString("protocol", "")
            val mime = fmt.optString("mime_type", "")
            if (url.isNotBlank() && protocol.isNotBlank() && mime.isNotBlank()) {
                transcodings.add(
                    Transcoding(
                        url = url,
                        protocol = protocol,
                        mimeType = mime,
                        preset = t.optString("preset", "")
                    )
                )
            }
        }
        if (transcodings.isEmpty()) return null
        val user = obj.optJSONObject("user")
        val art = obj.optString("artwork_url", "").takeIf { it.isNotBlank() && it != "null" }
            ?: user?.optString("avatar_url", "")?.takeIf { it.isNotBlank() && it != "null" }
        return Track(
            id = id,
            title = obj.optString("title", "Unknown"),
            artist = user?.optString("username", "Unknown") ?: "Unknown",
            artistId = user?.optLong("id", 0L) ?: 0L,
            artistAvatarUrl = user?.optString("avatar_url", "")?.takeIf { it.isNotBlank() && it != "null" },
            artworkUrl = art,
            durationMs = obj.optLong("full_duration", 0L).takeIf { it > 0L } ?: obj.optLong("duration", 0L),
            playbackCount = obj.optLong("playback_count", 0L),
            likesCount = obj.optLong("likes_count", 0L),
            commentCount = obj.optLong("comment_count", 0L),
            genre = obj.optString("genre", ""),
            permalinkUrl = obj.optString("permalink_url", ""),
            authorization = obj.optString("track_authorization", ""),
            transcodings = transcodings
        )
    }

    private fun parsePlaylist(obj: JSONObject): Playlist? {
        val urn = obj.optString("urn", "").takeIf { it.isNotBlank() && it != "null" }.orEmpty()
        val id = obj.optLong("id", 0L).takeIf { it > 0L }
            ?: urn.substringAfterLast(':').toLongOrNull()
            ?: return null
        val user = obj.optJSONObject("user")
        val art = obj.optString("artwork_url", "").takeIf { it.isNotBlank() && it != "null" }
            ?: obj.optString("calculated_artwork_url", "").takeIf { it.isNotBlank() && it != "null" }
            ?: obj.optJSONArray("tracks")?.optJSONObject(0)?.optString("artwork_url")
                ?.takeIf { it.isNotBlank() && it != "null" }
        return Playlist(
            id = id,
            title = obj.optString("title", "Playlist"),
            artist = user?.optString("username", "Unknown") ?: "Unknown",
            artistId = user?.optLong("id", 0L) ?: 0L,
            artworkUrl = art,
            trackCount = obj.optInt("track_count", 0),
            durationMs = obj.optLong("duration", 0L),
            isAlbum = obj.optBoolean("is_album", false),
            urn = urn.ifBlank { "soundcloud:playlists:$id" },
            description = obj.optString("description", "").takeIf { it != "null" } ?: ""
        )
    }

    private fun parseUser(obj: JSONObject): UserProfile? {
        val id = obj.optLong("id", 0L)
        if (id == 0L) return null
        return UserProfile(
            id = id,
            username = obj.optString("username", "User"),
            fullName = obj.optString("full_name", "").takeIf { it != "null" } ?: "",
            avatarUrl = obj.optString("avatar_url", "").takeIf { it.isNotBlank() && it != "null" },
            description = obj.optString("description", "").takeIf { it != "null" } ?: "",
            followersCount = obj.optLong("followers_count", 0L),
            followingsCount = obj.optLong("followings_count", 0L),
            trackCount = obj.optLong("track_count", 0L),
            city = obj.optString("city", "").takeIf { it != "null" } ?: "",
            countryCode = obj.optString("country_code", "").takeIf { it != "null" } ?: "",
            verified = obj.optBoolean("verified", false)
        )
    }

    private fun JSONArray.toObjectList(): List<JSONObject> = buildList {
        for (i in 0 until length()) {
            optJSONObject(i)?.let(::add)
        }
    }
}
