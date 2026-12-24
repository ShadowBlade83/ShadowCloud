package com.shadowcloud.app.ui.screens

import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.shadowcloud.app.data.Playlist
import com.shadowcloud.app.data.Track
import com.shadowcloud.app.data.UserProfile
import com.shadowcloud.app.network.SoundCloudClient
import com.shadowcloud.app.ui.components.ArtworkBox
import com.shadowcloud.app.ui.components.LocalTrackDownloader
import com.shadowcloud.app.ui.components.PlaylistListItem
import com.shadowcloud.app.ui.components.TrackListItem
import com.shadowcloud.app.ui.components.formatCount

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaylistDetailScreen(
    playlistId: Long,
    systemPlaylistUrn: String? = null,
    client: SoundCloudClient,
    currentTrackId: Long?,
    likedIds: Set<Long>,
    onBack: () -> Unit,
    onPlayTrack: (Track, List<Track>) -> Unit,
    onToggleLike: (Track) -> Unit,
    onAddToQueue: (Track) -> Unit,
    onAddToPlaylist: (Track) -> Unit = {},
    onStartRadio: (Track) -> Unit,
    onOpenArtist: (Long) -> Unit,
    onShare: (Track) -> Unit,
    onShowMessage: (String) -> Unit = {}
) {
    var playlist by remember { mutableStateOf<Playlist?>(null) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var playlistLiked by remember { mutableStateOf(false) }
    var showAddTracksDialog by remember { mutableStateOf(false) }
    var showDeleteConfirm by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(playlistId, systemPlaylistUrn) {
        loading = true
        error = null
        try {
            playlist = if (!systemPlaylistUrn.isNullOrBlank()) {
                client.getSystemPlaylistDetail(systemPlaylistUrn)
            } else {
                client.getPlaylistDetail(playlistId)
            }
        } catch (e: Exception) {
            error = e.message ?: "Ошибка загрузки плейлиста"
        } finally {
            loading = false
        }
    }

    val isSystem = playlist?.isSystemPlaylist == true || !systemPlaylistUrn.isNullOrBlank()

    Column(modifier = Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text(playlist?.title ?: "Плейлист", maxLines = 1, overflow = TextOverflow.Ellipsis) },
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                }
            },
            actions = {
                val downloader = LocalTrackDownloader.current
                val tracksToDl = playlist?.tracks.orEmpty()
                if (tracksToDl.isNotEmpty()) {
                    IconButton(onClick = { downloader.onDownloadTracksBatch(tracksToDl, playlist?.title ?: "Плейлист") }) {
                        Icon(Icons.Rounded.Download, contentDescription = "Скачать весь плейлист")
                    }
                }
                if (!isSystem && playlist != null) {
                    IconButton(onClick = { showAddTracksDialog = true }) {
                        Icon(Icons.Rounded.Add, contentDescription = "Add tracks")
                    }
                    IconButton(onClick = { showDeleteConfirm = true }) {
                        Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete playlist")
                    }
                }
            }
        )
        when {
            loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            error != null -> Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                Text(error!!, color = MaterialTheme.colorScheme.error)
            }
            playlist != null -> {
                val p = playlist!!
                LazyColumn(contentPadding = PaddingValues(bottom = 120.dp)) {
                    item {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            ArtworkBox(
                                url = p.highResArtwork(),
                                modifier = Modifier.size(180.dp),
                                shape = RoundedCornerShape(24.dp)
                            )
                            Spacer(Modifier.height(14.dp))
                            Text(p.title, style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold))
                            Text(
                                text = "${p.artist} • ${p.tracks.size} треков",
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(Modifier.height(14.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                Button(
                                    onClick = { p.tracks.firstOrNull()?.let { onPlayTrack(it, p.tracks) } },
                                    enabled = p.tracks.isNotEmpty()
                                ) {
                                    Icon(Icons.Rounded.PlayArrow, null)
                                    Spacer(Modifier.width(6.dp))
                                    Text("Слушать")
                                }
                                FilledTonalButton(
                                    onClick = {
                                        if (p.tracks.isNotEmpty()) {
                                            val shuffled = p.tracks.shuffled()
                                            onPlayTrack(shuffled.first(), shuffled)
                                        }
                                    },
                                    enabled = p.tracks.isNotEmpty()
                                ) {
                                    Icon(Icons.Rounded.Shuffle, null)
                                    Spacer(Modifier.width(6.dp))
                                    Text("Перемешать")
                                }
                                IconButton(
                                    onClick = {
                                        scope.launch {
                                            val ok = if (playlistLiked) client.unlikePlaylist(p.id) else client.likePlaylist(p.id)
                                            if (ok) {
                                                playlistLiked = !playlistLiked
                                                onShowMessage(if (playlistLiked) "Плейлист добавлен в лайки" else "Убрано из лайков")
                                            } else {
                                                onShowMessage("Не удалось изменить лайк плейлиста")
                                            }
                                        }
                                    }
                                ) {
                                    Icon(
                                        imageVector = if (playlistLiked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                                        contentDescription = "Like playlist",
                                        tint = if (playlistLiked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                    }
                    items(p.tracks) { track ->
                        Box(modifier = Modifier.padding(horizontal = 8.dp)) {
                            TrackListItem(
                                track = track,
                                isCurrent = track.id == currentTrackId,
                                isLiked = track.id in likedIds,
                                onClick = { onPlayTrack(track, p.tracks) },
                                onToggleLike = { onToggleLike(track) },
                                onAddToQueue = { onAddToQueue(track) },
                                onAddToPlaylist = { onAddToPlaylist(track) },
                                onRemoveFromPlaylist = if (!isSystem) {
                                    {
                                        scope.launch {
                                            val (ok, msg) = client.removeTrackFromPlaylist(p.id, track.id)
                                            if (ok) {
                                                val newList = p.tracks.filter { it.id != track.id }
                                                playlist = p.copy(tracks = newList, trackCount = newList.size)
                                            }
                                            onShowMessage(msg)
                                        }
                                    }
                                } else null,
                                onStartRadio = { onStartRadio(track) },
                                onOpenArtist = { onOpenArtist(track.artistId) },
                                onShare = { onShare(track) }
                            )
                        }
                    }
                }
            }
        }
    }

    if (showDeleteConfirm && playlist != null) {
        val p = playlist!!
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text("Удалить плейлист?") },
            text = { Text("Плейлист «${p.title}» будет удалён из вашего аккаунта SoundCloud.") },
            confirmButton = {
                TextButton(onClick = {
                    showDeleteConfirm = false
                    scope.launch {
                        val (ok, msg) = client.deletePlaylist(p.id)
                        onShowMessage(msg)
                        if (ok) onBack()
                    }
                }) {
                    Text("Удалить", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }) { Text("Отмена") }
            }
        )
    }

    if (showAddTracksDialog && playlist != null) {
        val p = playlist!!
        var query by remember { mutableStateOf("") }
        var results by remember { mutableStateOf<List<Track>>(emptyList()) }
        var searching by remember { mutableStateOf(false) }

        fun runSearch() {
            val q = query.trim()
            if (q.isEmpty()) return
            scope.launch {
                searching = true
                results = try {
                    client.searchTracks(q, 20)
                } catch (_: Exception) {
                    emptyList()
                }
                searching = false
            }
        }

        AlertDialog(
            onDismissRequest = { showAddTracksDialog = false },
            title = { Text("Добавить треки в плейлист") },
            text = {
                Column(modifier = Modifier.fillMaxWidth()) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        placeholder = { Text("Поиск треков...") },
                        singleLine = true,
                        trailingIcon = {
                            IconButton(onClick = { runSearch() }) {
                                Icon(Icons.Rounded.Search, contentDescription = "Search")
                            }
                        },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { runSearch() }),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(8.dp))
                    Box(modifier = Modifier.fillMaxWidth().height(260.dp)) {
                        when {
                            searching -> CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
                            results.isEmpty() -> Text(
                                "Введите название трека или артиста",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.align(Alignment.Center)
                            )
                            else -> LazyColumn {
                                items(results) { candidate ->
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(12.dp))
                                            .clickable {
                                                scope.launch {
                                                    val (ok, msg) = client.addTrackToPlaylist(p.id, candidate.id)
                                                    if (ok) {
                                                        val updated = (playlist?.tracks ?: p.tracks) + candidate
                                                        playlist = p.copy(tracks = updated, trackCount = updated.size)
                                                    }
                                                    onShowMessage(msg)
                                                }
                                            }
                                            .padding(horizontal = 6.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        ArtworkBox(url = candidate.mediumArtwork(), modifier = Modifier.size(40.dp), shape = RoundedCornerShape(8.dp))
                                        Spacer(Modifier.width(10.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(candidate.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            Text(candidate.artist, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                                        }
                                        Icon(Icons.Rounded.Add, contentDescription = "Add", tint = MaterialTheme.colorScheme.primary)
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showAddTracksDialog = false }) { Text("Готово") }
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ArtistDetailScreen(
    userId: Long,
    client: SoundCloudClient,
    currentTrackId: Long?,
    likedIds: Set<Long>,
    onBack: () -> Unit,
    onPlayTrack: (Track, List<Track>) -> Unit,
    onToggleLike: (Track) -> Unit,
    onAddToQueue: (Track) -> Unit,
    onAddToPlaylist: (Track) -> Unit = {},
    onStartRadio: (Track) -> Unit,
    onOpenPlaylist: (Long) -> Unit,
    onShare: (Track) -> Unit
) {
    var user by remember { mutableStateOf<UserProfile?>(null) }
    var tracks by remember { mutableStateOf<List<Track>>(emptyList()) }
    var playlists by remember { mutableStateOf<List<Playlist>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var tabIndex by remember { mutableIntStateOf(0) }
    var isFollowing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(userId) {
        loading = true
        error = null
        try {
            user = client.getUserDetail(userId)
            tracks = client.getUserTracks(userId, 40)
            playlists = client.getUserPlaylists(userId, 20)
        } catch (e: Exception) {
            error = e.message ?: "Ошибка загрузки профиля"
        } finally {
            loading = false
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text(user?.username ?: "Исполнитель", maxLines = 1, overflow = TextOverflow.Ellipsis) },
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                }
            }
        )
        when {
            loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            error != null -> Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                Text(error!!, color = MaterialTheme.colorScheme.error)
            }
            user != null -> {
                val u = user!!
                LazyColumn(contentPadding = PaddingValues(bottom = 120.dp)) {
                    item {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 10.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            ArtworkBox(url = u.highResAvatar(), modifier = Modifier.size(112.dp), isCircle = true)
                            Spacer(Modifier.height(10.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(u.username, style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold))
                                if (u.verified) {
                                    Spacer(Modifier.width(6.dp))
                                    Icon(Icons.Rounded.Verified, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                                }
                            }
                            Text(
                                text = "${formatCount(u.followersCount)} подписчиков • ${u.trackCount} треков",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            if (u.city.isNotBlank() || u.countryCode.isNotBlank()) {
                                Text(
                                    text = listOf(u.city, u.countryCode).filter { it.isNotBlank() }.joinToString(", "),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Spacer(Modifier.height(12.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Button(
                                    onClick = { tracks.firstOrNull()?.let { onPlayTrack(it, tracks) } },
                                    enabled = tracks.isNotEmpty()
                                ) {
                                    Icon(Icons.Rounded.PlayArrow, null)
                                    Spacer(Modifier.width(6.dp))
                                    Text("Слушать")
                                }
                                FilledTonalButton(
                                    onClick = {
                                        scope.launch {
                                            val ok = if (isFollowing) client.unfollowUser(u.id) else client.followUser(u.id)
                                            if (ok) isFollowing = !isFollowing
                                        }
                                    }
                                ) {
                                    Icon(Icons.Rounded.PersonAdd, null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(if (isFollowing) "Вы подписаны" else "Подписаться")
                                }
                            }
                        }
                        TabRow(selectedTabIndex = tabIndex) {
                            Tab(selected = tabIndex == 0, onClick = { tabIndex = 0 }, text = { Text("Треки") })
                            Tab(selected = tabIndex == 1, onClick = { tabIndex = 1 }, text = { Text("Плейлисты") })
                        }
                        Spacer(Modifier.height(8.dp))
                    }
                    if (tabIndex == 0) {
                        items(tracks) { track ->
                            Box(modifier = Modifier.padding(horizontal = 8.dp)) {
                                TrackListItem(
                                    track = track,
                                    isCurrent = track.id == currentTrackId,
                                    isLiked = track.id in likedIds,
                                    onClick = { onPlayTrack(track, tracks) },
                                    onToggleLike = { onToggleLike(track) },
                                    onAddToQueue = { onAddToQueue(track) },
                                    onAddToPlaylist = { onAddToPlaylist(track) },
                                    onStartRadio = { onStartRadio(track) },
                                    onShare = { onShare(track) }
                                )
                            }
                        }
                    } else {
                        items(playlists) { playlist ->
                            Box(modifier = Modifier.padding(horizontal = 8.dp)) {
                                PlaylistListItem(playlist = playlist, onClick = { onOpenPlaylist(playlist.id) })
                            }
                        }
                    }
                }
            }
        }
    }
}
