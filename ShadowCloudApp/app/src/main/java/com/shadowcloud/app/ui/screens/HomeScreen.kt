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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.ShieldMoon
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.shadowcloud.app.data.Playlist
import com.shadowcloud.app.data.Track
import com.shadowcloud.app.network.SoundCloudClient
import com.shadowcloud.app.ui.components.ArtworkBox
import com.shadowcloud.app.ui.components.TrackListItem
import kotlinx.coroutines.launch

private val GENRES = listOf(
    "all-music" to "Все",
    "hiphoprap" to "Hip-Hop",
    "danceedm" to "Electronic",
    "pop" to "Pop",
    "rock" to "Rock",
    "trap" to "Trap",
    "phonk" to "Phonk",
    "ambient" to "Ambient",
    "jazzblues" to "Jazz"
)

private val RADIO_STATIONS = listOf(
    "lofi chill" to "Lo-Fi Radio",
    "phonk mix" to "Phonk",
    "workout gym" to "Тренировка",
    "late night vibe" to "Ночной вайб",
    "focus study" to "Фокус",
    "party hits" to "Вечеринка",
    "deep house" to "Deep House",
    "hip hop radio" to "Hip-Hop Mix"
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    client: SoundCloudClient,
    isLoggedIn: Boolean = false,
    dpiEnabled: Boolean,
    dpiStrategyLabel: String,
    currentTrackId: Long?,
    likedIds: Set<Long>,
    recentTracks: List<Track>,
    onPlayTrack: (Track, List<Track>) -> Unit,
    onToggleLike: (Track) -> Unit,
    onAddToQueue: (Track) -> Unit,
    onAddToPlaylist: (Track) -> Unit = {},
    onStartRadio: (Track) -> Unit,
    onOpenPlaylist: (Long) -> Unit = {},
    onOpenSystemPlaylist: (String) -> Unit = {},
    onOpenArtist: (Long) -> Unit,
    onShare: (Track) -> Unit,
    onResolveLink: (String) -> Unit,
    onOpenDpiSettings: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var selectedGenre by remember { mutableStateOf("all-music") }
    var tracks by remember { mutableStateOf<List<Track>>(emptyList()) }
    var suggestedTracks by remember { mutableStateOf<List<Track>>(emptyList()) }
    var streamTracks by remember { mutableStateOf<List<Track>>(emptyList()) }
    var selections by remember { mutableStateOf<List<Pair<String, List<Playlist>>>>(emptyList()) }
    var stations by remember { mutableStateOf<List<Playlist>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var refreshing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var showLinkDialog by remember { mutableStateOf(false) }
    var linkInput by remember { mutableStateOf("") }

    fun openPlaylistItem(p: Playlist) {
        if (p.isSystemPlaylist && p.urn.isNotBlank()) {
            onOpenSystemPlaylist(p.urn)
        } else {
            onOpenPlaylist(p.id)
        }
    }

    fun loadHomeExtras() {
        scope.launch {
            val seedId = recentTracks.firstOrNull()?.id
            val sug = client.getSuggestedTracks(seedTrackId = seedId, limit = 18)
            if (sug.isNotEmpty()) suggestedTracks = sug
        }
        scope.launch {
            if (client.isLoggedIn()) {
                val st = client.getStreamTracks(20)
                if (st.isNotEmpty()) streamTracks = st
            }
        }
        scope.launch {
            val mixed = client.getHomeSelections(8)
                .filter { (title, _) ->
                    val lower = title.lowercase().trim()
                    !lower.contains("recently played") &&
                        !lower.contains("more of what you like") &&
                        !lower.contains("exclusive interviews")
                }
                .map { (title, pls) ->
                    val uniquePls = pls
                        .filter { it.title.isNotBlank() }
                        .distinctBy { if (it.isSystemPlaylist && it.urn.isNotBlank()) it.urn else "${it.id}_${it.title}" }
                    title to uniquePls
                }
                .filter { (_, pls) -> pls.isNotEmpty() }
            if (mixed.isNotEmpty()) selections = mixed
            val radioPls = client.getRadioStations("radio mix", 12)
                .distinctBy { it.id }
            if (radioPls.isNotEmpty()) stations = radioPls
        }
    }

    fun startStation(query: String) {
        scope.launch {
            try {
                val found = client.searchTracks(query, 25)
                if (found.isNotEmpty()) onPlayTrack(found.first(), found)
            } catch (_: Exception) {
            }
        }
    }

    fun loadCharts(isRefresh: Boolean = false) {
        scope.launch {
            if (isRefresh) refreshing = true else loading = true
            error = null
            try {
                tracks = client.getCharts(genre = selectedGenre, trending = true, limit = 30)
            } catch (e: Exception) {
                error = e.message ?: "Не удалось загрузить треки"
            } finally {
                loading = false
                refreshing = false
            }
        }
    }

    LaunchedEffect(isLoggedIn, recentTracks.firstOrNull()?.id) {
        loadHomeExtras()
    }

    LaunchedEffect(selectedGenre) {
        loadCharts()
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column {
                Text(
                    text = "ShadowCloud",
                    style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.ExtraBold),
                    color = MaterialTheme.colorScheme.onBackground
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                // Live DPI status badge
                Surface(
                    shape = RoundedCornerShape(100.dp),
                    color = if (dpiEnabled) MaterialTheme.colorScheme.primaryContainer
                    else MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier
                        .clip(RoundedCornerShape(100.dp))
                        .clickable(onClick = onOpenDpiSettings)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = if (dpiEnabled) Icons.Rounded.Shield else Icons.Rounded.ShieldMoon,
                            contentDescription = null,
                            tint = if (dpiEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = if (dpiEnabled) "DPI: $dpiStrategyLabel" else "DPI выкл",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (dpiEnabled) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                IconButton(onClick = { showLinkDialog = true }) {
                    Icon(Icons.Rounded.Link, contentDescription = "Open link")
                }
            }
        }

        PullToRefreshBox(
            isRefreshing = refreshing,
            onRefresh = {
                loadCharts(isRefresh = true)
                loadHomeExtras()
            },
            modifier = Modifier.fillMaxSize()
        ) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 120.dp)
            ) {
                // Genre chips
                item {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(GENRES) { (key, label) ->
                            FilterChip(
                                selected = selectedGenre == key,
                                onClick = { selectedGenre = key },
                                label = { Text(label) }
                            )
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                }

                // Recently played carousel
                if (recentTracks.isNotEmpty()) {
                    item {
                        Text(
                            text = "Недавно играли",
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                        )
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            items(recentTracks.take(12)) { t ->
                                Column(
                                    modifier = Modifier
                                        .width(124.dp)
                                        .clip(RoundedCornerShape(16.dp))
                                        .clickable { onPlayTrack(t, recentTracks) }
                                ) {
                                    ArtworkBox(
                                        url = t.highResArtwork(),
                                        modifier = Modifier.size(124.dp),
                                        shape = RoundedCornerShape(16.dp)
                                    )
                                    Spacer(Modifier.height(6.dp))
                                    Text(
                                        text = t.title,
                                        style = MaterialTheme.typography.labelLarge,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = t.artist,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.height(16.dp))
                    }
                }

                // Suggested tracks ("Рекомендации для вас") — real songs besides charts!
                if (suggestedTracks.isNotEmpty()) {
                    item {
                        Text(
                            text = if (recentTracks.isNotEmpty()) "Похожее на то, что вы слушали" else "Рекомендации для вас",
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                        )
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            items(suggestedTracks.take(15)) { t ->
                                Column(
                                    modifier = Modifier
                                        .width(134.dp)
                                        .clip(RoundedCornerShape(16.dp))
                                        .clickable { onPlayTrack(t, suggestedTracks) }
                                ) {
                                    ArtworkBox(
                                        url = t.highResArtwork(),
                                        modifier = Modifier.size(134.dp),
                                        shape = RoundedCornerShape(16.dp)
                                    )
                                    Spacer(Modifier.height(6.dp))
                                    Text(
                                        text = t.title,
                                        style = MaterialTheme.typography.labelLarge,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = t.artist,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.height(14.dp))
                    }
                }

                // Personal following feed (`/stream`) when signed in
                if (streamTracks.isNotEmpty()) {
                    item {
                        Text(
                            text = "Новинки из ваших подписок",
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                        )
                    }
                    items(streamTracks.take(6)) { track ->
                        Box(modifier = Modifier.padding(horizontal = 8.dp)) {
                            TrackListItem(
                                track = track,
                                isCurrent = track.id == currentTrackId,
                                isLiked = track.id in likedIds,
                                onClick = { onPlayTrack(track, streamTracks) },
                                onToggleLike = { onToggleLike(track) },
                                onAddToQueue = { onAddToQueue(track) },
                                onAddToPlaylist = { onAddToPlaylist(track) },
                                onStartRadio = { onStartRadio(track) },
                                onOpenArtist = { onOpenArtist(track.artistId) },
                                onShare = { onShare(track) }
                            )
                        }
                    }
                    item { Spacer(Modifier.height(12.dp)) }
                }

                // Radio stations by mood/genre
                item {
                    Text(
                        text = "Радиостанции",
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                    )
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        items(RADIO_STATIONS) { (q, label) ->
                            Surface(
                                shape = RoundedCornerShape(18.dp),
                                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f),
                                modifier = Modifier
                                    .clip(RoundedCornerShape(18.dp))
                                    .clickable { startStation(q) }
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        Icons.Rounded.Radio,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer
                                    )
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                }

                // Curated SoundCloud mixed selections
                if (selections.isNotEmpty()) {
                    selections.take(3).forEach { (sectionTitle, pls) ->
                        item {
                            Text(
                                text = sectionTitle,
                                style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                            )
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = 16.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                items(pls) { p ->
                                    Column(
                                        modifier = Modifier
                                            .width(134.dp)
                                            .clip(RoundedCornerShape(16.dp))
                                            .clickable { openPlaylistItem(p) }
                                    ) {
                                        ArtworkBox(
                                            url = p.highResArtwork(),
                                            modifier = Modifier.size(134.dp),
                                            shape = RoundedCornerShape(16.dp)
                                        )
                                        Spacer(Modifier.height(6.dp))
                                        Text(
                                            text = p.title,
                                            style = MaterialTheme.typography.labelLarge,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = "${p.trackCount} тр. • ${p.artist}",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                            Spacer(Modifier.height(14.dp))
                        }
                    }
                } else if (stations.isNotEmpty()) {
                    item {
                        Text(
                            text = "Подборки и миксы",
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                        )
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            items(stations) { p ->
                                Column(
                                    modifier = Modifier
                                        .width(134.dp)
                                        .clip(RoundedCornerShape(16.dp))
                                        .clickable { openPlaylistItem(p) }
                                ) {
                                    ArtworkBox(
                                        url = p.highResArtwork(),
                                        modifier = Modifier.size(134.dp),
                                        shape = RoundedCornerShape(16.dp)
                                    )
                                    Spacer(Modifier.height(6.dp))
                                    Text(
                                        text = p.title,
                                        style = MaterialTheme.typography.labelLarge,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "${p.trackCount} тр. • ${p.artist}",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.height(14.dp))
                    }
                }

                item {
                    Text(
                        text = if (selectedGenre == "all-music") "В тренде SoundCloud" else "Топ жанра",
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                    )
                }

                when {
                    loading -> item {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(220.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            CircularProgressIndicator()
                        }
                    }
                    error != null -> item {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = error!!,
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodyLarge
                            )
                            Spacer(Modifier.height(10.dp))
                            TextButton(onClick = { loadCharts() }) {
                                Icon(Icons.Rounded.Refresh, null)
                                Spacer(Modifier.width(6.dp))
                                Text("Повторить")
                            }
                        }
                    }
                    else -> items(tracks) { track ->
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
                                onOpenArtist = { onOpenArtist(track.artistId) },
                                onShare = { onShare(track) }
                            )
                        }
                    }
                }
            }
        }
    }

    if (showLinkDialog) {
        AlertDialog(
            onDismissRequest = { showLinkDialog = false },
            title = { Text("Открыть ссылку SoundCloud") },
            text = {
                OutlinedTextField(
                    value = linkInput,
                    onValueChange = { linkInput = it },
                    placeholder = { Text("https://soundcloud.com/...") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val u = linkInput.trim()
                        if (u.isNotEmpty()) {
                            showLinkDialog = false
                            linkInput = ""
                            onResolveLink(u)
                        }
                    }
                ) { Text("Открыть") }
            },
            dismissButton = {
                TextButton(onClick = { showLinkDialog = false }) { Text("Отмена") }
            }
        )
    }
}
