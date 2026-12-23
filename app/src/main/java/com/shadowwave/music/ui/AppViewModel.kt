package com.shadowwave.music.ui

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.shadowwave.music.data.Catalog
import com.shadowwave.music.data.DownloadEntity
import com.shadowwave.music.data.LikedEntity
import com.shadowwave.music.data.ShadowWaveDb
import com.shadowwave.music.data.Track
import com.shadowwave.music.data.UserPlaylistEntity
import com.shadowwave.music.data.UserPlaylistTrackEntity
import com.shadowwave.music.domain.AppModel
import com.shadowwave.music.domain.DownloadState
import com.shadowwave.music.domain.Effect
import com.shadowwave.music.domain.Event
import com.shadowwave.music.domain.update
import com.shadowwave.music.download.DownloadEngine
import com.shadowwave.music.download.DownloadQuality
import com.shadowwave.music.download.DownloadSettings
import com.shadowwave.music.download.Storage
import com.shadowwave.music.player.PlayerController
import com.shadowwave.music.player.PlayerSnapshot
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Owns the Mobius loop: UI dispatches Events, [update] produces a new Model
 * plus Effects, effects are executed here (player / download engine).
 * Room Flows feed download/liked/playlist state back in as observations.
 */
class AppViewModel(app: Application) : AndroidViewModel(app) {

    private val db = ShadowWaveDb.get(app)
    private val engine = DownloadEngine(app)
    private val prefs = app.getSharedPreferences("shadowwave-settings", Context.MODE_PRIVATE)

    private val _model = MutableStateFlow(AppModel())
    val model: StateFlow<AppModel> = _model

    private val _settings = MutableStateFlow(loadSettings())
    val settings: StateFlow<DownloadSettings> = _settings

    val downloads: StateFlow<List<DownloadEntity>> = engine.observeDownloads()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val downloadedBytes: StateFlow<Long> = engine.observeDownloadedBytes()
        .stateIn(viewModelScope, SharingStarted.Eagerly, 0L)
    val likedIds: StateFlow<List<String>> = db.library().observeLiked()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val userPlaylists: StateFlow<List<UserPlaylistEntity>> = db.library().observePlaylists()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val player = PlayerController(app) { trackId ->
        engine.offlineFileIfPlayable(trackId, downloads.value)
    }
    val playerSnapshot: StateFlow<PlayerSnapshot> = player.snapshot

    init {
        player.connect()
        engine.revalidateLeases()
        refreshBlocker()
        viewModelScope.launch {
            while (true) {
                player.publish()
                delay(500)
            }
        }
        // Mirror Room download rows into the Mobius model.
        viewModelScope.launch {
            downloads.collect { rows ->
                val contexts = rows.groupBy { it.contextId }.mapValues { (_, items) ->
                    items.associate { it.trackId to runCatching {
                        DownloadState.valueOf(it.state)
                    }.getOrDefault(DownloadState.NOT_DOWNLOADED) }
                }
                val progress = rows.associate { it.trackId to it.progress }
                _model.value = _model.value.copy(
                    downloads = _model.value.downloads.copy(
                        contexts = contexts, progress = progress
                    )
                )
            }
        }
    }

    override fun onCleared() {
        player.release()
        super.onCleared()
    }

    fun dispatch(event: Event) {
        val next = update(_model.value, event)
        _model.value = next.model
        next.effects.forEach { execute(it) }
    }

    private fun execute(effect: Effect) {
        when (effect) {
            is Effect.StartPlayback -> {
                val tracks = effect.trackIds.mapNotNull { Catalog.track(it) }
                player.playQueue(tracks, effect.startIndex)
            }
            Effect.PausePlayback -> player.togglePlayPause()
            Effect.ResumePlayback -> player.togglePlayPause()
            Effect.SkipNext -> player.next()
            Effect.SkipPrevious -> player.previous()
            is Effect.ApplyShuffle -> player.setShuffle(effect.enabled)
            is Effect.ApplyRepeat -> player.setRepeat(effect.mode)
            is Effect.Seek -> player.seekTo(effect.positionMs)
            is Effect.EnqueueDownloads ->
                engine.downloadContext(effect.contextId, effect.trackIds, _settings.value)
            is Effect.DeleteDownloads ->
                engine.removeContext(effect.contextId, effect.trackIds)
        }
    }

    // -- Convenience actions used by screens ---------------------------------

    fun playTracks(tracks: List<Track>, startIndex: Int) =
        dispatch(Event.PlayQueue(tracks.map { it.id }, startIndex))

    fun togglePlayPause() = dispatch(Event.TogglePlayPause)
    fun next() = dispatch(Event.Next)
    fun previous() = dispatch(Event.Previous)
    fun toggleShuffle() = dispatch(Event.ToggleShuffle)
    fun cycleRepeat() = dispatch(Event.CycleRepeat)
    fun seekTo(ms: Long) = dispatch(Event.SeekTo(ms))

    fun downloadContext(contextId: String, trackIds: List<String>) {
        refreshBlocker()
        dispatch(Event.DownloadContext(contextId, trackIds))
    }

    fun removeContext(contextId: String) = dispatch(Event.RemoveContext(contextId))

    fun toggleDownloadsPaused() {
        dispatch(Event.ToggleDownloadsPaused)
        if (_model.value.downloads.paused) engine.pauseAll()
        refreshBlocker()
    }

    fun refreshBlocker() {
        val blocker = engine.currentBlocker(_settings.value, _model.value.downloads.paused)
        dispatch(Event.BlockerChanged(blocker))
    }

    fun toggleLike(trackId: String) {
        viewModelScope.launch {
            if (trackId in likedIds.value) db.library().unlike(trackId)
            else db.library().like(LikedEntity(trackId))
        }
    }

    fun createPlaylist(title: String) {
        if (title.isBlank()) return
        viewModelScope.launch { db.library().createPlaylist(UserPlaylistEntity(title = title.trim())) }
    }

    fun addToPlaylist(playlistId: Long, trackId: String) {
        viewModelScope.launch {
            db.library().addToPlaylist(UserPlaylistTrackEntity(playlistId, trackId))
        }
    }

    fun removeFromPlaylist(playlistId: Long, trackId: String) {
        viewModelScope.launch { db.library().removeFromPlaylist(playlistId, trackId) }
    }

    fun playlistTracks(playlistId: Long) = db.library().observePlaylistTracks(playlistId)

    // -- Settings -------------------------------------------------------------

    private fun loadSettings(): DownloadSettings = DownloadSettings(
        quality = runCatching {
            DownloadQuality.valueOf(prefs.getString("quality", "NORMAL") ?: "NORMAL")
        }.getOrDefault(DownloadQuality.NORMAL),
        wifiOnly = prefs.getBoolean("wifiOnly", true),
        allowCellular = prefs.getBoolean("allowCellular", false),
        leaseDays = prefs.getInt("leaseDays", 30)
    )

    fun updateSettings(settings: DownloadSettings) {
        _settings.value = settings
        prefs.edit()
            .putString("quality", settings.quality.name)
            .putBoolean("wifiOnly", settings.wifiOnly)
            .putBoolean("allowCellular", settings.allowCellular)
            .putInt("leaseDays", settings.leaseDays)
            .apply()
        refreshBlocker()
    }

    fun storageUsage(): Pair<Long, Long> {
        val ctx = getApplication<Application>()
        return Storage.dirSize(Storage.offlineDir(ctx)) to
            Storage.dirSize(Storage.streamingDir(ctx))
    }

    fun clearStreamingCache() {
        Storage.clearStreamingCache(getApplication())
    }
}
