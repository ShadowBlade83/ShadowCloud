package com.shadowcloud.app.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "shadowcloud_prefs")

enum class DpiStrategy(val key: String, val label: String, val description: String) {
    AUTO("auto", "Auto", "Параллельная гонка всех доступных стратегий"),
    OOB("oob", "OOB (ByeDPI --oob)", "2 сегмента + срочный байт TCP (MSG_OOB, без root)"),
    FRAGMENT_ALL("fragall", "Fragment All (TLS)", "Дробит весь ClientHello на мелкие TLS-записи"),
    TINY_REC("tinyrec", "Tiny TLS Records", "Нарезка ClientHello и SNI на много мелких TLS-записей"),
    MULTISPLIT("multisplit", "Multi-Split (SNI)", "5 TCP-сегментов с паузой: байт 1 + края и середина SNI"),
    BOTH("both", "Both (TLSRec + Split)", "2 TLS-записи в отдельных TCP-сегментах внутри SNI"),
    TLS_REC("tlsrec", "TLS Record Split", "2 валидные TLS-записи, разрез внутри SNI"),
    SPLIT("split", "TCP Split (SNI)", "2 TCP-сегмента, разрез внутри имени хоста"),
    SPLIT_EARLY("splitearly", "TCP Split (1 byte)", "2 TCP-сегмента, разрез после первого байта"),
    PLAIN("plain", "Plain (без обхода)", "Прямое соединение без фрагментации ClientHello");

    companion object {
        fun fromKey(key: String?): DpiStrategy =
            entries.firstOrNull { it.key.equals(key, ignoreCase = true) } ?: AUTO
    }
}

enum class ThemeMode(val key: String, val label: String) {
    SYSTEM("system", "Системная"),
    DARK("dark", "Тёмная"),
    LIGHT("light", "Светлая");

    companion object {
        fun fromKey(key: String?): ThemeMode =
            entries.firstOrNull { it.key.equals(key, ignoreCase = true) } ?: DARK
    }
}

enum class AppLanguage(val key: String, val label: String) {
    SYSTEM("system", "System / Системный"),
    RU("ru", "Русский"),
    EN("en", "English");

    fun isRussian(): Boolean = when (this) {
        RU -> true
        EN -> false
        SYSTEM -> java.util.Locale.getDefault().language.equals("ru", ignoreCase = true)
    }

    companion object {
        fun fromKey(key: String?): AppLanguage =
            entries.firstOrNull { it.key.equals(key, ignoreCase = true) } ?: SYSTEM
    }
}

enum class UiStyle(val key: String, val label: String) {
    MATERIAL("material", "Android Material 3"),
    IOS_LIQUID_GLASS("ios_glass", "iOS Liquid Glass");

    companion object {
        fun fromKey(key: String?): UiStyle =
            entries.firstOrNull { it.key.equals(key, ignoreCase = true) } ?: MATERIAL
    }
}

data class AppSettings(
    val dpiBypassEnabled: Boolean = true,
    val dpiStrategy: DpiStrategy = DpiStrategy.AUTO,
    val dohEnabled: Boolean = true,
    val upstreamProxy: String = "",
    val bypassDomains: Set<String> = DEFAULT_BYPASS_DOMAINS,
    val oauthToken: String? = null,
    val refreshToken: String? = null,
    val tokenExpiresAtMs: Long = 0L,
    val deviceId: String = "",
    val clientId: String? = null,
    val cachedUsername: String? = null,
    val cachedAvatarUrl: String? = null,
    val themeMode: ThemeMode = ThemeMode.DARK,
    val uiStyle: UiStyle = UiStyle.MATERIAL,
    val language: AppLanguage = AppLanguage.SYSTEM,
    val dynamicColor: Boolean = false,
    val autoplayRelated: Boolean = true,
    val preferHighQuality: Boolean = true,
    val searchHistory: List<String> = emptyList(),
    val localLikedIds: Set<Long> = emptySet(),
    val localLikedTracksJson: String = "[]",
    val recentTracksJson: String = "[]"
)

val DEFAULT_BYPASS_DOMAINS: Set<String> = setOf(
    "soundcloud.com",
    "soundcloud.cloud",
    "playback.media-streaming.soundcloud.cloud",
    "api-v2.soundcloud.com",
    "api-mobile.soundcloud.com",
    "api.soundcloud.com",
    "api-mobi.soundcloud.com",
    "api-auth.soundcloud.com",
    "graph.soundcloud.com",
    "auth.soundcloud.com",
    "secure.soundcloud.com",
    "mobi.soundcloud.com",
    "m.soundcloud.com",
    "on.soundcloud.com",
    "a-v2.sndcdn.com",
    "cf-media.sndcdn.com",
    "cf-hls-media.sndcdn.com",
    "cf-hls-opus-media.sndcdn.com",
    "i1.sndcdn.com",
    "i2.sndcdn.com",
    "i3.sndcdn.com",
    "i4.sndcdn.com",
    "a1.sndcdn.com",
    "sndcdn.com",
    "soundcloud.app.goo.gl"
)

class SettingsStore(private val context: Context) {

    private object Keys {
        val DPI_ENABLED = booleanPreferencesKey("dpi_enabled")
        val DPI_STRATEGY = stringPreferencesKey("dpi_strategy")
        val DOH_ENABLED = booleanPreferencesKey("doh_enabled")
        val UPSTREAM_PROXY = stringPreferencesKey("upstream_proxy")
        val BYPASS_DOMAINS = stringSetPreferencesKey("bypass_domains")
        val OAUTH_TOKEN = stringPreferencesKey("oauth_token")
        val REFRESH_TOKEN = stringPreferencesKey("refresh_token")
        val TOKEN_EXPIRES_AT = longPreferencesKey("token_expires_at_ms")
        val DEVICE_ID = stringPreferencesKey("device_id")
        val PENDING_PKCE_VERIFIER = stringPreferencesKey("pending_pkce_verifier")
        val CLIENT_ID = stringPreferencesKey("client_id")
        val CACHED_USERNAME = stringPreferencesKey("cached_username")
        val CACHED_AVATAR_URL = stringPreferencesKey("cached_avatar_url")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val UI_STYLE = stringPreferencesKey("ui_style")
        val LANGUAGE = stringPreferencesKey("language")
        val DYNAMIC_COLOR = booleanPreferencesKey("dynamic_color")
        val AUTOPLAY_RELATED = booleanPreferencesKey("autoplay_related")
        val PREFER_HIGH_QUALITY = booleanPreferencesKey("prefer_high_quality")
        val SEARCH_HISTORY = stringPreferencesKey("search_history")
        val LOCAL_LIKED_IDS = stringSetPreferencesKey("local_liked_ids")
        val LOCAL_LIKED_TRACKS_JSON = stringPreferencesKey("local_liked_tracks_json")
        val RECENT_TRACKS_JSON = stringPreferencesKey("recent_tracks_json")
    }

    val settings: Flow<AppSettings> = context.dataStore.data.map { prefs ->
        val historyRaw = prefs[Keys.SEARCH_HISTORY].orEmpty()
        val history = if (historyRaw.isBlank()) emptyList() else historyRaw.split("\n").filter { it.isNotBlank() }
        val localLikes = prefs[Keys.LOCAL_LIKED_IDS]?.mapNotNull { it.toLongOrNull() }?.toSet() ?: emptySet()
        AppSettings(
            dpiBypassEnabled = prefs[Keys.DPI_ENABLED] ?: true,
            dpiStrategy = DpiStrategy.fromKey(prefs[Keys.DPI_STRATEGY]),
            dohEnabled = prefs[Keys.DOH_ENABLED] ?: true,
            upstreamProxy = prefs[Keys.UPSTREAM_PROXY].orEmpty(),
            bypassDomains = prefs[Keys.BYPASS_DOMAINS]?.takeIf { it.isNotEmpty() } ?: DEFAULT_BYPASS_DOMAINS,
            oauthToken = prefs[Keys.OAUTH_TOKEN]?.takeIf { it.isNotBlank() },
            refreshToken = prefs[Keys.REFRESH_TOKEN]?.takeIf { it.isNotBlank() },
            tokenExpiresAtMs = prefs[Keys.TOKEN_EXPIRES_AT] ?: 0L,
            deviceId = prefs[Keys.DEVICE_ID].orEmpty(),
            clientId = prefs[Keys.CLIENT_ID]?.takeIf { it.isNotBlank() },
            cachedUsername = prefs[Keys.CACHED_USERNAME]?.takeIf { it.isNotBlank() },
            cachedAvatarUrl = prefs[Keys.CACHED_AVATAR_URL]?.takeIf { it.isNotBlank() },
            themeMode = ThemeMode.fromKey(prefs[Keys.THEME_MODE]),
            uiStyle = UiStyle.fromKey(prefs[Keys.UI_STYLE]),
            language = AppLanguage.fromKey(prefs[Keys.LANGUAGE]),
            dynamicColor = prefs[Keys.DYNAMIC_COLOR] ?: false,
            autoplayRelated = prefs[Keys.AUTOPLAY_RELATED] ?: true,
            preferHighQuality = prefs[Keys.PREFER_HIGH_QUALITY] ?: true,
            searchHistory = history,
            localLikedIds = localLikes,
            localLikedTracksJson = prefs[Keys.LOCAL_LIKED_TRACKS_JSON] ?: "[]",
            recentTracksJson = prefs[Keys.RECENT_TRACKS_JSON] ?: "[]"
        )
    }

    suspend fun current(): AppSettings = settings.first()

    suspend fun setDpiBypassEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.DPI_ENABLED] = enabled }
    }

    suspend fun setDpiStrategy(strategy: DpiStrategy) {
        context.dataStore.edit { it[Keys.DPI_STRATEGY] = strategy.key }
    }

    suspend fun setDohEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.DOH_ENABLED] = enabled }
    }

    suspend fun setUpstreamProxy(proxy: String) {
        context.dataStore.edit {
            val clean = proxy.trim()
            if (clean.isEmpty()) it.remove(Keys.UPSTREAM_PROXY) else it[Keys.UPSTREAM_PROXY] = clean
        }
    }

    suspend fun setBypassDomains(domains: Set<String>) {
        context.dataStore.edit {
            it[Keys.BYPASS_DOMAINS] = domains.map { d -> d.trim().lowercase() }.filter { d -> d.isNotEmpty() }.toSet()
        }
    }

    suspend fun setOAuthToken(
        token: String?,
        username: String? = null,
        avatarUrl: String? = null,
        refreshToken: String? = null,
        expiresAtMs: Long = 0L
    ) {
        context.dataStore.edit {
            if (token.isNullOrBlank()) {
                it.remove(Keys.OAUTH_TOKEN)
                it.remove(Keys.REFRESH_TOKEN)
                it.remove(Keys.TOKEN_EXPIRES_AT)
                it.remove(Keys.CACHED_USERNAME)
                it.remove(Keys.CACHED_AVATAR_URL)
            } else {
                it[Keys.OAUTH_TOKEN] = token
                if (!refreshToken.isNullOrBlank()) {
                    it[Keys.REFRESH_TOKEN] = refreshToken
                }
                if (expiresAtMs > 0L) {
                    it[Keys.TOKEN_EXPIRES_AT] = expiresAtMs
                }
                if (username != null) it[Keys.CACHED_USERNAME] = username
                if (avatarUrl != null) it[Keys.CACHED_AVATAR_URL] = avatarUrl
            }
        }
    }

    suspend fun getOrCreateDeviceId(): String {
        val existing = current().deviceId
        if (existing.isNotBlank()) return existing
        val generated = java.util.UUID.randomUUID().toString()
        context.dataStore.edit { it[Keys.DEVICE_ID] = generated }
        return generated
    }

    suspend fun savePendingPkceVerifier(verifier: String) {
        context.dataStore.edit { it[Keys.PENDING_PKCE_VERIFIER] = verifier }
    }

    suspend fun consumePendingPkceVerifier(): String? {
        var verifier: String? = null
        context.dataStore.edit { prefs ->
            verifier = prefs[Keys.PENDING_PKCE_VERIFIER]
            prefs.remove(Keys.PENDING_PKCE_VERIFIER)
        }
        return verifier
    }

    suspend fun setAccountInfo(username: String, avatarUrl: String?) {
        context.dataStore.edit {
            it[Keys.CACHED_USERNAME] = username
            if (avatarUrl != null) it[Keys.CACHED_AVATAR_URL] = avatarUrl else it.remove(Keys.CACHED_AVATAR_URL)
        }
    }

    suspend fun setClientId(clientId: String?) {
        context.dataStore.edit {
            if (clientId.isNullOrBlank()) it.remove(Keys.CLIENT_ID) else it[Keys.CLIENT_ID] = clientId
        }
    }

    suspend fun setThemeMode(mode: ThemeMode) {
        context.dataStore.edit { it[Keys.THEME_MODE] = mode.key }
    }

    suspend fun setUiStyle(style: UiStyle) {
        context.dataStore.edit { it[Keys.UI_STYLE] = style.key }
    }

    suspend fun setLanguage(language: AppLanguage) {
        context.dataStore.edit { it[Keys.LANGUAGE] = language.key }
    }

    suspend fun setLocalLikedTracksJson(json: String) {
        context.dataStore.edit { it[Keys.LOCAL_LIKED_TRACKS_JSON] = json }
    }

    suspend fun setDynamicColor(enabled: Boolean) {
        context.dataStore.edit { it[Keys.DYNAMIC_COLOR] = enabled }
    }

    suspend fun setAutoplayRelated(enabled: Boolean) {
        context.dataStore.edit { it[Keys.AUTOPLAY_RELATED] = enabled }
    }

    suspend fun setPreferHighQuality(enabled: Boolean) {
        context.dataStore.edit { it[Keys.PREFER_HIGH_QUALITY] = enabled }
    }

    suspend fun addSearchHistory(query: String) {
        val clean = query.trim()
        if (clean.isEmpty()) return
        context.dataStore.edit { prefs ->
            val current = prefs[Keys.SEARCH_HISTORY].orEmpty()
                .split("\n")
                .filter { it.isNotBlank() && !it.equals(clean, ignoreCase = true) }
            val updated = (listOf(clean) + current).take(15)
            prefs[Keys.SEARCH_HISTORY] = updated.joinToString("\n")
        }
    }

    suspend fun clearSearchHistory() {
        context.dataStore.edit { it.remove(Keys.SEARCH_HISTORY) }
    }

    suspend fun toggleLocalLike(trackId: Long): Boolean {
        var nowLiked = false
        context.dataStore.edit { prefs ->
            val current = prefs[Keys.LOCAL_LIKED_IDS]?.toMutableSet() ?: mutableSetOf()
            val idStr = trackId.toString()
            nowLiked = if (current.contains(idStr)) {
                current.remove(idStr)
                false
            } else {
                current.add(idStr)
                true
            }
            prefs[Keys.LOCAL_LIKED_IDS] = current
        }
        return nowLiked
    }

    suspend fun setRecentTracksJson(json: String) {
        context.dataStore.edit { it[Keys.RECENT_TRACKS_JSON] = json }
    }
}
