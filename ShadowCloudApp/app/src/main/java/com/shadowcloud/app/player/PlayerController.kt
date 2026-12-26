package com.shadowcloud.app.player

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.MoreExecutors
import com.shadowcloud.app.data.OfflineTrackStore
import com.shadowcloud.app.data.SettingsStore
import com.shadowcloud.app.data.Track
import com.shadowcloud.app.network.SoundCloudClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

enum class RepeatMode { OFF, ALL, ONE }

data class PlayerUiState(
    val currentTrack: Track? = null,
    val queue: List<Track> = emptyList(),
    val currentIndex: Int = -1,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val shuffle: Boolean = false,
    val repeatMode: RepeatMode = RepeatMode.OFF,
    val sleepTimerRemainingSec: Int = 0,
    val streamFormatLabel: String = "",
    val error: String? = null
)

class PlayerController(
    private val context: Context,
    private val client: SoundCloudClient,
    private val settingsStore: SettingsStore,
    private val offlineTrackStore: OfflineTrackStore? = null
) {
    companion object {
        private const val TAG = "PlayerController"
        private val json = Json { ignoreUnknownKeys = true }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var mediaController: MediaController? = null
    private var localPlayer: ExoPlayer? = null
    private var progressJob: Job? = null
    private var sleepTimerJob: Job? = null
    private var loadJob: Job? = null
    private var isLoadingTrack: Boolean = false
    private var midTrackRetries: Int = 0
    private var lastKnownPositionMs: Long = 0L
    private var lastMediaItem: MediaItem? = null
    private var lastMediaTrackId: Long = -1L
    private var unshuffledQueue: List<Track> = emptyList()

    private val _state = MutableStateFlow(PlayerUiState())
    val state: StateFlow<PlayerUiState> = _state.asStateFlow()

    private fun activePlayer(): Player? = localPlayer ?: mediaController

    fun attachLocalPlayer(player: ExoPlayer) {
        if (localPlayer === player) return
        localPlayer?.removeListener(playerListener)
        mediaController?.removeListener(playerListener)
        localPlayer = player
        player.addListener(playerListener)
        startProgressLoop()
        Log.i(TAG, "Attached direct ExoPlayer instance")
    }

    fun detachLocalPlayer(player: ExoPlayer) {
        if (localPlayer === player) {
            player.removeListener(playerListener)
            localPlayer = null
        }
    }

    init {
        connectController()
    }

    private fun connectController() {
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        val future = MediaController.Builder(context, token).buildAsync()
        future.addListener({
            try {
                val controller = future.get()
                mediaController = controller
                // Only listen on MediaController if direct ExoPlayer is not attached yet.
                if (localPlayer == null) {
                    controller.addListener(playerListener)
                }
                startProgressLoop()
            } catch (e: Exception) {
                Log.e(TAG, "Failed to connect MediaController: ${e.message}")
            }
        }, MoreExecutors.directExecutor())
    }

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            _state.update { it.copy(isPlaying = isPlaying) }
        }

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int
        ) {
            if (isLoadingTrack) return
            val pos = newPosition.positionMs.coerceAtLeast(0L)
            lastKnownPositionMs = pos
            _state.update { it.copy(positionMs = pos) }
            Log.i(TAG, "onPositionDiscontinuity: ${oldPosition.positionMs} -> $pos reason=$reason")
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (isLoadingTrack) {
                _state.update { it.copy(isBuffering = true) }
                return
            }
            val p = activePlayer()
            val st = _state.value
            val pos = p?.currentPosition?.takeIf { it >= 0 } ?: lastKnownPositionMs
            val dur = p?.duration?.takeIf { it > 0 } ?: st.currentTrack?.durationMs ?: 0L
            _state.update {
                it.copy(
                    isBuffering = playbackState == Player.STATE_BUFFERING,
                    durationMs = dur
                )
            }
            if (playbackState == Player.STATE_ENDED) {
                val track = st.currentTrack
                // Guard against truncated HTTP streams / early EOF cutting off a track halfway!
                if (track != null && dur > 20_000L && pos < dur - 8_000L && midTrackRetries < 3) {
                    midTrackRetries += 1
                    val resumeAt = pos.coerceAtLeast(0L)
                    Log.w(TAG, "Early EOF at ${resumeAt}ms / ${dur}ms for ${track.title}; retrying ($midTrackRetries/3)")
                    loadAndPlay(track, resumePositionMs = resumeAt, isRetry = true)
                    return
                }
                onTrackEnded()
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            Log.e(TAG, "Playback error: ${error.errorCodeName} ${error.message}")
            if (isLoadingTrack) return
            val track = _state.value.currentTrack
            val resumeAt = activePlayer()?.currentPosition?.takeIf { it > 0 } ?: lastKnownPositionMs
            val isRecoverableIo = error.errorCode in setOf(
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
                PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
                PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
                PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE,
                PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW
            )
            if (track != null && isRecoverableIo && midTrackRetries < 3) {
                midTrackRetries += 1
                Log.w(TAG, "Recovering mid-track at ${resumeAt}ms ($midTrackRetries/3) after ${error.errorCodeName}")
                loadAndPlay(track, resumePositionMs = resumeAt, isRetry = true)
                return
            }
            _state.update { it.copy(error = "Ошибка воспроизведения: ${error.errorCodeName}", isBuffering = false) }
        }
    }

    private fun startProgressLoop() {
        progressJob?.cancel()
        progressJob = scope.launch {
            while (isActive) {
                val p = activePlayer()
                if (p != null && _state.value.currentTrack != null && !isLoadingTrack) {
                    val pos = p.currentPosition.coerceAtLeast(0L)
                    if (pos > 0L) lastKnownPositionMs = pos
                    val dur = p.duration.takeIf { it > 0 } ?: _state.value.currentTrack?.durationMs ?: 0L
                    _state.update { it.copy(positionMs = pos, durationMs = dur) }
                }
                delay(400)
            }
        }
    }

    fun playTrack(track: Track, newQueue: List<Track> = listOf(track)) {
        val queue = newQueue.ifEmpty { listOf(track) }
        val index = queue.indexOfFirst { it.id == track.id }.coerceAtLeast(0)
        _state.update {
            it.copy(
                currentTrack = queue[index],
                queue = queue,
                currentIndex = index,
                positionMs = 0L,
                durationMs = queue[index].durationMs,
                isBuffering = true,
                error = null
            )
        }
        loadAndPlay(queue[index])
        recordRecent(queue[index])
    }

    fun addToQueue(track: Track) {
        _state.update { st ->
            if (st.queue.isEmpty()) {
                playTrack(track)
                st
            } else {
                st.copy(queue = st.queue + track)
            }
        }
    }

    fun removeFromQueue(index: Int) {
        _state.update { st ->
            if (index !in st.queue.indices) return@update st
            val mutable = st.queue.toMutableList()
            mutable.removeAt(index)
            val newIndex = when {
                mutable.isEmpty() -> -1
                index < st.currentIndex -> st.currentIndex - 1
                index == st.currentIndex -> st.currentIndex.coerceAtMost(mutable.lastIndex)
                else -> st.currentIndex
            }
            st.copy(queue = mutable, currentIndex = newIndex)
        }
    }

    fun moveQueueItem(fromIndex: Int, toIndex: Int) {
        _state.update { st ->
            if (fromIndex !in st.queue.indices || toIndex !in st.queue.indices || fromIndex == toIndex) {
                return@update st
            }
            val mutable = st.queue.toMutableList()
            val item = mutable.removeAt(fromIndex)
            mutable.add(toIndex, item)
            val newCurrent = when (st.currentIndex) {
                fromIndex -> toIndex
                in (toIndex until fromIndex) -> st.currentIndex + 1
                in (fromIndex + 1..toIndex) -> st.currentIndex - 1
                else -> st.currentIndex
            }
            st.copy(queue = mutable, currentIndex = newCurrent)
        }
    }

    fun shuffleQueue() {
        toggleShuffle()
    }

    fun clearQueue() {
        val current = _state.value.currentTrack
        if (current != null) {
            _state.update { it.copy(queue = listOf(current), currentIndex = 0) }
        } else {
            _state.update { it.copy(queue = emptyList(), currentIndex = -1) }
        }
    }

    @OptIn(UnstableApi::class)
    private fun loadAndPlay(track: Track, resumePositionMs: Long = 0L, isRetry: Boolean = false) {
        if (!isRetry) {
            midTrackRetries = 0
            lastKnownPositionMs = 0L
        }
        isLoadingTrack = true
        loadJob?.cancel()
        loadJob = scope.launch {
            if (isRetry) {
                delay(400L * midTrackRetries)
            }
            try {
                // Ensure service / player is ready; wait briefly if still starting up.
                var p = activePlayer()
                var waits = 0
                while (p == null && waits < 20) {
                    delay(100L)
                    p = activePlayer()
                    waits++
                }
                if (p == null) {
                    isLoadingTrack = false
                    _state.update { it.copy(error = "Плеер ещё инициализируется", isBuffering = false) }
                    return@launch
                }

                // NEVER call stop() between tracks (matches official SoundCloud PlaybackManager):
                // stop() enters STATE_IDLE and dismisses HyperOS Dynamic Island / One UI Now Bar.
                // Pausing stops old audio immediately while keeping the media capsule alive!
                if (!isRetry && p.isPlaying) {
                    p.pause()
                }

                val localFile = offlineTrackStore?.getLocalFile(track.id)
                val artUrl = track.mediumArtwork() ?: track.highResArtwork()

                // Fetch artwork bytes IN PARALLEL with stream resolution so the MediaItem
                // already contains the new artworkData before setMediaItem() is called —
                // zero replaceMediaItem() flicker and instant Dynamic Island update!
                val (streamInfo, artBytes) = coroutineScope {
                    val artDeferred = async {
                        withTimeoutOrNull(1_800L) { client.fetchArtworkBytes(artUrl) }
                    }
                    val streamDeferred = async {
                        if (localFile != null) null
                        else {
                            val settings = settingsStore.current()
                            client.resolveStream(track, preferHighQuality = settings.preferHighQuality)
                        }
                    }
                    streamDeferred.await() to artDeferred.await()
                }

                val metaBuilder = MediaMetadata.Builder()
                    .setTitle(track.title)
                    .setDisplayTitle(track.title)
                    .setArtist(track.artist)
                    .setAlbumTitle(track.genre.ifBlank { "SoundCloud" })
                    .setArtworkUri(track.highResArtwork()?.let(Uri::parse))
                if (track.durationMs > 0L) {
                    metaBuilder.setDurationMs(track.durationMs)
                }
                if (artBytes != null) {
                    metaBuilder.setArtworkData(artBytes, MediaMetadata.PICTURE_TYPE_FRONT_COVER)
                }
                val metadata = metaBuilder.build()

                val itemBuilder: MediaItem.Builder
                val fmtLabel: String
                if (localFile != null) {
                    val mime = if (localFile.extension.equals("mp3", ignoreCase = true)) {
                        MimeTypes.AUDIO_MPEG
                    } else {
                        MimeTypes.AUDIO_MP4
                    }
                    itemBuilder = MediaItem.Builder()
                        .setUri(Uri.fromFile(localFile))
                        .setMimeType(mime)
                        .setMediaId(track.id.toString())
                        .setMediaMetadata(metadata)
                    fmtLabel = "Офлайн • ${localFile.extension.uppercase()}"
                } else {
                    val stream = streamInfo!!
                    itemBuilder = MediaItem.Builder()
                        .setUri(stream.url)
                        .setMediaId(track.id.toString())
                        .setMediaMetadata(metadata)
                    if (stream.hls) {
                        itemBuilder.setMimeType(MimeTypes.APPLICATION_M3U8)
                    }
                    fmtLabel = "${if (stream.hls) "HLS" else "MP3"} • ${stream.codec.name}"
                }

                val mediaItem = itemBuilder.build()
                lastMediaItem = mediaItem
                lastMediaTrackId = track.id
                val startPos = resumePositionMs.coerceAtLeast(0L)
                lastKnownPositionMs = startPos

                // Match ExoPlayer/SoundCloud best practice: only pass explicit start position when > 0.
                if (startPos > 0L) {
                    p.setMediaItem(mediaItem, startPos)
                } else {
                    p.setMediaItem(mediaItem)
                }
                p.prepare()
                p.play()
                isLoadingTrack = false

                Log.i(TAG, "loadAndPlay OK: ${track.title} [$fmtLabel] startPos=$startPos hasArt=${artBytes != null}")
                _state.update { it.copy(positionMs = startPos, streamFormatLabel = fmtLabel, error = null) }
            } catch (e: Exception) {
                isLoadingTrack = false
                Log.e(TAG, "Failed to resolve stream for ${track.title}: ${e.message}")
                _state.update {
                    it.copy(
                        isBuffering = false,
                        error = e.message ?: "Не удалось загрузить поток"
                    )
                }
            }
        }
    }

    fun togglePlayPause() {
        val p = activePlayer() ?: return
        if (p.isPlaying) {
            p.pause()
        } else if (p.playbackState == Player.STATE_IDLE && _state.value.currentTrack != null) {
            loadAndPlay(_state.value.currentTrack!!)
        } else {
            p.play()
        }
    }

    fun restartCurrentTrack() {
        val cur = _state.value.currentTrack ?: return
        val p = activePlayer()
        val cached = lastMediaItem?.takeIf { lastMediaTrackId == cur.id }
        lastKnownPositionMs = 0L
        midTrackRetries = 0
        if (p != null && cached != null) {
            // Completely reset the ExoPlayer period/MediaCodec/AudioTrack to frame 0
            // using the already-resolved MediaItem (0 network calls, no stop() so Dynamic
            // Island never disappears, and impossible for the old tail buffer to play!).
            Log.i(TAG, "restartCurrentTrack via cached setMediaItem for ${cur.title}")
            isLoadingTrack = true
            p.setMediaItem(cached)
            p.prepare()
            p.play()
            isLoadingTrack = false
            _state.update { it.copy(positionMs = 0L, isBuffering = true, error = null) }
        } else {
            Log.i(TAG, "restartCurrentTrack via loadAndPlay for ${cur.title}")
            loadAndPlay(cur, resumePositionMs = 0L)
        }
    }

    fun seekTo(positionMs: Long) {
        val target = positionMs.coerceAtLeast(0L)
        if (target == 0L) {
            restartCurrentTrack()
            return
        }
        val p = activePlayer() ?: return
        lastKnownPositionMs = target
        p.seekTo(p.currentMediaItemIndex.coerceAtLeast(0), target)
        _state.update { it.copy(positionMs = target) }
    }

    fun skipNext() {
        val st = _state.value
        if (st.queue.isEmpty()) return
        val nextIndex = if (st.shuffle && st.queue.size > 1) {
            val candidates = st.queue.indices.filter { it != st.currentIndex }
            candidates.random()
        } else {
            st.currentIndex + 1
        }
        if (nextIndex in st.queue.indices) {
            jumpToIndex(nextIndex)
        } else if (st.repeatMode == RepeatMode.ALL) {
            jumpToIndex(0)
        } else {
            scope.launch {
                val settings = settingsStore.current()
                val current = st.currentTrack
                if (settings.autoplayRelated && current != null) {
                    try {
                        val related = client.getRelatedTracks(current.id, 15)
                            .filter { r -> st.queue.none { it.id == r.id } }
                        if (related.isNotEmpty()) {
                            val extended = st.queue + related
                            val idx = st.queue.size
                            _state.update {
                                it.copy(
                                    queue = extended,
                                    currentIndex = idx,
                                    currentTrack = extended[idx],
                                    isBuffering = true
                                )
                            }
                            loadAndPlay(extended[idx])
                            recordRecent(extended[idx])
                        }
                    } catch (_: Exception) {
                    }
                }
            }
        }
    }

    fun skipPrevious() {
        val st = _state.value
        val p = activePlayer()
        val livePos = p?.currentPosition?.coerceAtLeast(0L) ?: st.positionMs
        if (st.queue.isEmpty()) {
            seekTo(0L)
            return
        }
        val prevIndex = if (st.currentIndex > 0) {
            st.currentIndex - 1
        } else if (st.repeatMode == RepeatMode.ALL) {
            st.queue.lastIndex
        } else {
            0
        }
        // Matches official SoundCloud DefaultPlaySessionController.q = 3000ms:
        // restart cleanly from 0:00 if >=3s into track OR already on the first track (repeat OFF).
        if (livePos >= 3_000L || prevIndex == st.currentIndex) {
            Log.i(TAG, "skipPrevious -> restartCurrentTrack (livePos=$livePos, prevIndex=$prevIndex, curIdx=${st.currentIndex}, seekable=${p?.isCurrentMediaItemSeekable})")
            restartCurrentTrack()
            return
        }
        jumpToIndex(prevIndex)
    }

    fun jumpToIndex(index: Int) {
        val st = _state.value
        if (index !in st.queue.indices) return
        val track = st.queue[index]
        _state.update {
            it.copy(
                currentIndex = index,
                currentTrack = track,
                positionMs = 0L,
                durationMs = track.durationMs,
                isBuffering = true,
                error = null
            )
        }
        loadAndPlay(track)
        recordRecent(track)
    }

    fun toggleShuffle() {
        _state.update { st ->
            if (!st.shuffle) {
                // Turn ON: snapshot original order and shuffle remaining tracks.
                unshuffledQueue = st.queue
                if (st.queue.size <= 1) {
                    return@update st.copy(shuffle = true)
                }
                val curIdx = st.currentIndex.takeIf { it in st.queue.indices }
                if (curIdx != null) {
                    val current = st.queue[curIdx]
                    val rest = st.queue.toMutableList().also { it.removeAt(curIdx) }
                    rest.shuffle()
                    st.copy(queue = listOf(current) + rest, currentIndex = 0, shuffle = true)
                } else {
                    st.copy(queue = st.queue.shuffled(), currentIndex = 0, shuffle = true)
                }
            } else {
                // Turn OFF: restore original queue order while keeping current track playing.
                val restored = if (unshuffledQueue.isNotEmpty()) unshuffledQueue else st.queue
                val curId = st.currentTrack?.id
                val newIdx = if (curId != null) restored.indexOfFirst { it.id == curId }.coerceAtLeast(0) else 0
                unshuffledQueue = emptyList()
                st.copy(queue = restored, currentIndex = newIdx, shuffle = false)
            }
        }
    }

    fun cycleRepeatMode() {
        _state.update {
            val next = when (it.repeatMode) {
                RepeatMode.OFF -> RepeatMode.ALL
                RepeatMode.ALL -> RepeatMode.ONE
                RepeatMode.ONE -> RepeatMode.OFF
            }
            it.copy(repeatMode = next)
        }
    }

    fun setSleepTimerMinutes(minutes: Int) {
        sleepTimerJob?.cancel()
        if (minutes <= 0) {
            _state.update { it.copy(sleepTimerRemainingSec = 0) }
            return
        }
        var remaining = minutes * 60
        _state.update { it.copy(sleepTimerRemainingSec = remaining) }
        sleepTimerJob = scope.launch {
            while (remaining > 0 && isActive) {
                delay(1000L)
                remaining -= 1
                _state.update { it.copy(sleepTimerRemainingSec = remaining) }
            }
            if (remaining <= 0) {
                activePlayer()?.pause()
            }
        }
    }

    fun clearError() {
        _state.update { it.copy(error = null) }
    }

    private fun onTrackEnded() {
        when (_state.value.repeatMode) {
            RepeatMode.ONE -> {
                seekTo(0L)
                activePlayer()?.play()
            }
            else -> skipNext()
        }
    }

    private fun recordRecent(track: Track) {
        scope.launch(Dispatchers.IO) {
            try {
                val raw = settingsStore.current().recentTracksJson
                val existing = try {
                    json.decodeFromString<List<Track>>(raw)
                } catch (_: Exception) {
                    emptyList()
                }
                val updated = (listOf(track) + existing.filter { it.id != track.id }).take(30)
                settingsStore.setRecentTracksJson(json.encodeToString(updated))
            } catch (_: Exception) {
            }
        }
    }
}
