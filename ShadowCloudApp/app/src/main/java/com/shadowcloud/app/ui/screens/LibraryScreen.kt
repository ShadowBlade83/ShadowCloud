package com.shadowcloud.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.Login
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.shadowcloud.app.data.DownloadedTrack
import com.shadowcloud.app.data.Playlist
import com.shadowcloud.app.data.Track
import com.shadowcloud.app.data.UserProfile
import com.shadowcloud.app.network.SoundCloudClient
import com.shadowcloud.app.ui.components.ArtistListItem
import com.shadowcloud.app.ui.components.ArtworkBox
import com.shadowcloud.app.ui.components.LocalTrackDownloader
import com.shadowcloud.app.ui.components.PlaylistListItem
import com.shadowcloud.app.ui.components.TrackListItem
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    client: SoundCloudClient,
    isLoggedIn: Boolean,
    username: String?,
    avatarUrl: String?,
    currentTrackId: Long?,
    likedIds: Set<Long>,
    localLikedTracks: List<Track> = emptyList(),
    downloadedTracks: List<DownloadedTrack> = emptyList(),
    recentTracks: List<Track>,
    onPlayTrack: (Track, List<Track>) -> Unit,
    onToggleLike: (Track) -> Unit,
    onDeleteDownload: (Long) -> Unit = {},
    onAddToQueue: (Track) -> Unit,
    onAddToPlaylist: (Track) -> Unit = {},
    onStartRadio: (Track) -> Unit,
    onOpenPlaylist: (Long) -> Unit,
    onOpenArtist: (Long) -> Unit,
    onShare: (Track) -> Unit,
    onOpenLogin: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var tabIndex by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(false) }
    var refreshing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    var likedTracks by remember { mutableStateOf<List<Track>>(emptyList()) }
    var playlists by remember { mutableStateOf<List<Playlist>>(emptyList()) }
    var followings by remember { mutableStateOf<List<UserProfile>>(emptyList()) }
    var showCreatePlaylist by remember { mutableStateOf(false) }
    var newPlaylistTitle by remember { mutableStateOf("") }

    fun loadData(isRefresh: Boolean = false) {
        if (!isLoggedIn || tabIndex == 3 || tabIndex == 4) return
        scope.launch {
            if (isRefresh) refreshing = true else loading = true
            error = null
            try {
                when (tabIndex) {
                    0 -> likedTracks = client.getLikedTracks(50)
                    1 -> playlists = client.getMyPlaylists(50)
                    2 -> followings = client.getMyFollowings(50)
                }
            } catch (e: Exception) {
                error = e.message ?: "Не удалось загрузить медиатеку"
            } finally {
                loading = false
                refreshing = false
            }
        }
    }

    LaunchedEffect(isLoggedIn, tabIndex) {
        loadData()
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // Account Header Card
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                ArtworkBox(
                    url = avatarUrl,
                    modifier = Modifier.size(52.dp),
                    isCircle = true
                )
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (isLoggedIn) username ?: "SoundCloud Аккаунт" else "Анонимный режим",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                    )
                    Text(
                        text = if (isLoggedIn) "Медиатека синхронизирована" else "Войдите, чтобы открыть лайки и плейлисты",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (!isLoggedIn) {
                    Button(onClick = onOpenLogin) {
                        Icon(Icons.Rounded.Login, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Войти")
                    }
                }
            }
        }

        ScrollableTabRow(selectedTabIndex = tabIndex, edgePadding = 12.dp) {
            listOf("Лайки", "Плейлисты", "Подписки", "История", "Скачанные").forEachIndexed { idx, label ->
                Tab(selected = tabIndex == idx, onClick = { tabIndex = idx }, text = { Text(label) })
            }
        }

        PullToRefreshBox(
            isRefreshing = refreshing,
            onRefresh = { loadData(isRefresh = true) },
            modifier = Modifier.fillMaxSize()
        ) {
            when {
                tabIndex == 4 -> {
                    if (downloadedTracks.isEmpty()) {
                        Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                            Text(
                                "Скачанных треков пока нет. Нажмите иконку загрузки в плеере, чтобы слушать офлайн и сохранить MP3 в папку Music/ShadowCloud.",
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    } else {
                        val tracks = downloadedTracks.map { it.track }
                        LazyColumn(contentPadding = PaddingValues(top = 8.dp, bottom = 120.dp, start = 8.dp, end = 8.dp)) {
                            item {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 8.dp, vertical = 6.dp),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Button(
                                        onClick = { onPlayTrack(tracks.first(), tracks) },
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Icon(Icons.Rounded.PlayArrow, null, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text("Слушать")
                                    }
                                    FilledTonalButton(
                                        onClick = {
                                            val shuffled = tracks.shuffled()
                                            onPlayTrack(shuffled.first(), shuffled)
                                        },
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Icon(Icons.Rounded.Shuffle, null, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text("Перемешать")
                                    }
                                }
                            }
                            items(downloadedTracks, key = { it.track.id }) { dl ->
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Box(modifier = Modifier.weight(1f)) {
                                        TrackListItem(
                                            track = dl.track,
                                            isCurrent = dl.track.id == currentTrackId,
                                            isLiked = dl.track.id in likedIds,
                                            onClick = { onPlayTrack(dl.track, tracks) },
                                            onToggleLike = { onToggleLike(dl.track) },
                                            onAddToQueue = { onAddToQueue(dl.track) },
                                            onAddToPlaylist = { onAddToPlaylist(dl.track) },
                                            onStartRadio = { onStartRadio(dl.track) },
                                            onOpenArtist = { onOpenArtist(dl.track.artistId) },
                                            onShare = { onShare(dl.track) }
                                        )
                                    }
                                    androidx.compose.material3.IconButton(onClick = { onDeleteDownload(dl.track.id) }) {
                                        Icon(Icons.Rounded.Delete, contentDescription = "Удалить загрузку", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            }
                        }
                    }
                }
                tabIndex == 3 -> {
                    if (recentTracks.isEmpty()) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text("История прослушиваний пуста", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    } else {
                        LazyColumn(contentPadding = PaddingValues(top = 8.dp, bottom = 120.dp, start = 8.dp, end = 8.dp)) {
                            items(recentTracks) { track ->
                                TrackListItem(
                                    track = track,
                                    isCurrent = track.id == currentTrackId,
                                    isLiked = track.id in likedIds,
                                    onClick = { onPlayTrack(track, recentTracks) },
                                    onToggleLike = { onToggleLike(track) },
                                    onAddToQueue = { onAddToQueue(track) },
                                    onAddToPlaylist = { onAddToPlaylist(track) },
                                    onStartRadio = { onStartRadio(track) },
                                    onOpenArtist = { onOpenArtist(track.artistId) },
                                    onShare = { onShare(track) }
                                )
                            }
                        }
                    }
                }
                tabIndex == 0 && !isLoggedIn -> {
                    if (localLikedTracks.isEmpty()) {
                        Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                            Text(
                                "Ставьте лайки ♥ на треки — они сохраняются локально даже без аккаунта",
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    } else {
                        LazyColumn(contentPadding = PaddingValues(top = 8.dp, bottom = 120.dp, start = 8.dp, end = 8.dp)) {
                            item {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 8.dp, vertical = 6.dp),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Button(
                                        onClick = { onPlayTrack(localLikedTracks.first(), localLikedTracks) },
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Icon(Icons.Rounded.PlayArrow, null, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text("Слушать")
                                    }
                                    FilledTonalButton(
                                        onClick = {
                                            val shuffled = localLikedTracks.shuffled()
                                            onPlayTrack(shuffled.first(), shuffled)
                                        },
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Icon(Icons.Rounded.Shuffle, null, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text("Перемешать")
                                    }
                                    val dl = LocalTrackDownloader.current
                                    androidx.compose.material3.IconButton(
                                        onClick = { dl.onDownloadTracksBatch(localLikedTracks, "Лайки") }
                                    ) {
                                        Icon(Icons.Rounded.Download, contentDescription = "Скачать все лайки")
                                    }
                                }
                            }
                            items(localLikedTracks) { track ->
                                TrackListItem(
                                    track = track,
                                    isCurrent = track.id == currentTrackId,
                                    isLiked = track.id in likedIds,
                                    onClick = { onPlayTrack(track, localLikedTracks) },
                                    onToggleLike = { onToggleLike(track) },
                                    onAddToQueue = { onAddToQueue(track) },
                                    onAddToPlaylist = { onAddToPlaylist(track) },
                                    onStartRadio = { onStartRadio(track) },
                                    onOpenArtist = { onOpenArtist(track.artistId) },
                                    onShare = { onShare(track) }
                                )
                            }
                        }
                    }
                }
                !isLoggedIn -> {
                    Column(
                        modifier = Modifier.fillMaxSize().padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Icon(Icons.Rounded.Person, null, modifier = Modifier.size(56.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(12.dp))
                        Text("Войдите в аккаунт SoundCloud", style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.height(6.dp))
                        Text("Через встроенный браузер или вставку OAuth-токена", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(16.dp))
                        Button(onClick = onOpenLogin) { Text("Войти в аккаунт") }
                    }
                }
                loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
                error != null -> Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                    Text(error!!, color = MaterialTheme.colorScheme.error)
                }
                else -> LazyColumn(contentPadding = PaddingValues(top = 8.dp, bottom = 120.dp, start = 8.dp, end = 8.dp)) {
                    when (tabIndex) {
                        0 -> {
                            if (likedTracks.isNotEmpty()) {
                                item {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 8.dp, vertical = 6.dp),
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Button(
                                            onClick = { onPlayTrack(likedTracks.first(), likedTracks) },
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            Icon(Icons.Rounded.PlayArrow, null, modifier = Modifier.size(18.dp))
                                            Spacer(Modifier.width(6.dp))
                                            Text("Слушать")
                                        }
                                        FilledTonalButton(
                                            onClick = {
                                                val shuffled = likedTracks.shuffled()
                                                onPlayTrack(shuffled.first(), shuffled)
                                            },
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            Icon(Icons.Rounded.Shuffle, null, modifier = Modifier.size(18.dp))
                                            Spacer(Modifier.width(6.dp))
                                            Text("Перемешать")
                                        }
                                        val dl = LocalTrackDownloader.current
                                        androidx.compose.material3.IconButton(
                                            onClick = { dl.onDownloadTracksBatch(likedTracks, "Лайки") }
                                        ) {
                                            Icon(Icons.Rounded.Download, contentDescription = "Скачать все лайки")
                                        }
                                    }
                                }
                            }
                            items(likedTracks) { track ->
                                TrackListItem(
                                    track = track,
                                    isCurrent = track.id == currentTrackId,
                                    isLiked = true,
                                    onClick = { onPlayTrack(track, likedTracks) },
                                    onToggleLike = { onToggleLike(track) },
                                    onAddToQueue = { onAddToQueue(track) },
                                    onAddToPlaylist = { onAddToPlaylist(track) },
                                    onStartRadio = { onStartRadio(track) },
                                    onOpenArtist = { onOpenArtist(track.artistId) },
                                    onShare = { onShare(track) }
                                )
                            }
                        }
                        1 -> {
                            item {
                                FilledTonalButton(
                                    onClick = { showCreatePlaylist = true },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 8.dp, vertical = 6.dp)
                                ) {
                                    Icon(Icons.Rounded.Add, null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Создать плейлист")
                                }
                            }
                            items(playlists) { playlist ->
                                PlaylistListItem(playlist = playlist, onClick = { onOpenPlaylist(playlist.id) })
                            }
                        }
                        2 -> items(followings) { user ->
                            ArtistListItem(user = user, onClick = { onOpenArtist(user.id) })
                        }
                    }
                }
            }
        }
    }

    if (showCreatePlaylist) {
        AlertDialog(
            onDismissRequest = { showCreatePlaylist = false },
            title = { Text("Новый плейлист") },
            text = {
                OutlinedTextField(
                    value = newPlaylistTitle,
                    onValueChange = { newPlaylistTitle = it },
                    placeholder = { Text("Название плейлиста") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val title = newPlaylistTitle.trim()
                        if (title.isNotEmpty()) {
                            showCreatePlaylist = false
                            newPlaylistTitle = ""
                            scope.launch {
                                val created = client.createPlaylist(title, isPrivate = true)
                                if (created != null) {
                                    playlists = listOf(created) + playlists
                                }
                            }
                        }
                    }
                ) { Text("Создать") }
            },
            dismissButton = {
                TextButton(onClick = { showCreatePlaylist = false }) { Text("Отмена") }
            }
        )
    }
}
