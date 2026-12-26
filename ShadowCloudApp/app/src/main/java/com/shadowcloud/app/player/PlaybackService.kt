package com.shadowcloud.app.player

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.net.wifi.WifiManager
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.util.BitmapLoader
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import com.shadowcloud.app.MainActivity
import com.shadowcloud.app.ShadowCloudApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {

    companion object {
        private const val TAG = "PlaybackService"
    }

    private var mediaSession: MediaSession? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var localPlayer: ExoPlayer? = null
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        val app = application as ShadowCloudApp

        val okHttpFactory = OkHttpDataSource.Factory(app.soundCloudClient.mediaHttpClient)
        // Wrap OkHttpDataSource in DefaultDataSource so file:// and content:// offline tracks
        // play instantly via FileDataSource while http/https still routes through DPI bypass.
        val dataSourceFactory = DefaultDataSource.Factory(this, okHttpFactory)
        val loadErrorPolicy = object : DefaultLoadErrorHandlingPolicy(6) {
            override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
                val attempt = loadErrorInfo.errorCount.coerceIn(1, 6)
                return (400L * (1L shl (attempt - 1))).coerceAtMost(5_000L)
            }
        }

        // Enable constant-bitrate MP3 seeking so seekTo(0) always works accurately even on
        // MP3 files without a Xing/VBRI header (matches official SoundCloud seeking behavior).
        val extractorsFactory = DefaultExtractorsFactory()
            .setConstantBitrateSeekingEnabled(true)
            .setConstantBitrateSeekingAlwaysEnabled(true)

        val progressiveFactory = ProgressiveMediaSource.Factory(dataSourceFactory, extractorsFactory)
            .setLoadErrorHandlingPolicy(loadErrorPolicy)
        val hlsFactory = HlsMediaSource.Factory(dataSourceFactory)
            .setAllowChunklessPreparation(false)
            .setLoadErrorHandlingPolicy(loadErrorPolicy)
        val fallbackFactory = DefaultMediaSourceFactory(dataSourceFactory, extractorsFactory)
            .setLoadErrorHandlingPolicy(loadErrorPolicy)

        // Mirror SoundCloud's SoundCloudMediaSourceFactory split between HLS and Progressive.
        val mediaSourceFactory = object : MediaSource.Factory {
            override fun setDrmSessionManagerProvider(drmSessionManagerProvider: DrmSessionManagerProvider): MediaSource.Factory = this
            override fun setLoadErrorHandlingPolicy(loadErrorHandlingPolicy: LoadErrorHandlingPolicy): MediaSource.Factory = this
            override fun getSupportedTypes(): IntArray = intArrayOf(C.CONTENT_TYPE_HLS, C.CONTENT_TYPE_OTHER)
            override fun createMediaSource(mediaItem: MediaItem): MediaSource {
                val mime = mediaItem.localConfiguration?.mimeType
                val uriStr = mediaItem.localConfiguration?.uri?.toString().orEmpty()
                return when {
                    mime == MimeTypes.APPLICATION_M3U8 || uriStr.contains(".m3u8", ignoreCase = true) ->
                        hlsFactory.createMediaSource(mediaItem)
                    uriStr.startsWith("file://") || uriStr.startsWith("content://") ->
                        progressiveFactory.createMediaSource(mediaItem)
                    else -> fallbackFactory.createMediaSource(mediaItem)
                }
            }
        }

        // Exact buffer profile copied from official SoundCloud ExoPlayerModule:
        // min=50s, max=180s, start=2.5s, rebuffer=5s, backBuffer=15s (retainBackBufferFromKeyframe=true)
        // Back buffer makes restarting/seeking backward instant without hitting the network.
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                /* minBufferMs = */ 50_000,
                /* maxBufferMs = */ 180_000,
                /* bufferForPlaybackMs = */ 2_500,
                /* bufferForPlaybackAfterRebufferMs = */ 5_000
            )
            .setBackBuffer(15_000, /* retainBackBufferFromKeyframe = */ true)
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()

        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()

        val player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(mediaSourceFactory)
            .setLoadControl(loadControl)
            .setAudioAttributes(audioAttributes, true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
        localPlayer = player

        // Attach the real ExoPlayer directly to PlayerController (same process) to avoid
        // MediaController Binder IPC round-trips and seek/state races (matches SoundCloud BaseExoPlayer).
        app.playerController.attachLocalPlayer(player)

        // Keep Wi-Fi awake during background playback so streams don't drop when screen turns off.
        val wifiManager = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        wifiLock = wifiManager?.createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "ShadowCloud:PlaybackWifiLock")?.apply {
            setReferenceCounted(false)
        }

        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                try {
                    if (isPlaying) {
                        if (wifiLock?.isHeld == false) wifiLock?.acquire()
                    } else {
                        if (wifiLock?.isHeld == true) wifiLock?.release()
                    }
                } catch (_: Exception) {
                }
            }
        })

        // Custom BitmapLoader routed through our DPI-bypassing imageHttpClient + LRU cache so
        // Media3 notifications and HyperOS Dynamic Island always receive fresh artwork.
        val dpiBitmapLoader = object : BitmapLoader {
            override fun supportsMimeType(mimeType: String): Boolean =
                mimeType.startsWith("image/")

            override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> {
                val future = SettableFuture.create<Bitmap>()
                serviceScope.launch {
                    try {
                        val bmp = BitmapFactory.decodeByteArray(data, 0, data.size)
                        if (bmp != null) future.set(bmp)
                        else future.setException(IllegalArgumentException("Failed to decode artwork bytes"))
                    } catch (e: Exception) {
                        future.setException(e)
                    }
                }
                return future
            }

            override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> {
                val future = SettableFuture.create<Bitmap>()
                serviceScope.launch {
                    try {
                        val bytes = app.soundCloudClient.fetchArtworkBytes(uri.toString())
                        if (bytes != null) {
                            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                            if (bmp != null) {
                                future.set(bmp)
                                return@launch
                            }
                        }
                        future.setException(IllegalStateException("Artwork load failed for $uri"))
                    } catch (e: Exception) {
                        future.setException(e)
                    }
                }
                return future
            }
        }

        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        // Expose Prev & Next commands unconditionally so HyperOS Dynamic Island,
        // One UI Now Bar, lock screen, and Bluetooth controls always show both buttons.
        val sessionPlayer = object : ForwardingPlayer(player) {
            override fun getAvailableCommands(): Player.Commands {
                return super.getAvailableCommands().buildUpon()
                    .add(Player.COMMAND_SEEK_TO_PREVIOUS)
                    .add(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
                    .add(Player.COMMAND_SEEK_TO_NEXT)
                    .add(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
                    .add(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)
                    .build()
            }

            override fun isCommandAvailable(command: Int): Boolean {
                return when (command) {
                    Player.COMMAND_SEEK_TO_PREVIOUS,
                    Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
                    Player.COMMAND_SEEK_TO_NEXT,
                    Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
                    Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM -> true
                    else -> super.isCommandAvailable(command)
                }
            }

            override fun hasNextMediaItem(): Boolean = true

            override fun hasPreviousMediaItem(): Boolean = true

            override fun seekToNext() {
                Log.i(TAG, "sessionPlayer.seekToNext()")
                app.playerController.skipNext()
            }

            override fun seekToNextMediaItem() {
                Log.i(TAG, "sessionPlayer.seekToNextMediaItem()")
                app.playerController.skipNext()
            }

            override fun seekToPrevious() {
                Log.i(TAG, "sessionPlayer.seekToPrevious() pos=${player.currentPosition} dur=${player.duration} seekable=${player.isCurrentMediaItemSeekable}")
                app.playerController.skipPrevious()
            }

            override fun seekToPreviousMediaItem() {
                Log.i(TAG, "sessionPlayer.seekToPreviousMediaItem() pos=${player.currentPosition} dur=${player.duration} seekable=${player.isCurrentMediaItemSeekable}")
                app.playerController.skipPrevious()
            }

            override fun seekTo(positionMs: Long) {
                val safe = positionMs.coerceAtLeast(0L)
                Log.i(TAG, "sessionPlayer.seekTo($safe) from pos=${player.currentPosition} seekable=${player.isCurrentMediaItemSeekable}")
                if (safe == 0L && (!player.isCurrentMediaItemSeekable || player.playbackState == Player.STATE_ENDED || player.playbackState == Player.STATE_IDLE)) {
                    app.playerController.restartCurrentTrack()
                } else {
                    player.seekTo(player.currentMediaItemIndex.coerceAtLeast(0), safe)
                }
            }

            override fun seekTo(mediaItemIndex: Int, positionMs: Long) {
                val safe = positionMs.coerceAtLeast(0L)
                Log.i(TAG, "sessionPlayer.seekTo(idx=$mediaItemIndex, pos=$safe) from pos=${player.currentPosition} seekable=${player.isCurrentMediaItemSeekable}")
                if (safe == 0L && (!player.isCurrentMediaItemSeekable || player.playbackState == Player.STATE_ENDED || player.playbackState == Player.STATE_IDLE)) {
                    app.playerController.restartCurrentTrack()
                } else {
                    player.seekTo(mediaItemIndex.coerceAtLeast(0), safe)
                }
            }
        }

        mediaSession = MediaSession.Builder(this, sessionPlayer)
            .setSessionActivity(openAppIntent)
            .setBitmapLoader(dpiBitmapLoader)
            .build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? =
        mediaSession

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = localPlayer
        // Keep service alive while playing or paused with media loaded unless explicitly ended.
        if (player == null || (!player.isPlaying && player.playbackState == Player.STATE_ENDED)) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        val app = application as ShadowCloudApp
        localPlayer?.let { app.playerController.detachLocalPlayer(it) }
        localPlayer = null
        try {
            if (wifiLock?.isHeld == true) wifiLock?.release()
        } catch (_: Exception) {
        }
        wifiLock = null
        mediaSession?.run {
            player.release()
            release()
        }
        mediaSession = null
        serviceScope.cancel()
        super.onDestroy()
    }
}
