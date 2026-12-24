package com.shadowcloud.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.browser.customtabs.CustomTabsIntent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.shadowcloud.app.data.Playlist
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import com.shadowcloud.app.data.AppLanguage
import com.shadowcloud.app.data.AppSettings
import com.shadowcloud.app.ui.i18n.LocalAppStrings
import com.shadowcloud.app.ui.i18n.stringsFor
import com.shadowcloud.app.data.ResolveResult
import com.shadowcloud.app.data.Track
import com.shadowcloud.app.data.UiStyle
import kotlinx.serialization.encodeToString
import com.shadowcloud.app.ui.components.LocalTrackDownloader
import com.shadowcloud.app.ui.components.MiniPlayerBar
import com.shadowcloud.app.ui.components.TrackDownloader
import com.shadowcloud.app.ui.screens.ArtistDetailScreen
import com.shadowcloud.app.ui.screens.HomeScreen
import com.shadowcloud.app.ui.screens.LibraryScreen
import com.shadowcloud.app.ui.screens.NowPlayingSheet
import com.shadowcloud.app.ui.screens.PlaylistDetailScreen
import com.shadowcloud.app.ui.screens.SearchScreen
import com.shadowcloud.app.ui.screens.SettingsScreen
import com.shadowcloud.app.ui.screens.WebLoginDialog
import com.shadowcloud.app.ui.theme.IosAmbientBackdrop
import com.shadowcloud.app.ui.theme.IosLiquidGlassMiniPlayer
import com.shadowcloud.app.ui.theme.IosLiquidGlassTabBar
import com.shadowcloud.app.ui.theme.ShadowCloudTheme
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json

private sealed class DetailRoute {
    data class PlaylistDetail(val id: Long) : DetailRoute()
    data class SystemPlaylistDetail(val urn: String) : DetailRoute()
    data class ArtistDetail(val id: Long) : DetailRoute()
}

class MainActivity : ComponentActivity() {

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    private val incomingAuthCode = MutableStateFlow<String?>(null)
    private val incomingAuthError = MutableStateFlow<String?>(null)

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingAuthIntent(intent)
    }

    private fun handleIncomingAuthIntent(intent: Intent?) {
        val data = intent?.data ?: return
        if (data.scheme == "sc" && data.host == "auth") {
            android.util.Log.i("ShadowCloudAuth", "Incoming redirect: $data")
            val code = data.getQueryParameter("code")
            val err = data.getQueryParameter("error_description") ?: data.getQueryParameter("error")
            if (!code.isNullOrBlank()) {
                incomingAuthCode.value = code
            } else if (!err.isNullOrBlank()) {
                incomingAuthError.value = err
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleIncomingAuthIntent(intent)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        val app = application as ShadowCloudApp
        val initialLink = intent?.dataString?.takeIf { it.contains("soundcloud.com", ignoreCase = true) }

        setContent {
            val settings by app.settingsStore.settings.collectAsState(initial = AppSettings())
            val authCode by incomingAuthCode.collectAsState()
            val authError by incomingAuthError.collectAsState()
            ShadowCloudTheme(
                themeMode = settings.themeMode,
                dynamicColor = settings.dynamicColor
            ) {
                ShadowCloudRoot(
                    app = app,
                    settings = settings,
                    initialLink = initialLink,
                    incomingAuthCode = authCode,
                    incomingAuthError = authError,
                    onConsumeAuthCode = { incomingAuthCode.value = null },
                    onConsumeAuthError = { incomingAuthError.value = null },
                    onOpenCustomTab = { url ->
                        try {
                            CustomTabsIntent.Builder()
                                .setShowTitle(true)
                                .build()
                                .launchUrl(this, Uri.parse(url))
                        } catch (_: Exception) {
                            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                        }
                    },
                    onShareTrack = { track ->
                        if (track.permalinkUrl.isNotBlank()) {
                            val send = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_TEXT, "${track.artist} - ${track.title}\n${track.permalinkUrl}")
                            }
                            startActivity(Intent.createChooser(send, "Поделиться треком"))
                        }
                    }
                )
            }
        }
    }
}

@Composable
private fun ShadowCloudRoot(
    app: ShadowCloudApp,
    settings: AppSettings,
    initialLink: String?,
    incomingAuthCode: String?,
    incomingAuthError: String?,
    onConsumeAuthCode: () -> Unit,
    onConsumeAuthError: () -> Unit,
    onOpenCustomTab: (String) -> Unit,
    onShareTrack: (Track) -> Unit
) {
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val playerState by app.playerController.state.collectAsState()

    var selectedTab by remember { mutableIntStateOf(0) }
    var detailRoute by remember { mutableStateOf<DetailRoute?>(null) }
    var showNowPlaying by remember { mutableStateOf(false) }
    var showWebLogin by remember { mutableStateOf(false) }
    var trackToAddToPlaylist by remember { mutableStateOf<Track?>(null) }
    var deviceId by remember(settings.deviceId) { mutableStateOf(settings.deviceId) }

    LaunchedEffect(Unit) {
        if (deviceId.isBlank()) {
            deviceId = app.settingsStore.getOrCreateDeviceId()
        }
    }

    val json = remember { Json { ignoreUnknownKeys = true } }
    val recentTracks = remember(settings.recentTracksJson) {
        try {
            json.decodeFromString<List<Track>>(settings.recentTracksJson)
        } catch (_: Exception) {
            emptyList()
        }
    }

    val localLikedTracks = remember(settings.localLikedTracksJson) {
        try {
            json.decodeFromString<List<Track>>(settings.localLikedTracksJson)
        } catch (_: Exception) {
            emptyList()
        }
    }
    val downloadedTracks by app.offlineTrackStore.downloads.collectAsState()
    val downloadedIds = remember(downloadedTracks) { downloadedTracks.map { it.track.id }.toSet() }
    var downloadingTrackIds by remember { mutableStateOf<Set<Long>>(emptySet()) }

    fun showMessage(msg: String) {
        scope.launch { snackbarHostState.showSnackbar(msg) }
    }

    fun handleDownloadTrack(track: Track) {
        if (track.id in downloadingTrackIds) return
        if (track.id in downloadedIds) {
            app.offlineTrackStore.deleteDownload(track.id)
            showMessage("Загрузка удалена")
            return
        }
        downloadingTrackIds = downloadingTrackIds + track.id
        showMessage("Скачиваю «${track.title}»...")
        scope.launch {
            app.offlineTrackStore.downloadTrack(app.soundCloudClient, track)
                .onSuccess { dl ->
                    showMessage("Скачано (${dl.extension.uppercase()}) в Music/ShadowCloud")
                }
                .onFailure { e ->
                    showMessage("Ошибка скачивания: ${e.message}")
                }
            downloadingTrackIds = downloadingTrackIds - track.id
        }
    }

    fun handleDownloadTracksBatch(tracks: List<Track>, title: String) {
        val missing = tracks.filter { it.id !in downloadedIds && it.id !in downloadingTrackIds }
        if (missing.isEmpty()) {
            showMessage("«$title» уже полностью скачан")
            return
        }
        showMessage("Скачиваю «$title» (${missing.size} тр.)...")
        scope.launch {
            var ok = 0
            for (t in missing) {
                downloadingTrackIds = downloadingTrackIds + t.id
                val res = app.offlineTrackStore.downloadTrack(app.soundCloudClient, t)
                if (res.isSuccess) ok++
                downloadingTrackIds = downloadingTrackIds - t.id
            }
            showMessage("«$title»: скачано $ok/${missing.size} в Music/ShadowCloud")
        }
    }

    fun handleToggleLike(track: Track) {
        scope.launch {
            val isNowLiked = app.settingsStore.toggleLocalLike(track.id)
            val updated = if (isNowLiked) {
                (listOf(track) + localLikedTracks.filter { it.id != track.id }).distinctBy { it.id }
            } else {
                localLikedTracks.filter { it.id != track.id }
            }
            app.settingsStore.setLocalLikedTracksJson(json.encodeToString(updated))
            if (settings.oauthToken != null) {
                val ok = if (isNowLiked) app.soundCloudClient.likeTrack(track.id) else app.soundCloudClient.unlikeTrack(track.id)
                if (!ok) {
                    showMessage(if (isNowLiked) "Сохранено локально (SoundCloud вернул капчу)" else "Убрано локально")
                }
            } else {
                showMessage(if (isNowLiked) "Добавлено в локальные лайки" else "Удалено из локальных лайков")
            }
        }
    }

    fun handleStartRadio(track: Track) {
        scope.launch {
            try {
                val related = app.soundCloudClient.getRelatedTracks(track.id, 25)
                if (related.isNotEmpty()) {
                    app.playerController.playTrack(related.first(), related)
                    showMessage("Радио по треку «${track.title}»")
                } else {
                    showMessage("Похожие треки не найдены")
                }
            } catch (e: Exception) {
                showMessage("Ошибка радио: ${e.message}")
            }
        }
    }

    fun handleResolveLink(url: String) {
        scope.launch {
            try {
                when (val res = app.soundCloudClient.resolveUrl(url)) {
                    is ResolveResult.SingleTrack -> {
                        app.playerController.playTrack(res.track, listOf(res.track))
                        showNowPlaying = true
                    }
                    is ResolveResult.PlaylistResult -> {
                        detailRoute = DetailRoute.PlaylistDetail(res.playlist.id)
                    }
                    is ResolveResult.UserResult -> {
                        detailRoute = DetailRoute.ArtistDetail(res.user.id)
                    }
                }
            } catch (e: Exception) {
                showMessage("Не удалось открыть ссылку: ${e.message}")
            }
        }
    }

    fun handleAuthCodeLogin(code: String, codeVerifier: String) {
        scope.launch {
            try {
                val pair = app.soundCloudClient.exchangeAuthCode(code, codeVerifier)
                val me = app.soundCloudClient.getMe()
                app.settingsStore.setOAuthToken(
                    token = pair.accessToken,
                    username = me.username,
                    avatarUrl = me.highResAvatar(),
                    refreshToken = pair.refreshToken,
                    expiresAtMs = pair.expiresAtMs
                )
                showMessage("Вы вошли как ${me.username} (OAuth 2.0)")
            } catch (e: Exception) {
                showMessage("Ошибка OAuth-входа: ${e.message}")
            }
        }
    }

    fun handleTokenLogin(token: String) {
        scope.launch {
            app.soundCloudClient.syncFromSettings(settings.clientId, token)
            try {
                val me = app.soundCloudClient.getMe()
                app.settingsStore.setOAuthToken(token, me.username, me.highResAvatar())
                showMessage("Вы вошли как ${me.username}")
            } catch (e: Exception) {
                app.soundCloudClient.syncFromSettings(settings.clientId, null)
                showMessage("Токен не принят: ${e.message}")
            }
        }
    }

    fun startChromeAuth() {
        scope.launch {
            val id = deviceId.ifBlank { app.settingsStore.getOrCreateDeviceId().also { deviceId = it } }
            val pkce = com.shadowcloud.app.network.SoundCloudClient.generatePkcePair()
            app.settingsStore.savePendingPkceVerifier(pkce.verifier)
            val url = com.shadowcloud.app.network.SoundCloudClient.buildPkceAuthUrl(
                codeChallenge = pkce.challenge,
                deviceId = id
            )
            onOpenCustomTab(url)
        }
    }

    LaunchedEffect(incomingAuthCode) {
        val code = incomingAuthCode ?: return@LaunchedEffect
        // Launch in composition scope (NOT LaunchedEffect's scope) because clearing
        // incomingAuthCode cancels LaunchedEffect immediately!
        onConsumeAuthCode()
        scope.launch {
            android.util.Log.i("ShadowCloudAuth", "Exchanging PKCE auth code (len=${code.length})")
            val verifier = app.settingsStore.consumePendingPkceVerifier()
            if (!verifier.isNullOrBlank()) {
                handleAuthCodeLogin(code, verifier)
            } else {
                android.util.Log.w("ShadowCloudAuth", "Missing pending PKCE code_verifier")
                showMessage("Не найден PKCE code_verifier, попробуйте войти снова")
            }
        }
    }

    LaunchedEffect(incomingAuthError) {
        val err = incomingAuthError ?: return@LaunchedEffect
        onConsumeAuthError()
        showMessage("Ошибка OAuth: $err")
    }

    LaunchedEffect(initialLink) {
        if (!initialLink.isNullOrBlank()) {
            handleResolveLink(initialLink)
        }
    }

    val strings = remember(settings.language) { stringsFor(settings.language) }
    CompositionLocalProvider(
        LocalAppStrings provides strings,
        LocalTrackDownloader provides TrackDownloader(
            downloadedIds = downloadedIds,
            onDownloadTrack = ::handleDownloadTrack,
            onDownloadTracksBatch = ::handleDownloadTracksBatch
        )
    ) {
    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            Column {
                if (settings.uiStyle == UiStyle.IOS_LIQUID_GLASS) {
                    IosLiquidGlassMiniPlayer(
                        state = playerState,
                        onExpand = { showNowPlaying = true },
                        onTogglePlay = { app.playerController.togglePlayPause() },
                        onNext = { app.playerController.skipNext() }
                    )
                    IosLiquidGlassTabBar(
                        selectedTab = selectedTab,
                        onSelectTab = { idx -> detailRoute = null; selectedTab = idx }
                    )
                } else {
                    MiniPlayerBar(
                        state = playerState,
                        onExpand = { showNowPlaying = true },
                        onTogglePlay = { app.playerController.togglePlayPause() },
                        onNext = { app.playerController.skipNext() }
                    )
                    NavigationBar {
                        NavigationBarItem(
                            selected = selectedTab == 0 && detailRoute == null,
                            onClick = { detailRoute = null; selectedTab = 0 },
                            icon = { Icon(Icons.Rounded.Home, null) },
                            label = { Text(strings.tabHome) }
                        )
                        NavigationBarItem(
                            selected = selectedTab == 1 && detailRoute == null,
                            onClick = { detailRoute = null; selectedTab = 1 },
                            icon = { Icon(Icons.Rounded.Search, null) },
                            label = { Text(strings.tabSearch) }
                        )
                        NavigationBarItem(
                            selected = selectedTab == 2 && detailRoute == null,
                            onClick = { detailRoute = null; selectedTab = 2 },
                            icon = { Icon(Icons.Rounded.LibraryMusic, null) },
                            label = { Text(strings.tabLibrary) }
                        )
                        NavigationBarItem(
                            selected = selectedTab == 3 && detailRoute == null,
                            onClick = { detailRoute = null; selectedTab = 3 },
                            icon = { Icon(Icons.Rounded.Settings, null) },
                            label = { Text(strings.tabSettings) }
                        )
                    }
                }
            }
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
        ) {
            if (settings.uiStyle == UiStyle.IOS_LIQUID_GLASS) {
                IosAmbientBackdrop()
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
            ) {
            when (val route = detailRoute) {
                is DetailRoute.PlaylistDetail -> PlaylistDetailScreen(
                    playlistId = route.id,
                    client = app.soundCloudClient,
                    currentTrackId = playerState.currentTrack?.id,
                    likedIds = settings.localLikedIds,
                    onBack = { detailRoute = null },
                    onPlayTrack = { t, q -> app.playerController.playTrack(t, q) },
                    onToggleLike = ::handleToggleLike,
                    onAddToQueue = { app.playerController.addToQueue(it); showMessage("Добавлено в очередь") },
                    onAddToPlaylist = { trackToAddToPlaylist = it },
                    onStartRadio = ::handleStartRadio,
                    onOpenArtist = { detailRoute = DetailRoute.ArtistDetail(it) },
                    onShare = onShareTrack,
                    onShowMessage = ::showMessage
                )
                is DetailRoute.SystemPlaylistDetail -> PlaylistDetailScreen(
                    playlistId = 0L,
                    systemPlaylistUrn = route.urn,
                    client = app.soundCloudClient,
                    currentTrackId = playerState.currentTrack?.id,
                    likedIds = settings.localLikedIds,
                    onBack = { detailRoute = null },
                    onPlayTrack = { t, q -> app.playerController.playTrack(t, q) },
                    onToggleLike = ::handleToggleLike,
                    onAddToQueue = { app.playerController.addToQueue(it); showMessage("Добавлено в очередь") },
                    onAddToPlaylist = { trackToAddToPlaylist = it },
                    onStartRadio = ::handleStartRadio,
                    onOpenArtist = { detailRoute = DetailRoute.ArtistDetail(it) },
                    onShare = onShareTrack,
                    onShowMessage = ::showMessage
                )
                is DetailRoute.ArtistDetail -> ArtistDetailScreen(
                    userId = route.id,
                    client = app.soundCloudClient,
                    currentTrackId = playerState.currentTrack?.id,
                    likedIds = settings.localLikedIds,
                    onBack = { detailRoute = null },
                    onPlayTrack = { t, q -> app.playerController.playTrack(t, q) },
                    onToggleLike = ::handleToggleLike,
                    onAddToQueue = { app.playerController.addToQueue(it); showMessage("Добавлено в очередь") },
                    onAddToPlaylist = { trackToAddToPlaylist = it },
                    onStartRadio = ::handleStartRadio,
                    onOpenPlaylist = { detailRoute = DetailRoute.PlaylistDetail(it) },
                    onShare = onShareTrack
                )
                null -> when (selectedTab) {
                    0 -> HomeScreen(
                        client = app.soundCloudClient,
                        isLoggedIn = settings.oauthToken != null,
                        dpiEnabled = settings.dpiBypassEnabled,
                        dpiStrategyLabel = settings.dpiStrategy.label,
                        currentTrackId = playerState.currentTrack?.id,
                        likedIds = settings.localLikedIds,
                        recentTracks = recentTracks,
                        onPlayTrack = { t, q -> app.playerController.playTrack(t, q) },
                        onToggleLike = ::handleToggleLike,
                        onAddToQueue = { app.playerController.addToQueue(it); showMessage("Добавлено в очередь") },
                        onAddToPlaylist = { trackToAddToPlaylist = it },
                        onStartRadio = ::handleStartRadio,
                        onOpenPlaylist = { detailRoute = DetailRoute.PlaylistDetail(it) },
                        onOpenSystemPlaylist = { detailRoute = DetailRoute.SystemPlaylistDetail(it) },
                        onOpenArtist = { detailRoute = DetailRoute.ArtistDetail(it) },
                        onShare = onShareTrack,
                        onResolveLink = ::handleResolveLink,
                        onOpenDpiSettings = { selectedTab = 3 }
                    )
                    1 -> SearchScreen(
                        client = app.soundCloudClient,
                        history = settings.searchHistory,
                        currentTrackId = playerState.currentTrack?.id,
                        likedIds = settings.localLikedIds,
                        onSaveHistory = { scope.launch { app.settingsStore.addSearchHistory(it) } },
                        onClearHistory = { scope.launch { app.settingsStore.clearSearchHistory() } },
                        onPlayTrack = { t, q -> app.playerController.playTrack(t, q) },
                        onToggleLike = ::handleToggleLike,
                        onAddToQueue = { app.playerController.addToQueue(it); showMessage("Добавлено в очередь") },
                        onAddToPlaylist = { trackToAddToPlaylist = it },
                        onStartRadio = ::handleStartRadio,
                        onOpenPlaylist = { detailRoute = DetailRoute.PlaylistDetail(it) },
                        onOpenArtist = { detailRoute = DetailRoute.ArtistDetail(it) },
                        onShare = onShareTrack,
                        onResolveLink = ::handleResolveLink
                    )
                    2 -> LibraryScreen(
                        client = app.soundCloudClient,
                        isLoggedIn = settings.oauthToken != null,
                        username = settings.cachedUsername,
                        avatarUrl = settings.cachedAvatarUrl,
                        currentTrackId = playerState.currentTrack?.id,
                        likedIds = settings.localLikedIds,
                        localLikedTracks = localLikedTracks,
                        downloadedTracks = downloadedTracks,
                        recentTracks = recentTracks,
                        onPlayTrack = { t, q -> app.playerController.playTrack(t, q) },
                        onToggleLike = ::handleToggleLike,
                        onDeleteDownload = { id ->
                            app.offlineTrackStore.deleteDownload(id)
                            showMessage("Загрузка удалена")
                        },
                        onAddToQueue = { app.playerController.addToQueue(it); showMessage("Добавлено в очередь") },
                        onAddToPlaylist = { trackToAddToPlaylist = it },
                        onStartRadio = ::handleStartRadio,
                        onOpenPlaylist = { detailRoute = DetailRoute.PlaylistDetail(it) },
                        onOpenArtist = { detailRoute = DetailRoute.ArtistDetail(it) },
                        onShare = onShareTrack,
                        onOpenLogin = { startChromeAuth() }
                    )
                    3 -> SettingsScreen(
                        settings = settings,
                        proxy = app.dpiProxy,
                        client = app.soundCloudClient,
                        onToggleDpi = { enabled ->
                            app.dpiProxy.enabled = enabled
                            scope.launch { app.settingsStore.setDpiBypassEnabled(enabled) }
                        },
                        onSelectStrategy = { strat ->
                            app.dpiProxy.strategy = strat
                            scope.launch { app.settingsStore.setDpiStrategy(strat) }
                        },
                        onToggleDoh = { enabled ->
                            app.dpiProxy.dohEnabled = enabled
                            scope.launch { app.settingsStore.setDohEnabled(enabled) }
                        },
                        onSaveUpstreamProxy = { p ->
                            app.soundCloudClient.upstreamProxy = p.trim()
                            scope.launch {
                                app.settingsStore.setUpstreamProxy(p)
                                showMessage(if (p.isBlank()) "Внешний прокси сброшен" else "Прокси сохранён: ${p.trim()}")
                            }
                        },
                        onSaveDomains = { domains ->
                            app.dpiProxy.domains = domains
                            scope.launch { app.settingsStore.setBypassDomains(domains) }
                        },
                        onSelectTheme = { mode -> scope.launch { app.settingsStore.setThemeMode(mode) } },
                        onSelectUiStyle = { style -> scope.launch { app.settingsStore.setUiStyle(style) } },
                        onSelectLanguage = { lang -> scope.launch { app.settingsStore.setLanguage(lang) } },
                        onToggleDynamicColor = { enabled -> scope.launch { app.settingsStore.setDynamicColor(enabled) } },
                        onToggleHighQuality = { enabled -> scope.launch { app.settingsStore.setPreferHighQuality(enabled) } },
                        onToggleAutoplay = { enabled -> scope.launch { app.settingsStore.setAutoplayRelated(enabled) } },
                        onOpenChromeLogin = { startChromeAuth() },
                        onOpenWebLogin = { showWebLogin = true },
                        onTokenLogin = ::handleTokenLogin,
                        onLogout = {
                            scope.launch {
                                app.settingsStore.setOAuthToken(null)
                                showMessage("Вы вышли из аккаунта")
                            }
                        }
                    )
                }
            }
        }
        }
    }

    if (showNowPlaying && playerState.currentTrack != null) {
        val current = playerState.currentTrack!!
        NowPlayingSheet(
            state = playerState,
            client = app.soundCloudClient,
            isLiked = current.id in settings.localLikedIds,
            isDownloaded = current.id in downloadedIds,
            isDownloading = current.id in downloadingTrackIds,
            onDismiss = { showNowPlaying = false },
            onTogglePlay = { app.playerController.togglePlayPause() },
            onSeek = { app.playerController.seekTo(it) },
            onPrev = { app.playerController.skipPrevious() },
            onNext = { app.playerController.skipNext() },
            onToggleShuffle = { app.playerController.toggleShuffle() },
            onCycleRepeat = { app.playerController.cycleRepeatMode() },
            onToggleLike = { handleToggleLike(current) },
            onAddToPlaylist = { trackToAddToPlaylist = it },
            onDownloadTrack = ::handleDownloadTrack,
            onJumpToIndex = { app.playerController.jumpToIndex(it) },
            onMoveQueueItem = { from, to -> app.playerController.moveQueueItem(from, to) },
            onShuffleQueue = { app.playerController.shuffleQueue() },
            onRemoveFromQueue = { app.playerController.removeFromQueue(it) },
            onClearQueue = { app.playerController.clearQueue() },
            onStartRadio = ::handleStartRadio,
            onOpenArtist = { detailRoute = DetailRoute.ArtistDetail(it) },
            onSetSleepTimer = { app.playerController.setSleepTimerMinutes(it) },
            onShare = onShareTrack
        )
    }

    if (showWebLogin) {
        WebLoginDialog(
            proxyUrl = app.dpiProxy.proxyUrl(),
            deviceId = deviceId,
            onAuthCodeCaptured = { code, verifier ->
                showWebLogin = false
                handleAuthCodeLogin(code, verifier)
            },
            onTokenCaptured = { token ->
                showWebLogin = false
                handleTokenLogin(token)
            },
            onDismiss = { showWebLogin = false }
        )
    }

    trackToAddToPlaylist?.let { targetTrack ->
        var userPlaylists by remember { mutableStateOf<List<Playlist>>(emptyList()) }
        var loadingPls by remember { mutableStateOf(true) }
        var newTitle by remember { mutableStateOf("") }

        LaunchedEffect(targetTrack.id) {
            loadingPls = true
            userPlaylists = if (settings.oauthToken != null) {
                try {
                    app.soundCloudClient.getMyPlaylists(50)
                } catch (_: Exception) {
                    emptyList()
                }
            } else {
                emptyList()
            }
            loadingPls = false
        }

        AlertDialog(
            onDismissRequest = { trackToAddToPlaylist = null },
            title = { Text("Добавить в плейлист") },
            text = {
                Column(modifier = Modifier.fillMaxWidth()) {
                    if (settings.oauthToken == null) {
                        Text("Войдите в аккаунт SoundCloud, чтобы добавлять треки в плейлисты.")
                    } else if (loadingPls) {
                        Box(Modifier.fillMaxWidth().height(100.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator()
                        }
                    } else {
                        OutlinedTextField(
                            value = newTitle,
                            onValueChange = { newTitle = it },
                            placeholder = { Text("Новый плейлист...") },
                            singleLine = true,
                            trailingIcon = {
                                androidx.compose.material3.IconButton(onClick = {
                                    val t = newTitle.trim()
                                    if (t.isNotEmpty()) {
                                        scope.launch {
                                            val created = app.soundCloudClient.createPlaylist(
                                                title = t,
                                                isPrivate = true,
                                                initialTrackIds = listOf(targetTrack.id)
                                            )
                                            if (created != null) {
                                                showMessage("Создано и добавлено в «${created.title}»")
                                                trackToAddToPlaylist = null
                                            } else {
                                                showMessage("Не удалось создать плейлист")
                                            }
                                        }
                                    }
                                }) {
                                    Icon(Icons.Rounded.Add, contentDescription = "Create")
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(Modifier.height(10.dp))
                        LazyColumn(modifier = Modifier.fillMaxWidth().height(220.dp)) {
                            items(userPlaylists) { pl ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .clickable {
                                            scope.launch {
                                                val (ok, msg) = app.soundCloudClient.addTrackToPlaylist(pl.id, targetTrack.id)
                                                showMessage(if (ok) "Добавлено в «${pl.title}»" else msg)
                                                trackToAddToPlaylist = null
                                            }
                                        }
                                        .padding(horizontal = 8.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(Icons.Rounded.LibraryMusic, null, tint = MaterialTheme.colorScheme.primary)
                                    Spacer(Modifier.width(10.dp))
                                    Text(pl.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1)
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { trackToAddToPlaylist = null }) { Text("Закрыть") }
            }
        )
    }
    }
}
