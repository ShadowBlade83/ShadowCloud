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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.shadowcloud.app.data.Playlist
import com.shadowcloud.app.data.Track
import com.shadowcloud.app.data.UserProfile
import com.shadowcloud.app.network.SoundCloudClient
import com.shadowcloud.app.ui.components.ArtistListItem
import com.shadowcloud.app.ui.components.PlaylistListItem
import com.shadowcloud.app.ui.components.TrackListItem
import kotlinx.coroutines.launch

@Composable
fun SearchScreen(
    client: SoundCloudClient,
    history: List<String>,
    currentTrackId: Long?,
    likedIds: Set<Long>,
    onSaveHistory: (String) -> Unit,
    onClearHistory: () -> Unit,
    onPlayTrack: (Track, List<Track>) -> Unit,
    onToggleLike: (Track) -> Unit,
    onAddToQueue: (Track) -> Unit,
    onAddToPlaylist: (Track) -> Unit = {},
    onStartRadio: (Track) -> Unit,
    onOpenPlaylist: (Long) -> Unit,
    onOpenArtist: (Long) -> Unit,
    onShare: (Track) -> Unit,
    onResolveLink: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var tabIndex by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(false) }
    var searched by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    var tracks by remember { mutableStateOf<List<Track>>(emptyList()) }
    var playlists by remember { mutableStateOf<List<Playlist>>(emptyList()) }
    var users by remember { mutableStateOf<List<UserProfile>>(emptyList()) }

    fun performSearch(raw: String) {
        val q = raw.trim()
        if (q.isEmpty()) return
        if (q.contains("soundcloud.com/", ignoreCase = true)) {
            onResolveLink(q)
            return
        }
        onSaveHistory(q)
        searched = true
        scope.launch {
            loading = true
            error = null
            try {
                when (tabIndex) {
                    0 -> tracks = client.searchTracks(q, 30)
                    1 -> playlists = client.searchPlaylists(q, 25)
                    2 -> users = client.searchUsers(q, 25)
                }
            } catch (e: Exception) {
                error = e.message ?: "Ошибка поиска"
            } finally {
                loading = false
            }
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // Search input
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            placeholder = { Text("Треки, артисты, плейлисты или ссылка") },
            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
            trailingIcon = {
                if (query.isNotEmpty()) {
                    IconButton(onClick = {
                        query = ""
                        searched = false
                        error = null
                    }) {
                        Icon(Icons.Rounded.Clear, contentDescription = "Clear")
                    }
                }
            },
            singleLine = true,
            shape = RoundedCornerShape(28.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                focusedBorderColor = MaterialTheme.colorScheme.primary,
                unfocusedBorderColor = MaterialTheme.colorScheme.surfaceContainerHigh
            ),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { performSearch(query) }),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp)
        )

        if (searched) {
            TabRow(selectedTabIndex = tabIndex) {
                listOf("Треки", "Плейлисты", "Исполнители").forEachIndexed { idx, label ->
                    Tab(
                        selected = tabIndex == idx,
                        onClick = {
                            tabIndex = idx
                            if (query.isNotBlank()) performSearch(query)
                        },
                        text = { Text(label) }
                    )
                }
            }
        }

        if (!searched) {
            // Search history
            if (history.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Недавние запросы", style = MaterialTheme.typography.titleMedium)
                    TextButton(onClick = onClearHistory) { Text("Очистить") }
                }
                LazyColumn(contentPadding = PaddingValues(bottom = 120.dp)) {
                    items(history) { h ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    query = h
                                    performSearch(h)
                                }
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Rounded.History, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            Spacer(Modifier.padding(horizontal = 6.dp))
                            Text(h, style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
            } else {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        "Введите запрос или вставьте ссылку soundcloud.com",
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        } else if (loading) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        } else if (error != null) {
            Box(modifier = Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                Text(error!!, color = MaterialTheme.colorScheme.error)
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(top = 8.dp, bottom = 120.dp, start = 8.dp, end = 8.dp)
            ) {
                when (tabIndex) {
                    0 -> if (tracks.isEmpty()) {
                        item {
                            Box(Modifier.fillMaxWidth().height(160.dp), contentAlignment = Alignment.Center) {
                                Text("Ничего не найдено", color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    } else {
                        items(tracks) { track ->
                            TrackListItem(
                                track = track,
                                isCurrent = track.id == currentTrackId,
                                isLiked = track.id in likedIds,
                                onClick = { onPlayTrack(track, tracks) },
                                onToggleLike = { onToggleLike(track) },
                                onAddToQueue = { onAddToQueue(track) },
                                onAddToPlaylist = { onAddToPlaylist(track) },
                                onStartRadio = { onStartRadio(track) },
                                onOpenArtist = { onOpenArtist(track.artistId) },
                                onShare = { onShare(track) }
                            )
                        }
                    }
                    1 -> items(playlists) { playlist ->
                        PlaylistListItem(playlist = playlist, onClick = { onOpenPlaylist(playlist.id) })
                    }
                    2 -> items(users) { user ->
                        ArtistListItem(user = user, onClick = { onOpenArtist(user.id) })
                    }
                }
            }
        }
    }
}
