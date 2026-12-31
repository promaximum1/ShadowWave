package com.shadowwave.music.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.PlaylistAdd
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.Scope
import com.shadowwave.music.data.YouTubeMusicRepository

/**
 * Triggers Google Play Services AuthorizationClient for the official YouTube OAuth scope.
 * Returns a lambda that launches the OAuth consent flow when needed or delivers the token directly.
 */
@Composable
fun rememberYouTubeConnectLauncher(
    onAuthorized: (String) -> Unit,
    onError: (String) -> Unit
): () -> Unit {
    val context = LocalContext.current
    val consentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        if (result.resultCode != Activity.RESULT_OK || result.data == null) {
            onError("YouTube sign-in was cancelled.")
            return@rememberLauncherForActivityResult
        }
        try {
            val authResult = Identity.getAuthorizationClient(context)
                .getAuthorizationResultFromIntent(result.data)
            val token = authResult.accessToken
            if (token.isNullOrBlank()) {
                onError("Google did not return a YouTube access token. Please try again.")
            } else {
                onAuthorized(token)
            }
        } catch (e: ApiException) {
            onError("YouTube authorization failed (code ${e.statusCode}): ${e.localizedMessage ?: "error"}.")
        } catch (e: Exception) {
            onError("YouTube authorization failed: ${e.localizedMessage ?: "unknown error"}.")
        }
    }

    return remember(context, consentLauncher) {
        {
            val request = AuthorizationRequest.builder()
                .setRequestedScopes(listOf(Scope(YouTubeMusicRepository.YOUTUBE_SCOPE)))
                .build()
            Identity.getAuthorizationClient(context)
                .authorize(request)
                .addOnSuccessListener { authResult ->
                    val pendingIntent = authResult.pendingIntent
                    if (authResult.hasResolution() && pendingIntent != null) {
                        runCatching {
                            consentLauncher.launch(
                                IntentSenderRequest.Builder(pendingIntent.intentSender).build()
                            )
                        }.onFailure { err ->
                            onError("Could not open Google consent screen: ${err.localizedMessage ?: "error"}.")
                        }
                    } else {
                        val token = authResult.accessToken
                        if (token.isNullOrBlank()) {
                            onError("Google did not return a YouTube access token.")
                        } else {
                            onAuthorized(token)
                        }
                    }
                }
                .addOnFailureListener { err ->
                    val msg = if (err is ApiException) {
                        "Google OAuth unavailable (code ${err.statusCode}). Make sure Google Play Services is available and an Android OAuth client is configured for this package."
                    } else {
                        "Could not start YouTube authorization: ${err.localizedMessage ?: "unknown error"}."
                    }
                    onError(msg)
                }
        }
    }
}

@Composable
fun YouTubeConnectBanner(vm: AppViewModel) {
    val error by vm.youtubeError.collectAsState()
    val connect = rememberYouTubeConnectLauncher(
        onAuthorized = { vm.onYouTubeAuthorized(it) },
        onError = { vm.onYouTubeAuthError(it) }
    )
    Card(
        colors = CardDefaults.cardColors(containerColor = ShadowColors.SurfaceRaised),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
    ) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Filled.VideoLibrary,
                    contentDescription = null,
                    tint = ShadowColors.Gold
                )
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        "Connect YouTube Music",
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        "Authorize with Google OAuth to search songs, create playlists, and add tracks by video ID.",
                        style = MaterialTheme.typography.bodySmall,
                        color = ShadowColors.Muted
                    )
                }
            }
            if (!error.isNullOrBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    error.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
            Spacer(Modifier.height(10.dp))
            Button(
                onClick = connect,
                colors = ButtonDefaults.buttonColors(
                    containerColor = ShadowColors.Gold,
                    contentColor = Color(0xFF1A1503)
                ),
                modifier = Modifier.testTag("youtube_connect_button")
            ) {
                Text("Connect YouTube", fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
fun YouTubeMusicLibrarySection(
    vm: AppViewModel,
    onOpenPlaylist: (com.shadowwave.music.data.YouTubePlaylist) -> Unit = {}
) {
    val connected by vm.youtubeConnected.collectAsState()
    val playlists by vm.youtubePlaylists.collectAsState()
    val busy by vm.youtubeBusy.collectAsState()
    val error by vm.youtubeError.collectAsState()
    val context = LocalContext.current
    var showCreatePlaylist by remember { mutableStateOf(false) }
    var showQuickWorkflow by remember { mutableStateOf(false) }

    if (!connected) {
        YouTubeConnectBanner(vm)
        return
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = ShadowColors.SurfaceRaised),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
    ) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Filled.VideoLibrary,
                    contentDescription = null,
                    tint = ShadowColors.Emerald
                )
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text("YouTube Music", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Connected • ${playlists.size} playlists",
                        style = MaterialTheme.typography.bodySmall,
                        color = ShadowColors.Emerald
                    )
                }
                if (busy) {
                    CircularProgressIndicator(
                        color = ShadowColors.Gold,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(20.dp)
                    )
                } else {
                    IconButton(
                        onClick = { vm.refreshYouTubePlaylists() },
                        modifier = Modifier.testTag("youtube_refresh_button")
                    ) {
                        Icon(
                            Icons.Filled.Refresh,
                            contentDescription = "Refresh YouTube playlists",
                            tint = ShadowColors.Gold
                        )
                    }
                }
                IconButton(
                    onClick = { vm.disconnectYouTube() },
                    modifier = Modifier.testTag("youtube_disconnect_button")
                ) {
                    Icon(
                        Icons.Filled.LinkOff,
                        contentDescription = "Disconnect YouTube",
                        tint = ShadowColors.Muted
                    )
                }
            }

            if (!error.isNullOrBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    error.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }

            Spacer(Modifier.height(10.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = { showQuickWorkflow = true },
                    enabled = !busy,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = ShadowColors.Gold,
                        contentColor = Color(0xFF1A1503)
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("youtube_quick_create_button")
                ) {
                    Icon(Icons.Filled.PlaylistAdd, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Create + Add", maxLines = 1, softWrap = false)
                }
                OutlinedButton(
                    onClick = { showCreatePlaylist = true },
                    enabled = !busy,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("youtube_new_playlist_button")
                ) {
                    Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("New playlist", maxLines = 1, softWrap = false)
                }
            }

            if (playlists.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                playlists.take(12).forEach { playlist ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable { onOpenPlaylist(playlist) }
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Artwork(
                            seed = playlist.id.hashCode() and 0x7FFFFFFF,
                            title = playlist.title,
                            size = 40.dp,
                            imageUrl = playlist.thumbnailUrl
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                playlist.title,
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                "${playlist.itemCount} songs • Tap to extract into app",
                                style = MaterialTheme.typography.bodySmall,
                                color = ShadowColors.Muted
                            )
                        }
                        IconButton(onClick = { openYouTubePlaylist(context, playlist.id) }) {
                            Icon(
                                Icons.AutoMirrored.Filled.OpenInNew,
                                contentDescription = "Open in YouTube Music",
                                tint = ShadowColors.Muted,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
        }
    }

    if (showCreatePlaylist) {
        CreateYouTubePlaylistDialog(
            onDismiss = { showCreatePlaylist = false },
            onCreate = { title, desc ->
                vm.createYouTubePlaylist(title, desc)
                showCreatePlaylist = false
            }
        )
    }

    if (showQuickWorkflow) {
        YouTubeQuickWorkflowDialog(
            onDismiss = { showQuickWorkflow = false },
            onRun = { title, desc, query ->
                vm.runYouTubeQuickWorkflow(title, desc, query)
                showQuickWorkflow = false
            }
        )
    }
}

@Composable
private fun CreateYouTubePlaylistDialog(
    onDismiss: () -> Unit,
    onCreate: (title: String, description: String) -> Unit
) {
    var title by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New YouTube playlist") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("Playlist title") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = description,
                    onValueChange = { description = it },
                    label = { Text("Description") },
                    maxLines = 3,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { if (title.isNotBlank()) onCreate(title, description) },
                enabled = title.isNotBlank()
            ) { Text("Create", color = ShadowColors.Gold) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
private fun YouTubeQuickWorkflowDialog(
    onDismiss: () -> Unit,
    onRun: (title: String, description: String, searchQuery: String) -> Unit
) {
    var title by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }
    var query by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Create playlist & add song") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Searches YouTube Music, creates the playlist, and adds the top matching video ID.",
                    style = MaterialTheme.typography.bodySmall,
                    color = ShadowColors.Muted
                )
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("Playlist title") },
                    placeholder = { Text("e.g. Road Trip") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("yt_workflow_title_input")
                )
                OutlinedTextField(
                    value = description,
                    onValueChange = { description = it },
                    label = { Text("Description") },
                    placeholder = { Text("Optional description") },
                    maxLines = 2,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("yt_workflow_desc_input")
                )
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text("Song to search & add") },
                    placeholder = { Text("Artist and song name") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("yt_workflow_query_input")
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    if (title.isNotBlank() && query.isNotBlank()) {
                        onRun(title, description, query)
                    }
                },
                enabled = title.isNotBlank() && query.isNotBlank(),
                modifier = Modifier.testTag("yt_workflow_run_button")
            ) { Text("Run", color = ShadowColors.Gold) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

private fun openYouTubePlaylist(context: Context, playlistId: String) {
    val url = YouTubeMusicRepository.youtubeMusicPlaylistUrl(playlistId) ?: return
    runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    }
}
