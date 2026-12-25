package com.shadowwave.music.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddCircleOutline
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.compose.SubcomposeAsyncImage
import coil.request.ImageRequest
import com.shadowwave.music.R
import com.shadowwave.music.data.Track
import com.shadowwave.music.domain.DownloadState
import kotlin.math.abs

private val coverDrawables = listOf(
    R.drawable.img_cover_evening_1798057729513,
    R.drawable.img_cover_highway_1798057732415,
    R.drawable.img_cover_focus_1798057731613,
    R.drawable.img_cover_river_1798057730274,
    R.drawable.img_cover_bloom_1798057733270
)

private fun fallbackCoverRes(seed: Int, title: String): Int {
    val t = title.lowercase()
    return when {
        "highway" in t || "coast" in t || "atlas" in t || "paper" in t || "platform" in t ->
            R.drawable.img_cover_highway_1798057732415
        "focus" in t || "circuit" in t || "voltage" in t || "analog" in t || "rewind" in t || "radio" in t ->
            R.drawable.img_cover_focus_1798057731613
        "river" in t || "monsoon" in t || "saffron" in t || "harbour" in t || "train" in t ->
            R.drawable.img_cover_river_1798057730274
        "bloom" in t || "rose" in t || "thorn" in t || "obsidian" in t || "ivory" in t || "porcelain" in t ->
            R.drawable.img_cover_bloom_1798057733270
        "evening" in t || "midnight" in t || "golden" in t || "charcoal" in t || "granite" in t ->
            R.drawable.img_cover_evening_1798057729513
        else -> coverDrawables[abs(seed) % coverDrawables.size]
    }
}

/**
 * Song/playlist artwork: loads remote HTTPS thumbnail via Coil when [imageUrl]
 * is provided, falling back to ShadowWave's curated album cover photography.
 */
@Composable
fun Artwork(
    seed: Int,
    title: String,
    size: Dp,
    modifier: Modifier = Modifier,
    imageUrl: String? = null
) {
    val fallbackRes = fallbackCoverRes(seed, title)
    val fallback: @Composable () -> Unit = {
        Image(
            painter = painterResource(id = fallbackRes),
            contentDescription = "$title artwork",
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize()
        )
    }

    Box(
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(8.dp))
            .background(ShadowColors.SurfaceRaised),
        contentAlignment = Alignment.Center
    ) {
        if (!imageUrl.isNullOrBlank()) {
            SubcomposeAsyncImage(
                model = ImageRequest.Builder(LocalContext.current)
                    .data(imageUrl)
                    .crossfade(true)
                    .build(),
                contentDescription = "$title artwork",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
                loading = { fallback() },
                error = { fallback() }
            )
        } else {
            fallback()
        }
    }
}

@Composable
fun DownloadBadge(state: DownloadState, progress: Float) {
    when (state) {
        DownloadState.DOWNLOADED -> Icon(
            Icons.Filled.CheckCircle, contentDescription = "Downloaded",
            tint = ShadowColors.Emerald, modifier = Modifier.size(18.dp)
        )
        DownloadState.DOWNLOADING, DownloadState.QUEUED -> CircularProgressIndicator(
            progress = { if (progress > 0f) progress else 0.05f },
            color = ShadowColors.Gold,
            strokeWidth = 2.dp,
            modifier = Modifier.size(18.dp)
        )
        DownloadState.EXPIRED -> Text(
            "Lease expired", style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.error
        )
        DownloadState.FAILED -> Text(
            "Failed", style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.error
        )
        else -> Icon(
            Icons.Filled.Download, contentDescription = "Not downloaded",
            tint = ShadowColors.Muted, modifier = Modifier.size(18.dp)
        )
    }
}

@Composable
fun TrackRow(
    track: Track,
    isCurrent: Boolean,
    isPlaying: Boolean,
    downloadState: DownloadState,
    downloadProgress: Float,
    liked: Boolean,
    onClick: () -> Unit,
    onToggleLike: () -> Unit,
    onMore: () -> Unit,
    showImportAction: Boolean = false,
    isImported: Boolean = false,
    onImport: (() -> Unit)? = null
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Artwork(
            seed = track.artSeed,
            title = track.title,
            size = 52.dp,
            imageUrl = track.artworkUrl
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                track.title,
                style = MaterialTheme.typography.titleMedium,
                color = if (isCurrent) ShadowColors.Gold else MaterialTheme.colorScheme.onSurface,
                maxLines = 1, overflow = TextOverflow.Ellipsis
            )
            val meta = buildString {
                append(track.artist)
                append(" • ")
                append(track.album)
                if (track.source != "catalog" && track.durationLabel.isNotBlank()) {
                    append(" • ")
                    append(track.durationLabel)
                }
            }
            Text(
                meta,
                style = MaterialTheme.typography.bodySmall,
                color = ShadowColors.Muted,
                maxLines = 1, overflow = TextOverflow.Ellipsis
            )
        }
        if (isCurrent) {
            Icon(
                if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                contentDescription = null, tint = ShadowColors.Gold,
                modifier = Modifier.size(20.dp)
            )
            Spacer(Modifier.width(6.dp))
        }
        if (showImportAction && onImport != null) {
            IconButton(
                onClick = onImport,
                modifier = Modifier.testTag("import_track_${track.id}")
            ) {
                Icon(
                    imageVector = if (isImported) Icons.Filled.CheckCircle else Icons.Filled.AddCircleOutline,
                    contentDescription = if (isImported) "Imported to library" else "Import song",
                    tint = if (isImported) ShadowColors.Emerald else ShadowColors.Gold
                )
            }
        } else {
            DownloadBadge(downloadState, downloadProgress)
            IconButton(onClick = onToggleLike) {
                Icon(
                    if (liked) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                    contentDescription = if (liked) "Unlike" else "Like",
                    tint = if (liked) ShadowColors.Gold else ShadowColors.Muted
                )
            }
        }
        IconButton(onClick = onMore) {
            Icon(Icons.Filled.MoreVert, contentDescription = "More options", tint = ShadowColors.Muted)
        }
    }
}

fun formatMs(ms: Long): String {
    if (ms <= 0) return "0:00"
    val totalSeconds = ms / 1000
    val minutes = totalSeconds / 60
    val seconds = totalSeconds % 60
    return "%d:%02d".format(minutes, seconds)
}

fun formatBytes(bytes: Long): String = when {
    bytes >= 1024L * 1024 * 1024 -> "%.2f GB".format(bytes / (1024.0 * 1024 * 1024))
    bytes >= 1024L * 1024 -> "%.1f MB".format(bytes / (1024.0 * 1024))
    bytes >= 1024L -> "%.0f KB".format(bytes / 1024.0)
    else -> "$bytes B"
}
