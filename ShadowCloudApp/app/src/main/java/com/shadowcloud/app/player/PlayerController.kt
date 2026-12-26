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
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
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
    private var progressJob: Job? = null
    private var sleepTimerJob: Job? = null
    private var loadJob: Job? = null
    private var artworkJob: Job? = null
    private var isLoadingTrack: Boolean = false
    private var midTrackRetries: Int = 0
    private var lastKnownPositionMs: Long = 0L
    private var unshuffledQueue: List<Track> = emptyList()

    private val _state = MutableStateFlow(PlayerUiState())
    val state: StateFlow<PlayerUiState> = _state.asStateFlow()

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
                controller.addListener(playerListener)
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

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (isLoadingTrack) {
                _state.update { it.copy(isBuffering = true) }
                return
            }
            val st = _state.value
            val pos = mediaController?.currentPosition?.takeIf { it > 0 } ?: lastKnownPositionMs
            val dur = mediaController?.duration?.takeIf { it > 0 } ?: st.currentTrack?.durationMs ?: 0L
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
            val track = _state.value.currentTrack
            val resumeAt = mediaController?.currentPosition?.takeIf { it > 0 } ?: lastKnownPositionMs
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
                val mc = mediaController
                if (mc != null && _state.value.currentTrack != null && !isLoadingTrack) {
                    val pos = mc.currentPosition.coerceAtLeast(0L)
                    if (pos > 0L) lastKnownPositionMs = pos
                    val dur = mc.duration.takeIf { it > 0 } ?: _state.value.currentTrack?.durationMs ?: 0L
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
        artworkJob?.cancel()
        loadJob = scope.launch {
            if (isRetry) {
                delay(400L * midTrackRetries)
            }
            try {
                // Play offline file directly with zero network usage if downloaded!
                val localFile = offlineTrackStore?.getLocalFile(track.id)
                val mc = mediaController ?: run {
                    isLoadingTrack = false
                    _state.update { it.copy(error = "Плеер ещё инициализируется", isBuffering = false) }
                    return@launch
                }

                // Immediately stop the previous track so old position / EOF events can never leak.
                if (!isRetry) {
                    mc.stop()
                }

                val baseMetadata = MediaMetadata.Builder()
                    .setTitle(track.title)
                    .setDisplayTitle(track.title)
                    .setArtist(track.artist)
                    .setAlbumTitle(track.genre.ifBlank { "SoundCloud" })
                    .setArtworkUri(track.highResArtwork()?.let(Uri::parse))
                    .build()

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
                        .setMediaMetadata(baseMetadata)
                    fmtLabel = "Офлайн • ${localFile.extension.uppercase()}"
                } else {
                    val settings = settingsStore.current()
                    val stream = client.resolveStream(track, preferHighQuality = settings.preferHighQuality)
                    itemBuilder = MediaItem.Builder()
                        .setUri(stream.url)
                        .setMediaId(track.id.toString())
                        .setMediaMetadata(baseMetadata)
                    if (stream.hls) {
                        itemBuilder.setMimeType(MimeTypes.APPLICATION_M3U8)
                    }
                    fmtLabel = "${if (stream.hls) "HLS" else "MP3"} • ${stream.codec.name}"
                }

                val mediaItem = itemBuilder.build()
                val startPos = resumePositionMs.coerceAtLeast(0L)
                if (startPos > 0L) {
                    mc.setMediaItem(mediaItem, startPos)
                } else {
                    mc.setMediaItem(mediaItem, 0L)
                }
                mc.prepare()
                mc.play()
                isLoadingTrack = false

                _state.update { it.copy(streamFormatLabel = fmtLabel, error = null) }

                // Fetch artwork bytes through DPI bypass proxy and push updated MediaMetadata
                // so HyperOS Dynamic Island / One UI Now Bar always display the NEW cover immediately.
                val artUrl = track.mediumArtwork() ?: track.highResArtwork()
                if (!artUrl.isNullOrBlank()) {
                    artworkJob = scope.launch {
                        val bytes = client.fetchArtworkBytes(artUrl) ?: return@launch
                        if (_state.value.currentTrack?.id != track.id) return@launch
                        val currentItem = mc.currentMediaItem ?: return@launch
                        if (currentItem.mediaId != track.id.toString()) return@launch
                        val updatedMeta = currentItem.mediaMetadata.buildUpon()
                            .setTitle(track.title)
                            .setDisplayTitle(track.title)
                            .setArtist(track.artist)
                            .setAlbumTitle(track.genre.ifBlank { "SoundCloud" })
                            .setArtworkData(bytes, MediaMetadata.PICTURE_TYPE_FRONT_COVER)
                            .build()
                        val updatedItem = currentItem.buildUpon()
                            .setMediaMetadata(updatedMeta)
                            .build()
                        try {
                            mc.replaceMediaItem(mc.currentMediaItemIndex, updatedItem)
                        } catch (_: Exception) {
                        }
                    }
                }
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
        val mc = mediaController ?: return
        if (mc.isPlaying) {
            mc.pause()
        } else if (mc.playbackState == Player.STATE_IDLE && _state.value.currentTrack != null) {
            loadAndPlay(_state.value.currentTrack!!)
        } else {
            mc.play()
        }
    }

    fun seekTo(positionMs: Long) {
        val target = positionMs.coerceAtLeast(0L)
        val mc = mediaController ?: return
        lastKnownPositionMs = target
        mc.seekTo(target)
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
        val mc = mediaController
        val livePos = mc?.currentPosition?.coerceAtLeast(0L) ?: st.positionMs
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
        // If >4s into track OR pressing Prev on the very first track (repeat OFF),
        // restart cleanly from 0:00 without tearing down or reloading the stream.
        if (livePos > 4_000L || prevIndex == st.currentIndex) {
            lastKnownPositionMs = 0L
            midTrackRetries = 0
            seekTo(0L)
            mc?.play()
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
                mediaController?.pause()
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
                mediaController?.play()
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
