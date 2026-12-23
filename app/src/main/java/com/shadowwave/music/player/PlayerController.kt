package com.shadowwave.music.player

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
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
    val repeat: RepeatMode = RepeatMode.OFF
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

    private val _snapshot = MutableStateFlow(PlayerSnapshot())
    val snapshot: StateFlow<PlayerSnapshot> = _snapshot

    fun connect() {
        if (future != null) return
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        val f = MediaController.Builder(context, token).buildAsync()
        future = f
        f.addListener({
            controller = f.get()
            controller?.addListener(object : Player.Listener {
                override fun onEvents(player: Player, events: Player.Events) = publish()
            })
            publish()
        }, ContextCompat.getMainExecutor(context))
    }

    fun release() {
        future?.let { MediaController.releaseFuture(it) }
        future = null
        controller = null
    }

    private fun mediaItem(track: Track): MediaItem {
        val offline = offlineFileFor(track.id)?.takeIf { it.exists() && it.length() > 0 }
        val uri = if (offline != null) Uri.fromFile(offline) else Uri.parse(track.streamUrl)
        return MediaItem.Builder()
            .setMediaId(track.id)
            .setUri(uri)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(track.title)
                    .setArtist(track.artist)
                    .setAlbumTitle(track.album)
                    .build()
            )
            .build()
    }

    fun playQueue(tracks: List<Track>, startIndex: Int) {
        val c = controller ?: return
        c.setMediaItems(tracks.map { mediaItem(it) }, startIndex, 0L)
        c.prepare()
        c.play()
        publish()
    }

    fun togglePlayPause() {
        val c = controller ?: return
        if (c.isPlaying) c.pause() else c.play()
        publish()
    }

    fun next() { controller?.seekToNextMediaItem(); publish() }
    fun previous() { controller?.seekToPreviousMediaItem(); publish() }
    fun seekTo(positionMs: Long) { controller?.seekTo(positionMs); publish() }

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
            }
        )
    }
}
