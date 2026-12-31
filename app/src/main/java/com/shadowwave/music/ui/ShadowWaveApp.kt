package com.shadowwave.music.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.shadowwave.music.data.Catalog

private data class Tab(val route: String, val label: String, val icon: ImageVector)

private val tabs = listOf(
    Tab("home", "Home", Icons.Filled.Home),
    Tab("search", "Search", Icons.Filled.Search),
    Tab("library", "Library", Icons.Filled.LibraryMusic),
    Tab("settings", "Settings", Icons.Filled.Settings)
)

/**
 * Single-activity hub: bottom navigation + mini-player above it, full-screen
 * Now Playing and playlist details pushed on top.
 */
@Composable
fun ShadowWaveApp(vm: AppViewModel) {
    val navController = rememberNavController()
    val backStack by navController.currentBackStackEntryAsState()
    val currentRoute = backStack?.destination?.route
    val showChrome = currentRoute in tabs.map { it.route }

    Scaffold(
        bottomBar = {
            if (showChrome) {
                Column {
                    MiniPlayer(vm) { navController.navigate("nowplaying") }
                    NavigationBar {
                        val destination = backStack?.destination
                        tabs.forEach { tab ->
                            NavigationBarItem(
                                selected = destination?.hierarchy?.any { it.route == tab.route } == true,
                                onClick = {
                                    navController.navigate(tab.route) {
                                        popUpTo(navController.graph.findStartDestination().id) {
                                            saveState = true
                                        }
                                        launchSingleTop = true
                                        restoreState = true
                                    }
                                },
                                icon = { Icon(tab.icon, contentDescription = tab.label) },
                                label = { Text(tab.label) }
                            )
                        }
                    }
                }
            }
        }
    ) { padding ->
        NavHost(
            navController = navController,
            startDestination = "home",
            modifier = Modifier.padding(padding)
        ) {
            composable("home") {
                HomeScreen(
                    vm = vm,
                    openPlaylist = { id -> navController.navigate("playlist/$id") },
                    openDiscover = {
                        navController.navigate("search") {
                            popUpTo(navController.graph.findStartDestination().id) {
                                saveState = true
                            }
                            launchSingleTop = true
                            restoreState = true
                        }
                    }
                )
            }
            composable("search") { SearchScreen(vm) }
            composable("library") {
                LibraryScreen(
                    vm,
                    openPlaylist = { id -> navController.navigate("playlist/$id") },
                    openUserPlaylist = { id -> navController.navigate("userplaylist/$id") },
                    openLiked = { navController.navigate("liked") },
                    openImported = { navController.navigate("imported") },
                    openYouTubePlaylist = { ytPl -> navController.navigate("ytplaylist/${ytPl.id}") }
                )
            }
            composable("settings") { SettingsScreen(vm) }
            composable("nowplaying") {
                NowPlayingScreen(vm) { navController.popBackStack() }
            }
            composable(
                "playlist/{id}",
                arguments = listOf(navArgument("id") { type = NavType.StringType })
            ) { entry ->
                val id = entry.arguments?.getString("id").orEmpty()
                val playlist = Catalog.playlist(id)
                if (playlist != null) {
                    PlaylistDetailScreen(
                        vm = vm,
                        contextId = playlist.id,
                        title = playlist.title,
                        description = playlist.description,
                        artSeed = playlist.artSeed,
                        tracks = playlist.trackIds.mapNotNull { Catalog.track(it) },
                        onBack = { navController.popBackStack() }
                    )
                }
            }
            composable("liked") {
                val liked by vm.likedIds.collectAsState()
                PlaylistDetailScreen(
                    vm = vm,
                    contextId = "liked",
                    title = "Liked Songs",
                    description = "Your favourites, kept in gold.",
                    artSeed = 301,
                    tracks = liked.mapNotNull { Catalog.track(it) },
                    onBack = { navController.popBackStack() }
                )
            }
            composable("imported") {
                val imported by vm.importedTracks.collectAsState()
                PlaylistDetailScreen(
                    vm = vm,
                    contextId = "imported",
                    title = "Imported Songs",
                    description = "Songs extracted from YouTube Music and online APIs.",
                    artSeed = 409,
                    tracks = imported,
                    onBack = { navController.popBackStack() },
                    onRemoveTrack = { track -> vm.removeImportedTrack(track.id) }
                )
            }
            composable(
                "ytplaylist/{id}",
                arguments = listOf(navArgument("id") { type = NavType.StringType })
            ) { entry ->
                val id = entry.arguments?.getString("id").orEmpty()
                val ytPlaylists by vm.youtubePlaylists.collectAsState()
                val tracks by vm.ytPlaylistTracks.collectAsState()
                val loading by vm.ytPlaylistLoading.collectAsState()
                val playlist = ytPlaylists.firstOrNull { it.id == id }
                LaunchedEffect(id) {
                    if (id.isNotBlank()) vm.loadYouTubePlaylistTracks(id)
                }
                PlaylistDetailScreen(
                    vm = vm,
                    contextId = "yt-$id",
                    title = playlist?.title ?: "YouTube Playlist",
                    description = when {
                        loading -> "Extracting songs from YouTube Music..."
                        !playlist?.description.isNullOrBlank() -> playlist?.description.orEmpty()
                        else -> "Extracted from your YouTube Music playlist"
                    },
                    artSeed = id.hashCode() and 0x7FFFFFFF,
                    tracks = tracks,
                    onBack = { navController.popBackStack() }
                )
            }
            composable(
                "userplaylist/{id}",
                arguments = listOf(navArgument("id") { type = NavType.LongType })
            ) { entry ->
                val id = entry.arguments?.getLong("id") ?: 0L
                val playlists by vm.userPlaylists.collectAsState()
                val playlist = playlists.firstOrNull { it.id == id }
                val trackIds by remember(id) { vm.playlistTracks(id) }
                    .collectAsState(initial = emptyList())
                PlaylistDetailScreen(
                    vm = vm,
                    contextId = "user-$id",
                    title = playlist?.title ?: "Playlist",
                    description = "Your playlist",
                    artSeed = (id * 31 + 7).toInt(),
                    tracks = trackIds.mapNotNull { Catalog.track(it) },
                    onBack = { navController.popBackStack() },
                    onRemoveTrack = { track -> vm.removeFromPlaylist(id, track.id) }
                )
            }
        }
    }
}
