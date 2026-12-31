package com.shadowwave.music.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Lyrics
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.shadowwave.music.data.Catalog
import com.shadowwave.music.data.MassiveMusicRepository
import com.shadowwave.music.data.MusicApiEngine
import com.shadowwave.music.data.MusicProvider
import com.shadowwave.music.data.RemoteMusicRepository
import com.shadowwave.music.data.Track
import com.shadowwave.music.data.YouTubeMusicRepository
import com.shadowwave.music.data.YouTubePlaylist
import com.shadowwave.music.domain.DownloadBlocker
import com.shadowwave.music.domain.RepeatMode
import com.shadowwave.music.download.DownloadQuality

// ---------------------------------------------------------------------------
// Shared helpers
// ---------------------------------------------------------------------------

@Composable
private fun SectionTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleLarge,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)
    )
}

@Composable
fun BlockerBanner(blocker: DownloadBlocker?) {
    if (blocker == null) return
    val message = when (blocker) {
        DownloadBlocker.NO_CONNECTION -> "Downloads paused: no connection"
        DownloadBlocker.CELLULAR_RESTRICTED -> "Downloads paused: cellular downloads are off"
        DownloadBlocker.WIFI_ONLY -> "Downloads waiting for Wi-Fi (Wi-Fi only is on)"
        DownloadBlocker.STORAGE_FULL -> "Downloads paused: not enough storage"
        DownloadBlocker.PAUSED -> "Downloads paused by you"
    }
    Box(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(ShadowColors.SurfaceRaised)
            .padding(12.dp)
    ) {
        Text(message, style = MaterialTheme.typography.bodySmall, color = ShadowColors.Gold)
    }
}

@Composable
fun StatusNoticeBanner(message: String?, onDismiss: () -> Unit) {
    if (message.isNullOrBlank()) return
    val isWarning = message.contains("no playable", ignoreCase = true) ||
        message.contains("could not", ignoreCase = true) ||
        message.contains("no audio preview", ignoreCase = true) ||
        message.contains("failed", ignoreCase = true)
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(ShadowColors.SurfaceRaised)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (isWarning) {
            Icon(
                Icons.Filled.Warning,
                contentDescription = "Warning",
                tint = ShadowColors.Gold,
                modifier = Modifier.size(18.dp)
            )
            Spacer(Modifier.width(8.dp))
        }
        Text(
            message,
            style = MaterialTheme.typography.bodySmall,
            color = if (isWarning) ShadowColors.Gold else ShadowColors.Emerald,
            modifier = Modifier.weight(1f)
        )
        TextButton(onClick = onDismiss) {
            Text("OK", color = ShadowColors.Gold)
        }
    }
}

@Composable
private fun TrackList(
    vm: AppViewModel,
    tracks: List<Track>,
    onMore: (Track) -> Unit
) {
    val snapshot by vm.playerSnapshot.collectAsState()
    val model by vm.model.collectAsState()
    val liked by vm.likedIds.collectAsState()
    LazyColumn(contentPadding = PaddingValues(bottom = 16.dp)) {
        itemsIndexed(tracks, key = { _, t -> t.id }) { index, track ->
            TrackRow(
                track = track,
                isCurrent = snapshot.currentTrackId == track.id,
                isPlaying = snapshot.isPlaying,
                downloadState = model.downloads.stateOf(track.id),
                downloadProgress = model.downloads.progress[track.id] ?: 0f,
                liked = track.id in liked,
                onClick = { vm.playTracks(tracks, index) },
                onToggleLike = { vm.toggleLike(track.id) },
                onMore = { onMore(track) }
            )
        }
    }
}

@Composable
fun AddToPlaylistDialog(vm: AppViewModel, track: Track, onDismiss: () -> Unit) {
    val playlists by vm.userPlaylists.collectAsState()
    val youtubeConnected by vm.youtubeConnected.collectAsState()
    val youtubePlaylists by vm.youtubePlaylists.collectAsState()
    var newTitle by remember { mutableStateOf("") }
    val context = LocalContext.current
    val ytMusicUrl = remember(track.id) { YouTubeMusicRepository.youtubeMusicVideoUrl(track) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Track options") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(track.title, style = MaterialTheme.typography.titleMedium)
                if (ytMusicUrl != null) {
                    Spacer(Modifier.height(8.dp))
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(ShadowColors.SurfaceRaised)
                            .clickable {
                                runCatching {
                                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(ytMusicUrl)))
                                }
                                onDismiss()
                            }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.OpenInNew,
                            contentDescription = null,
                            tint = ShadowColors.Gold,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(10.dp))
                        Text("Open in YouTube Music", color = ShadowColors.Gold)
                    }
                }
                if (ytMusicUrl != null && youtubeConnected && youtubePlaylists.isNotEmpty()) {
                    Spacer(Modifier.height(12.dp))
                    Text(
                        "Add to YouTube playlist",
                        style = MaterialTheme.typography.labelLarge,
                        color = ShadowColors.Gold
                    )
                    youtubePlaylists.take(6).forEach { ytPlaylist ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable {
                                    vm.addTrackToYouTubePlaylist(ytPlaylist.id, track)
                                    onDismiss()
                                }
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Filled.Add, contentDescription = null, tint = ShadowColors.Emerald)
                            Spacer(Modifier.width(10.dp))
                            Text(ytPlaylist.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                Text(
                    "ShadowWave playlists",
                    style = MaterialTheme.typography.labelLarge,
                    color = ShadowColors.Muted
                )
                if (playlists.isEmpty()) {
                    Text("No playlists yet. Create one below.", color = ShadowColors.Muted)
                }
                playlists.forEach { playlist ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable {
                                vm.addToPlaylist(playlist.id, track.id)
                                onDismiss()
                            }
                            .padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Filled.Add, contentDescription = null, tint = ShadowColors.Gold)
                        Spacer(Modifier.width(10.dp))
                        Text(playlist.title)
                    }
                }
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = newTitle,
                    onValueChange = { newTitle = it },
                    label = { Text("New playlist name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    if (newTitle.isNotBlank()) vm.createPlaylist(newTitle)
                    onDismiss()
                }
            ) { Text("Create") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

// ---------------------------------------------------------------------------
// Home
// ---------------------------------------------------------------------------

@Composable
fun HomeScreen(
    vm: AppViewModel,
    openPlaylist: (String) -> Unit,
    openDiscover: () -> Unit = {}
) {
    var moreTrack by remember { mutableStateOf<Track?>(null) }
    val model by vm.model.collectAsState()
    val allTracks by vm.allTracks.collectAsState()
    val imported by vm.importedTracks.collectAsState()
    val catalogSyncing by vm.catalogSyncing.collectAsState()
    val catalogError by vm.catalogError.collectAsState()
    val statusNotice by vm.statusNotice.collectAsState()
    val youtubeConnected by vm.youtubeConnected.collectAsState()
    val snapshot by vm.playerSnapshot.collectAsState()
    val liked by vm.likedIds.collectAsState()

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, top = 24.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    "ShadowWave",
                    style = MaterialTheme.typography.headlineMedium,
                    color = ShadowColors.Gold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Button(
                    onClick = openDiscover,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = ShadowColors.SurfaceRaised,
                        contentColor = ShadowColors.Gold
                    ),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                    modifier = Modifier.testTag("discover_import_button")
                ) {
                    Icon(
                        Icons.Filled.CloudDownload,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("Import", maxLines = 1, softWrap = false)
                }
            }
            Text(
                "Powered by YouTube Music & your personal library.",
                style = MaterialTheme.typography.bodyMedium,
                color = ShadowColors.Muted,
                modifier = Modifier.padding(start = 16.dp, bottom = 8.dp)
            )
            BlockerBanner(model.downloads.blocker)
            StatusNoticeBanner(statusNotice, onDismiss = { vm.clearStatusNotice() })
        }
        if (catalogSyncing && allTracks.isEmpty()) {
            item {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(vertical = 48.dp, horizontal = 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    CircularProgressIndicator(color = ShadowColors.Gold)
                    Spacer(Modifier.height(14.dp))
                    Text(
                        "Extracting songs and cover art from YouTube Music...",
                        style = MaterialTheme.typography.bodyMedium,
                        color = ShadowColors.Muted
                    )
                }
            }
        } else if (!catalogError.isNullOrBlank() && allTracks.isEmpty()) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = ShadowColors.SurfaceRaised),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 16.dp)
                ) {
                    Column(Modifier.padding(16.dp)) {
                        Text(
                            catalogError.orEmpty(),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = { vm.syncStarterCatalog(MusicProvider.YOUTUBE) },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = ShadowColors.Gold,
                                    contentColor = Color(0xFF1A1503)
                                )
                            ) { Text("Retry YouTube Music") }
                            TextButton(
                                onClick = { vm.syncStarterCatalog(MusicProvider.ITUNES) }
                            ) { Text("Browse iTunes", color = ShadowColors.Emerald) }
                        }
                    }
                }
            }
        } else if (allTracks.isEmpty()) {
            if (!youtubeConnected) {
                item { YouTubeConnectBanner(vm) }
                item {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 6.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        TextButton(onClick = openDiscover) {
                            Text("Or search iTunes / other sources", color = ShadowColors.Emerald)
                        }
                    }
                }
            } else {
                item {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .padding(vertical = 40.dp, horizontal = 24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            "No YouTube Music songs extracted yet.",
                            style = MaterialTheme.typography.titleMedium
                        )
                        Spacer(Modifier.height(8.dp))
                        Button(
                            onClick = { vm.syncStarterCatalog(MusicProvider.YOUTUBE) },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = ShadowColors.Gold,
                                contentColor = Color(0xFF1A1503)
                            )
                        ) { Text("Extract YouTube Music") }
                    }
                }
            }
        }
        if (imported.isNotEmpty()) {
            item {
                val featuredLabel = if (imported.any { it.source == MusicProvider.YOUTUBE.id }) {
                    "Featured from YouTube Music"
                } else {
                    "Imported songs"
                }
                SectionTitle("$featuredLabel (${imported.size})")
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    itemsIndexed(imported.take(12), key = { _, t -> "card-${t.id}" }) { index, track ->
                        Card(
                            onClick = { vm.playTracks(imported, index) },
                            colors = CardDefaults.cardColors(containerColor = ShadowColors.Surface),
                            modifier = Modifier.width(148.dp)
                        ) {
                            Column(Modifier.padding(10.dp)) {
                                Artwork(
                                    seed = track.artSeed,
                                    title = track.title,
                                    size = 128.dp,
                                    imageUrl = track.artworkUrl
                                )
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    track.title,
                                    style = MaterialTheme.typography.titleMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    track.artist,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = ShadowColors.Muted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        }
        if (Catalog.playlists.isNotEmpty()) {
            item {
                SectionTitle("Curated playlists")
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    items(Catalog.playlists, key = { it.id }) { playlist ->
                        Card(
                            onClick = { openPlaylist(playlist.id) },
                            colors = CardDefaults.cardColors(containerColor = ShadowColors.Surface),
                            modifier = Modifier.width(168.dp)
                        ) {
                            Column(Modifier.padding(12.dp)) {
                                Artwork(playlist.artSeed, playlist.title, 144.dp)
                                Spacer(Modifier.height(10.dp))
                                Text(
                                    playlist.title, style = MaterialTheme.typography.titleMedium,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    playlist.description, style = MaterialTheme.typography.bodySmall,
                                    color = ShadowColors.Muted, maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        }
        if (allTracks.isNotEmpty()) {
            item { SectionTitle("All songs (${allTracks.size})") }
            itemsIndexed(allTracks, key = { _, t -> t.id }) { index, track ->
                TrackRow(
                    track = track,
                    isCurrent = snapshot.currentTrackId == track.id,
                    isPlaying = snapshot.isPlaying,
                    downloadState = model.downloads.stateOf(track.id),
                    downloadProgress = model.downloads.progress[track.id] ?: 0f,
                    liked = track.id in liked,
                    onClick = { vm.playTracks(allTracks, index) },
                    onToggleLike = { vm.toggleLike(track.id) },
                    onMore = { moreTrack = track }
                )
            }
        }
    }
    moreTrack?.let { AddToPlaylistDialog(vm, it) { moreTrack = null } }
}

// ---------------------------------------------------------------------------
// Search
// ---------------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SearchScreen(vm: AppViewModel) {
    val provider by vm.searchProvider.collectAsState()
    val engine by vm.searchEngine.collectAsState()
    val query by vm.remoteQuery.collectAsState()
    val remoteResults by vm.remoteResults.collectAsState()
    val isSearching by vm.remoteSearching.collectAsState()
    val remoteError by vm.remoteError.collectAsState()
    val statusNotice by vm.statusNotice.collectAsState()
    val youtubeConnected by vm.youtubeConnected.collectAsState()
    val imported by vm.importedTracks.collectAsState()
    val importedIds = remember(imported) { imported.map { it.id }.toSet() }
    val allTracks by vm.allTracks.collectAsState()
    val snapshot by vm.playerSnapshot.collectAsState()
    val model by vm.model.collectAsState()
    val liked by vm.likedIds.collectAsState()
    var moreTrack by remember { mutableStateOf<Track?>(null) }

    val quickQueries = remember { listOf("lofi", "jazz", "acoustic", "pop", "bollywood") }
    val localMatches = remember(query, allTracks) {
        if (query.isBlank()) emptyList() else Catalog.search(query, imported)
    }

    LaunchedEffect(Unit) { vm.ensureInitialRemoteLoaded() }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
        item {
            SectionTitle("Discover & Import")
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(MusicProvider.entries) { item ->
                    FilterChip(
                        selected = provider == item,
                        onClick = { vm.selectProvider(item) },
                        label = { Text(item.label) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = ShadowColors.Gold.copy(alpha = 0.2f),
                            selectedLabelColor = ShadowColors.Gold
                        ),
                        modifier = Modifier.testTag("provider_chip_${item.id}")
                    )
                }
            }
            if (provider == MusicProvider.MUSIC_API) {
                Spacer(Modifier.height(6.dp))
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(MusicApiEngine.entries) { eng ->
                        FilterChip(
                            selected = engine == eng,
                            onClick = { vm.selectMusicApiEngine(eng) },
                            label = { Text(eng.label) },
                            modifier = Modifier.testTag("engine_chip_${eng.queryValue}")
                        )
                    }
                }
            }
            Text(
                provider.subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = ShadowColors.Muted,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
            )
            OutlinedTextField(
                value = query,
                onValueChange = { vm.setRemoteQuery(it) },
                placeholder = { Text("Search songs, artists, albums") },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                trailingIcon = {
                    IconButton(
                        onClick = { vm.searchRemote(query) },
                        modifier = Modifier.testTag("remote_search_button")
                    ) {
                        Icon(
                            Icons.Filled.Search,
                            contentDescription = "Run online search",
                            tint = ShadowColors.Gold
                        )
                    }
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { vm.searchRemote(query) }),
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .testTag("search_input")
            )
            Spacer(Modifier.height(8.dp))
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(quickQueries) { tag ->
                    SuggestionChip(
                        onClick = { vm.searchRemote(tag) },
                        label = { Text(tag.replaceFirstChar { it.uppercase() }) }
                    )
                }
            }
        }

        if (!statusNotice.isNullOrBlank()) {
            item {
                StatusNoticeBanner(statusNotice, onDismiss = { vm.clearStatusNotice() })
            }
        }

        if (provider == MusicProvider.YOUTUBE && !youtubeConnected) {
            item { YouTubeConnectBanner(vm) }
        } else if (provider == MusicProvider.MASSIVEMUSIC && !MassiveMusicRepository.hasCredentials()) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = ShadowColors.SurfaceRaised),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                ) {
                    Column(Modifier.padding(14.dp)) {
                        Text(
                            "Configure MassiveMusic credentials",
                            style = MaterialTheme.typography.titleMedium
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "Add MASSIVEMUSIC_CONSUMER_KEY, MASSIVEMUSIC_CONSUMER_SECRET, and optional MASSIVEMUSIC_COUNTRY (e.g. US) in the AI Studio Secrets panel, then rebuild the app.",
                            style = MaterialTheme.typography.bodySmall,
                            color = ShadowColors.Muted
                        )
                    }
                }
            }
        } else if (isSearching) {
            item {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .padding(32.dp),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(color = ShadowColors.Gold)
                }
            }
        } else if (!remoteError.isNullOrBlank()) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = ShadowColors.SurfaceRaised),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                ) {
                    Column(Modifier.padding(14.dp)) {
                        Text(
                            remoteError.orEmpty(),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(onClick = { vm.searchRemote(query) }) {
                                Text("Retry", color = ShadowColors.Gold)
                            }
                            if (provider != MusicProvider.ITUNES) {
                                TextButton(onClick = { vm.selectProvider(MusicProvider.ITUNES) }) {
                                    Text("Try iTunes", color = ShadowColors.Emerald)
                                }
                            }
                        }
                    }
                }
            }
        } else if (remoteResults.isNotEmpty()) {
            item {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        "${remoteResults.size} online songs",
                        style = MaterialTheme.typography.titleMedium
                    )
                    Button(
                        onClick = { vm.importAllResults() },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = ShadowColors.Gold,
                            contentColor = Color(0xFF1A1503)
                        ),
                        modifier = Modifier.testTag("import_all_button")
                    ) {
                        Icon(
                            Icons.Filled.CloudDownload,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("Import all", fontWeight = FontWeight.Bold)
                    }
                }
            }
            itemsIndexed(remoteResults, key = { _, t -> "remote-${t.id}" }) { index, track ->
                TrackRow(
                    track = track,
                    isCurrent = snapshot.currentTrackId == track.id,
                    isPlaying = snapshot.isPlaying,
                    downloadState = model.downloads.stateOf(track.id),
                    downloadProgress = model.downloads.progress[track.id] ?: 0f,
                    liked = track.id in liked,
                    onClick = { vm.playTracks(remoteResults, index) },
                    onToggleLike = { vm.toggleLike(track.id) },
                    onMore = { moreTrack = track },
                    showImportAction = true,
                    isImported = track.id in importedIds,
                    onImport = { vm.importTrack(track) }
                )
            }
        }

        if (localMatches.isNotEmpty()) {
            item { SectionTitle("In your library (${localMatches.size})") }
            itemsIndexed(localMatches, key = { _, t -> "local-${t.id}" }) { index, track ->
                TrackRow(
                    track = track,
                    isCurrent = snapshot.currentTrackId == track.id,
                    isPlaying = snapshot.isPlaying,
                    downloadState = model.downloads.stateOf(track.id),
                    downloadProgress = model.downloads.progress[track.id] ?: 0f,
                    liked = track.id in liked,
                    onClick = { vm.playTracks(localMatches, index) },
                    onToggleLike = { vm.toggleLike(track.id) },
                    onMore = { moreTrack = track }
                )
            }
        }
    }
    moreTrack?.let { AddToPlaylistDialog(vm, it) { moreTrack = null } }
}

// ---------------------------------------------------------------------------
// Library
// ---------------------------------------------------------------------------

@Composable
fun LibraryScreen(
    vm: AppViewModel,
    openPlaylist: (String) -> Unit,
    openUserPlaylist: (Long) -> Unit,
    openLiked: () -> Unit,
    openImported: () -> Unit = {},
    openYouTubePlaylist: (YouTubePlaylist) -> Unit = {}
) {
    val model by vm.model.collectAsState()
    val statusNotice by vm.statusNotice.collectAsState()
    val liked by vm.likedIds.collectAsState()
    val imported by vm.importedTracks.collectAsState()
    val userPlaylists by vm.userPlaylists.collectAsState()
    var showCreate by remember { mutableStateOf(false) }
    var newTitle by remember { mutableStateOf("") }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
        item { SectionTitle("Your Library") }
        item { BlockerBanner(model.downloads.blocker) }
        item { StatusNoticeBanner(statusNotice, onDismiss = { vm.clearStatusNotice() }) }
        item { YouTubeMusicLibrarySection(vm, onOpenPlaylist = openYouTubePlaylist) }
        item {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable { openLiked() }
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    Modifier
                        .size(56.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(ShadowColors.Emerald),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Filled.Favorite, contentDescription = null, tint = Color.White)
                }
                Spacer(Modifier.width(14.dp))
                Column {
                    Text("Liked Songs", style = MaterialTheme.typography.titleMedium)
                    Text("${liked.size} songs", color = ShadowColors.Muted,
                        style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        item {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable { openImported() }
                    .padding(horizontal = 16.dp, vertical = 10.dp)
                    .testTag("library_imported_row"),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val latestArt = imported.firstOrNull()?.artworkUrl
                if (!latestArt.isNullOrBlank()) {
                    Artwork(
                        seed = 409,
                        title = "Imported",
                        size = 56.dp,
                        imageUrl = latestArt
                    )
                } else {
                    Box(
                        Modifier
                            .size(56.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(ShadowColors.SurfaceRaised),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Filled.LibraryMusic,
                            contentDescription = null,
                            tint = ShadowColors.Gold
                        )
                    }
                }
                Spacer(Modifier.width(14.dp))
                Column {
                    Text("Imported Songs", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "${imported.size} songs from online APIs",
                        color = ShadowColors.Muted,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }
        item {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Your playlists", style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f))
                IconButton(onClick = { showCreate = true }) {
                    Icon(Icons.Filled.Add, contentDescription = "Create playlist",
                        tint = ShadowColors.Gold)
                }
            }
        }
        if (userPlaylists.isEmpty()) {
            item {
                Text(
                    "No playlists yet — tap + to create your first.",
                    color = ShadowColors.Muted,
                    modifier = Modifier.padding(horizontal = 16.dp)
                )
            }
        }
        items(userPlaylists, key = { it.id }) { playlist ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable { openUserPlaylist(playlist.id) }
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Artwork(playlist.id.toInt() * 31 + 7, playlist.title, 56.dp)
                Spacer(Modifier.width(14.dp))
                Text(playlist.title, style = MaterialTheme.typography.titleMedium)
            }
        }
        if (Catalog.playlists.isNotEmpty()) {
            item { SectionTitle("ShadowWave playlists") }
            items(Catalog.playlists, key = { it.id }) { playlist ->
                val downloaded = model.downloads.contextProgress(playlist.id)
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable { openPlaylist(playlist.id) }
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Artwork(playlist.artSeed, playlist.title, 56.dp)
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(playlist.title, style = MaterialTheme.typography.titleMedium)
                        Text(
                            "${playlist.trackIds.size} songs" +
                                if (downloaded > 0f) " • ${(downloaded * 100).toInt()}% downloaded" else "",
                            color = ShadowColors.Muted, style = MaterialTheme.typography.bodySmall
                        )
                    }
                    if (downloaded >= 1f) {
                        Icon(Icons.Filled.CheckCircle, contentDescription = "Downloaded",
                            tint = ShadowColors.Emerald)
                    }
                }
            }
        }
    }

    if (showCreate) {
        AlertDialog(
            onDismissRequest = { showCreate = false },
            title = { Text("Create playlist") },
            text = {
                OutlinedTextField(
                    value = newTitle, onValueChange = { newTitle = it },
                    label = { Text("Playlist name") }, singleLine = true
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    vm.createPlaylist(newTitle)
                    newTitle = ""
                    showCreate = false
                }) { Text("Create") }
            },
            dismissButton = {
                TextButton(onClick = { showCreate = false }) { Text("Cancel") }
            }
        )
    }
}

// ---------------------------------------------------------------------------
// Playlist detail (catalog, liked, and user playlists share this layout)
// ---------------------------------------------------------------------------

@Composable
fun PlaylistDetailScreen(
    vm: AppViewModel,
    contextId: String,
    title: String,
    description: String,
    artSeed: Int,
    tracks: List<Track>,
    onBack: () -> Unit,
    onRemoveTrack: ((Track) -> Unit)? = null
) {
    val model by vm.model.collectAsState()
    val statusNotice by vm.statusNotice.collectAsState()
    var moreTrack by remember { mutableStateOf<Track?>(null) }
    val isDownloadedContext = model.downloads.contexts.containsKey(contextId)
    val progress = model.downloads.contextProgress(contextId)

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.padding(start = 4.dp, top = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
            }
        }
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Artwork(
                seed = artSeed,
                title = title,
                size = 180.dp,
                imageUrl = tracks.firstOrNull { !it.artworkUrl.isNullOrBlank() }?.artworkUrl
            )
            Spacer(Modifier.height(14.dp))
            Text(title, style = MaterialTheme.typography.headlineMedium)
            if (description.isNotBlank()) {
                Text(description, color = ShadowColors.Muted,
                    style = MaterialTheme.typography.bodyMedium)
            }
            Text(
                "${tracks.size} songs",
                color = ShadowColors.Muted, style = MaterialTheme.typography.bodySmall
            )
        }
        BlockerBanner(model.downloads.blocker)
        StatusNoticeBanner(statusNotice, onDismiss = { vm.clearStatusNotice() })
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            // Download toggle: contexts, not files.
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    if (progress >= 1f) Icons.Filled.CheckCircle else Icons.Filled.Download,
                    contentDescription = null,
                    tint = if (progress >= 1f) ShadowColors.Emerald else ShadowColors.Muted
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    when {
                        progress >= 1f -> "Downloaded"
                        isDownloadedContext -> "Downloading ${(progress * 100).toInt()}%"
                        else -> "Download"
                    },
                    style = MaterialTheme.typography.bodyMedium
                )
                Spacer(Modifier.width(8.dp))
                Switch(
                    checked = isDownloadedContext,
                    onCheckedChange = { checked ->
                        if (checked) vm.downloadContext(contextId, tracks.map { it.id })
                        else vm.removeContext(contextId)
                    }
                )
            }
            Button(
                onClick = { if (tracks.isNotEmpty()) vm.playTracks(tracks, 0) },
                colors = ButtonDefaults.buttonColors(containerColor = ShadowColors.Gold),
                enabled = tracks.isNotEmpty()
            ) {
                Icon(Icons.Filled.PlayArrow, contentDescription = null)
                Spacer(Modifier.width(4.dp))
                Text("Play", fontWeight = FontWeight.Bold)
            }
        }
        if (isDownloadedContext && progress in 0f..0.999f) {
            LinearProgressIndicator(
                progress = { progress },
                color = ShadowColors.Gold,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
            )
        }
        if (tracks.isEmpty()) {
            Text(
                "Nothing here yet.",
                color = ShadowColors.Muted,
                modifier = Modifier.padding(16.dp)
            )
        } else if (onRemoveTrack != null) {
            // User playlist: rows get a remove action via the more dialog path.
            TrackList(vm, tracks) { track -> onRemoveTrack(track) }
        } else {
            TrackList(vm, tracks) { moreTrack = it }
        }
    }
    moreTrack?.let { AddToPlaylistDialog(vm, it) { moreTrack = null } }
}

// ---------------------------------------------------------------------------
// Now Playing
// ---------------------------------------------------------------------------

@Composable
fun NowPlayingScreen(vm: AppViewModel, onBack: () -> Unit) {
    val snapshot by vm.playerSnapshot.collectAsState()
    val model by vm.model.collectAsState()
    val liked by vm.likedIds.collectAsState()
    val lyricsLoading by vm.lyricsLoading.collectAsState()
    val lyricsText by vm.lyricsText.collectAsState()
    val lyricsError by vm.lyricsError.collectAsState()
    val statusNotice by vm.statusNotice.collectAsState()
    var showLyrics by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val track = snapshot.currentTrackId?.let { Catalog.track(it) }
    val ytMusicUrl = remember(track?.id) { track?.let { YouTubeMusicRepository.youtubeMusicVideoUrl(it) } }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 8.dp)
    ) {
        Row {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
            }
        }
        if (track == null) {
            Box(Modifier.fillMaxWidth().padding(vertical = 120.dp), contentAlignment = Alignment.Center) {
                Text("Nothing playing yet.", color = ShadowColors.Muted)
            }
            return@Column
        }
        Spacer(Modifier.height(12.dp))
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Artwork(
                seed = track.artSeed,
                title = track.title,
                size = 280.dp,
                imageUrl = track.artworkUrl
            )
        }
        Spacer(Modifier.height(20.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(track.title, style = MaterialTheme.typography.headlineMedium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(track.artist, color = ShadowColors.Muted,
                    style = MaterialTheme.typography.bodyMedium)
                if (track.source == MusicProvider.MASSIVEMUSIC.id) {
                    Text(
                        "MassiveMusic (7digital) stream",
                        color = ShadowColors.Emerald,
                        style = MaterialTheme.typography.labelSmall
                    )
                } else if (track.source == MusicProvider.ITUNES.id ||
                    track.source == MusicProvider.YOUTUBE.id
                ) {
                    Text(
                        "30s preview audio",
                        color = ShadowColors.Gold,
                        style = MaterialTheme.typography.labelSmall
                    )
                }
            }
            DownloadBadge(
                model.downloads.stateOf(track.id),
                model.downloads.progress[track.id] ?: 0f
            )
            IconButton(onClick = { vm.toggleLike(track.id) }) {
                Icon(
                    Icons.Filled.Favorite, contentDescription = "Like",
                    tint = if (track.id in liked) ShadowColors.Gold else ShadowColors.Muted
                )
            }
        }
        if (!statusNotice.isNullOrBlank()) {
            Spacer(Modifier.height(8.dp))
            StatusNoticeBanner(statusNotice, onDismiss = { vm.clearStatusNotice() })
        }
        if (!snapshot.lastError.isNullOrBlank()) {
            Spacer(Modifier.height(8.dp))
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(ShadowColors.SurfaceRaised)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    Icons.Filled.Warning,
                    contentDescription = "Playback error",
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    snapshot.lastError.orEmpty(),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = { vm.clearPlaybackError() }) {
                    Text("OK", color = ShadowColors.Gold)
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        val duration = snapshot.durationMs.coerceAtLeast(1L)
        Slider(
            value = (snapshot.positionMs.toFloat() / duration).coerceIn(0f, 1f),
            onValueChange = { vm.seekTo((it * duration).toLong()) },
            colors = SliderDefaults.colors(
                thumbColor = ShadowColors.Gold,
                activeTrackColor = ShadowColors.Gold
            )
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(formatMs(snapshot.positionMs), style = MaterialTheme.typography.bodySmall,
                color = ShadowColors.Muted)
            Text(formatMs(snapshot.durationMs), style = MaterialTheme.typography.bodySmall,
                color = ShadowColors.Muted)
        }
        Spacer(Modifier.height(12.dp))
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = { vm.toggleShuffle() }) {
                Icon(
                    Icons.Filled.Shuffle, contentDescription = "Shuffle",
                    tint = if (snapshot.shuffle) ShadowColors.Gold else ShadowColors.Muted
                )
            }
            IconButton(onClick = { vm.previous() }) {
                Icon(Icons.Filled.SkipPrevious, contentDescription = "Previous",
                    modifier = Modifier.size(36.dp))
            }
            Box(
                Modifier
                    .size(72.dp)
                    .clip(RoundedCornerShape(36.dp))
                    .background(ShadowColors.Gold)
                    .clickable { vm.togglePlayPause() },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    if (snapshot.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                    contentDescription = if (snapshot.isPlaying) "Pause" else "Play",
                    tint = Color(0xFF1A1503),
                    modifier = Modifier.size(40.dp)
                )
            }
            IconButton(onClick = { vm.next() }) {
                Icon(Icons.Filled.SkipNext, contentDescription = "Next",
                    modifier = Modifier.size(36.dp))
            }
            IconButton(onClick = { vm.cycleRepeat() }) {
                Icon(
                    if (snapshot.repeat == RepeatMode.ONE) Icons.Filled.RepeatOne
                    else Icons.Filled.Repeat,
                    contentDescription = "Repeat",
                    tint = if (snapshot.repeat != RepeatMode.OFF) ShadowColors.Gold
                    else ShadowColors.Muted
                )
            }
        }
        Spacer(Modifier.height(20.dp))
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally)
        ) {
            Button(
                onClick = {
                    showLyrics = true
                    vm.loadLyricsFor(track)
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = ShadowColors.SurfaceRaised,
                    contentColor = ShadowColors.Gold
                ),
                modifier = Modifier.testTag("lyrics_button")
            ) {
                Icon(Icons.Filled.Lyrics, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Lyrics", maxLines = 1, softWrap = false)
            }
            if (ytMusicUrl != null) {
                Button(
                    onClick = {
                        runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(ytMusicUrl)))
                        }
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = ShadowColors.Emerald,
                        contentColor = Color.White
                    ),
                    modifier = Modifier.testTag("open_in_ytmusic_button")
                ) {
                    Icon(
                        Icons.AutoMirrored.Filled.OpenInNew,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("Open YT Music", maxLines = 1, softWrap = false)
                }
            }
        }
    }

    if (showLyrics && track != null) {
        AlertDialog(
            onDismissRequest = {
                showLyrics = false
                vm.clearLyrics()
            },
            title = { Text("${track.title} — Lyrics") },
            text = {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(320.dp)
                ) {
                    when {
                        lyricsLoading -> Box(
                            Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center
                        ) { CircularProgressIndicator(color = ShadowColors.Gold) }
                        !lyricsText.isNullOrBlank() -> Column(
                            Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState())
                        ) {
                            Text(
                                lyricsText.orEmpty(),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                        else -> Text(
                            lyricsError ?: "No lyrics found.",
                            color = ShadowColors.Muted
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    showLyrics = false
                    vm.clearLyrics()
                }) { Text("Close", color = ShadowColors.Gold) }
            }
        )
    }
}

// ---------------------------------------------------------------------------
// Settings
// ---------------------------------------------------------------------------

@Composable
fun SettingsScreen(vm: AppViewModel) {
    val settings by vm.settings.collectAsState()
    val model by vm.model.collectAsState()
    val downloadedBytes by vm.downloadedBytes.collectAsState()
    var usage by remember { mutableStateOf(vm.storageUsage()) }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item { SectionTitle("Settings") }
        item { BlockerBanner(model.downloads.blocker) }

        item { SectionTitle("Download quality") }
        items(DownloadQuality.entries.toList()) { quality ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable { vm.updateSettings(settings.copy(quality = quality)) }
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(quality.label, Modifier.weight(1f))
                if (settings.quality == quality) {
                    Icon(Icons.Filled.CheckCircle, contentDescription = "Selected",
                        tint = ShadowColors.Gold)
                }
            }
        }
        item {
            Text(
                "Quality is stored as an engine input and applied to new downloads.",
                color = ShadowColors.Muted, style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 16.dp)
            )
        }

        item { SectionTitle("Downloads") }
        item {
            SettingsSwitch(
                title = "Download over Wi-Fi only",
                subtitle = "Wait for an unmetered connection",
                checked = settings.wifiOnly
            ) { vm.updateSettings(settings.copy(wifiOnly = it)) }
        }
        item {
            SettingsSwitch(
                title = "Allow cellular downloads",
                subtitle = "Used when Wi-Fi only is off",
                checked = settings.allowCellular
            ) { vm.updateSettings(settings.copy(allowCellular = it)) }
        }
        item {
            SettingsSwitch(
                title = "Pause all downloads",
                subtitle = "Blocker state machine will report PAUSED",
                checked = model.downloads.paused
            ) { vm.toggleDownloadsPaused() }
        }

        item { SectionTitle("Offline lease") }
        items(listOf(7, 14, 30, 90)) { days ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable { vm.updateSettings(settings.copy(leaseDays = days)) }
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("$days days", Modifier.weight(1f))
                if (settings.leaseDays == days) {
                    Icon(Icons.Filled.CheckCircle, contentDescription = "Selected",
                        tint = ShadowColors.Gold)
                }
            }
        }
        item {
            Text(
                "Downloads stay playable for this long without revalidation; " +
                    "expiry removes playability, not files.",
                color = ShadowColors.Muted, style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 16.dp)
            )
        }

        item { SectionTitle("Storage") }
        item {
            Column(Modifier.padding(horizontal = 16.dp)) {
                Text("Offline realm (locked): ${formatBytes(usage.first)}")
                Text("Downloaded tracks indexed: ${formatBytes(downloadedBytes)}")
                Text("Streaming cache (prunable): ${formatBytes(usage.second)}")
                Spacer(Modifier.height(12.dp))
                Button(
                    onClick = {
                        vm.clearStreamingCache()
                        usage = vm.storageUsage()
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = ShadowColors.SurfaceRaised,
                        contentColor = ShadowColors.Ivory
                    )
                ) {
                    Icon(Icons.Filled.Delete, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("Clear streaming cache")
                }
            }
        }
    }
}

@Composable
private fun SettingsSwitch(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(subtitle, color = ShadowColors.Muted,
                style = MaterialTheme.typography.bodySmall)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

// ---------------------------------------------------------------------------
// Mini player
// ---------------------------------------------------------------------------

@Composable
fun MiniPlayer(vm: AppViewModel, onOpen: () -> Unit) {
    val snapshot by vm.playerSnapshot.collectAsState()
    val track = snapshot.currentTrackId?.let { Catalog.track(it) } ?: return
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(ShadowColors.SurfaceRaised)
            .clickable { onOpen() }
    ) {
        Row(
            Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Artwork(
                seed = track.artSeed,
                title = track.title,
                size = 44.dp,
                imageUrl = track.artworkUrl
            )
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(track.title, style = MaterialTheme.typography.titleMedium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(track.artist, style = MaterialTheme.typography.bodySmall,
                    color = ShadowColors.Muted, maxLines = 1,
                    overflow = TextOverflow.Ellipsis)
            }
            IconButton(onClick = { vm.togglePlayPause() }) {
                Icon(
                    if (snapshot.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                    contentDescription = if (snapshot.isPlaying) "Pause" else "Play",
                    tint = ShadowColors.Gold
                )
            }
            IconButton(onClick = { vm.next() }) {
                Icon(Icons.Filled.SkipNext, contentDescription = "Next")
            }
        }
        val duration = snapshot.durationMs.coerceAtLeast(1L)
        LinearProgressIndicator(
            progress = { (snapshot.positionMs.toFloat() / duration).coerceIn(0f, 1f) },
            color = ShadowColors.Gold,
            trackColor = Color.Transparent,
            modifier = Modifier.fillMaxWidth()
        )
    }
}
