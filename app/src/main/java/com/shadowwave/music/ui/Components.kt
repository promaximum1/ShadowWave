package com.shadowwave.music.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shadowwave.music.data.Track
import com.shadowwave.music.domain.DownloadState
import kotlin.math.abs

/** Generated gradient artwork: deterministic per seed, no external images. */
@Composable
fun Artwork(seed: Int, title: String, size: Dp, modifier: Modifier = Modifier) {
    val hues = listOf(
        Color(0xFFC9A227) to Color(0xFF5C4A08),
        Color(0xFF1F7A5C) to Color(0xFF0B3325),
        Color(0xFF8C6A1D) to Color(0xFF2E2104),
        Color(0xFF2E5E4E) to Color(0xFF101E19),
        Color(0xFFB08D2E) to Color(0xFF3A2E10),
        Color(0xFF14532D) to Color(0xFF052E16)
    )
    val (a, b) = hues[abs(seed) % hues.size]
    Box(
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(8.dp))
            .background(Brush.linearGradient(listOf(a, b))),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = title.take(1).uppercase(),
            color = Color.White.copy(alpha = 0.92f),
            fontFamily = FontFamily.Serif,
            fontWeight = FontWeight.Bold,
            fontSize = (size.value * 0.42f).sp
        )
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
    onMore: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Artwork(track.artSeed, track.title, 52.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                track.title,
                style = MaterialTheme.typography.titleMedium,
                color = if (isCurrent) ShadowColors.Gold else MaterialTheme.colorScheme.onSurface,
                maxLines = 1, overflow = TextOverflow.Ellipsis
            )
            Text(
                "${track.artist} • ${track.album}",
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
        DownloadBadge(downloadState, downloadProgress)
        IconButton(onClick = onToggleLike) {
            Icon(
                if (liked) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                contentDescription = if (liked) "Unlike" else "Like",
                tint = if (liked) ShadowColors.Gold else ShadowColors.Muted
            )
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
