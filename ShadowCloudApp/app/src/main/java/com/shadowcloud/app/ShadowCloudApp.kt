package com.shadowcloud.app

import android.app.Application
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import com.shadowcloud.app.data.OfflineTrackStore
import com.shadowcloud.app.data.SettingsStore
import com.shadowcloud.app.network.DpiBypassProxy
import com.shadowcloud.app.network.SoundCloudClient
import com.shadowcloud.app.player.PlayerController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class ShadowCloudApp : Application(), SingletonImageLoader.Factory {

    lateinit var settingsStore: SettingsStore
        private set
    lateinit var offlineTrackStore: OfflineTrackStore
        private set
    lateinit var dpiProxy: DpiBypassProxy
        private set
    lateinit var soundCloudClient: SoundCloudClient
        private set
    lateinit var playerController: PlayerController
        private set

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onCreate() {
        super.onCreate()
        settingsStore = SettingsStore(this)
        offlineTrackStore = OfflineTrackStore(this)
        dpiProxy = DpiBypassProxy().apply { start() }
        soundCloudClient = SoundCloudClient(dpiProxy, settingsStore)
        playerController = PlayerController(this, soundCloudClient, settingsStore, offlineTrackStore)

        // Keep proxy and API client synchronized with persisted settings in real time.
        appScope.launch {
            settingsStore.settings.collect { s ->
                dpiProxy.enabled = s.dpiBypassEnabled
                dpiProxy.strategy = s.dpiStrategy
                dpiProxy.dohEnabled = s.dohEnabled
                dpiProxy.domains = s.bypassDomains
                soundCloudClient.upstreamProxy = s.upstreamProxy
                soundCloudClient.syncFromSettings(
                    clientId = s.clientId,
                    token = s.oauthToken,
                    refreshToken = s.refreshToken,
                    expiresAtMs = s.tokenExpiresAtMs
                )
            }
        }
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader.Builder(context)
            .components {
                add(OkHttpNetworkFetcherFactory(callFactory = { soundCloudClient.imageHttpClient }))
            }
            .build()
}
