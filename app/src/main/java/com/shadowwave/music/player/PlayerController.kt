package com.shadowwave.music.player

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import com.shadowwave.music.data.Track
import com.shadowwave.music.domain.RepeatMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File

data class PlayerSnapshot(
    val currentTrackId: String? = null,
    val currentIndex: Int = -1,
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val shuffle: Boolean = false,
    val repeat: RepeatMode = RepeatMode.OFF,
    val lastError: String? = null
)

/**
 * UI-side handle on the playback service. The resolver checks the offline
 * realm first ("one engine, two sources"): a downloaded track plays from
 * its locked file, otherwise it streams.
 */
class PlayerController(
    private val context: Context,
    private val offlineFileFor: (String) -> File?
) {
    private var future: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null
    private var pendingQueue: Pair<List<Track>, Int>? = null
    private var lastError: String? = null

    private val _snapshot = MutableStateFlow(PlayerSnapshot())
    val snapshot: StateFlow<PlayerSnapshot> = _snapshot

    fun connect() {
        if (future != null) return
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        val f = MediaController.Builder(context, token).buildAsync()
        future = f
        f.addListener({
            runCatching { f.get() }.onSuccess { mc ->
                controller = mc
                mc.addListener(object : Player.Listener {
                    override fun onEvents(player: Player, events: Player.Events) = publish()
                    override fun onPlayerError(error: PlaybackException) {
                        lastError = friendlyPlaybackError(error)
                        publish()
                    }
                })
                pendingQueue?.let { (tracks, index) ->
                    pendingQueue = null
                    playQueue(tracks, index)
                } ?: publish()
            }.onFailure { err ->
                lastError = "Playback service failed: ${err.localizedMessage ?: "unknown error"}"
                publish()
            }
        }, ContextCompat.getMainExecutor(context))
    }

    fun release() {
        pendingQueue = null
        future?.let { MediaController.releaseFuture(it) }
        future = null
        controller = null
    }

    private fun mediaItem(track: Track): MediaItem {
        val offline = offlineFileFor(track.id)?.takeIf { it.exists() && it.length() > 0 }
        val uri = if (offline != null) Uri.fromFile(offline) else Uri.parse(track.streamUrl)
        val metadata = MediaMetadata.Builder()
            .setTitle(track.title)
            .setArtist(track.artist)
            .setAlbumTitle(track.album)
            .apply {
                track.artworkUrl?.takeIf { it.startsWith("https://") }?.let {
                    setArtworkUri(Uri.parse(it))
                }
            }
            .build()
        return MediaItem.Builder()
            .setMediaId(track.id)
            .setUri(uri)
            .setMediaMetadata(metadata)
            .build()
    }

    fun playQueue(tracks: List<Track>, startIndex: Int) {
        val c = controller
        if (c == null) {
            pendingQueue = tracks to startIndex
            connect()
            return
        }
        val playable = tracks.filter {
            it.streamUrl.startsWith("https://") ||
                offlineFileFor(it.id)?.let { f -> f.exists() && f.length() > 0 } == true
        }
        if (playable.isEmpty()) {
            lastError = "No playable audio stream available for this track."
            publish()
            return
        }
        val targetId = tracks.getOrNull(startIndex)?.id
        val safeIndex = playable.indexOfFirst { it.id == targetId }.coerceAtLeast(0)
        lastError = null
        c.setMediaItems(playable.map { mediaItem(it) }, safeIndex, 0L)
        c.prepare()
        c.play()
        publish()
    }

    fun togglePlayPause() {
        val c = controller ?: return
        lastError = null
        if (c.isPlaying) c.pause() else c.play()
        publish()
    }

    fun next() { lastError = null; controller?.seekToNextMediaItem(); publish() }
    fun previous() { lastError = null; controller?.seekToPreviousMediaItem(); publish() }
    fun seekTo(positionMs: Long) { controller?.seekTo(positionMs); publish() }
    fun clearError() { lastError = null; publish() }

    private fun friendlyPlaybackError(error: PlaybackException): String = when (error.errorCode) {
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ->
            "Playback failed: no network connection. Check your internet and try again."
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ->
            "Playback timed out while buffering. Please try again."
        PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS ->
            "Audio stream is unavailable or expired (HTTP error). Try refreshing or switching songs."
        PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND ->
            "Audio file was not found. Re-download or stream it online."
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
        PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED ->
            "This audio stream format is not supported."
        else -> {
            val detail = error.localizedMessage?.takeIf { it.isNotBlank() } ?: error.errorCodeName
            "Playback error: $detail"
        }
    }

    fun setShuffle(enabled: Boolean) {
        controller?.shuffleModeEnabled = enabled
        publish()
    }

    fun setRepeat(mode: RepeatMode) {
        controller?.repeatMode = when (mode) {
            RepeatMode.OFF -> Player.REPEAT_MODE_OFF
            RepeatMode.ALL -> Player.REPEAT_MODE_ALL
            RepeatMode.ONE -> Player.REPEAT_MODE_ONE
        }
        publish()
    }

    /** Called on a timer by the ViewModel to refresh position. */
    fun publish() {
        val c = controller ?: return
        _snapshot.value = PlayerSnapshot(
            currentTrackId = c.currentMediaItem?.mediaId,
            currentIndex = c.currentMediaItemIndex,
            isPlaying = c.isPlaying,
            positionMs = c.currentPosition.coerceAtLeast(0L),
            durationMs = c.duration.coerceAtLeast(0L),
            shuffle = c.shuffleModeEnabled,
            repeat = when (c.repeatMode) {
                Player.REPEAT_MODE_ALL -> RepeatMode.ALL
                Player.REPEAT_MODE_ONE -> RepeatMode.ONE
                else -> RepeatMode.OFF
            },
            lastError = lastError
        )
    }
}
