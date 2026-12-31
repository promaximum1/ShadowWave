package com.shadowwave.music.ui

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.shadowwave.music.data.Catalog
import com.shadowwave.music.data.DownloadEntity
import com.shadowwave.music.data.LikedEntity
import com.shadowwave.music.data.MusicProvider
import com.shadowwave.music.data.RemoteMusicRepository
import com.shadowwave.music.data.RemoteSearchResult
import com.shadowwave.music.data.ShadowWaveDb
import com.shadowwave.music.data.Track
import com.shadowwave.music.data.UserPlaylistEntity
import com.shadowwave.music.data.UserPlaylistTrackEntity
import com.shadowwave.music.data.YouTubeMusicRepository
import com.shadowwave.music.data.YouTubePlaylist
import com.shadowwave.music.data.YouTubeResult
import com.shadowwave.music.data.toImportedEntity
import com.shadowwave.music.data.toTrack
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
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/**
 * Owns the Mobius loop: UI dispatches Events, [update] produces a new Model
 * plus Effects, effects are executed here (player / download engine).
 * Room Flows feed download/liked/playlist/imported track state back in.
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

    val importedTracks: StateFlow<List<Track>> = db.importedTracks().observeAll()
        .map { rows -> rows.map { it.toTrack() } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val allTracks: StateFlow<List<Track>> = importedTracks
        .map { imported -> (imported + Catalog.tracks).distinctBy { it.id } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, Catalog.tracks)

    // -- Remote discovery state ----------------------------------------------
    private val _searchProvider = MutableStateFlow(MusicProvider.YOUTUBE)
    val searchProvider: StateFlow<MusicProvider> = _searchProvider

    private val _remoteQuery = MutableStateFlow("lofi")
    val remoteQuery: StateFlow<String> = _remoteQuery

    private val _remoteResults = MutableStateFlow<List<Track>>(emptyList())
    val remoteResults: StateFlow<List<Track>> = _remoteResults

    private val _remoteSearching = MutableStateFlow(false)
    val remoteSearching: StateFlow<Boolean> = _remoteSearching

    private val _remoteError = MutableStateFlow<String?>(null)
    val remoteError: StateFlow<String?> = _remoteError

    private val _statusNotice = MutableStateFlow<String?>(null)
    val statusNotice: StateFlow<String?> = _statusNotice

    private val _catalogSyncing = MutableStateFlow(false)
    val catalogSyncing: StateFlow<Boolean> = _catalogSyncing

    private val _catalogError = MutableStateFlow<String?>(null)
    val catalogError: StateFlow<String?> = _catalogError

    private val _lyricsLoading = MutableStateFlow(false)
    val lyricsLoading: StateFlow<Boolean> = _lyricsLoading

    private val _lyricsText = MutableStateFlow<String?>(null)
    val lyricsText: StateFlow<String?> = _lyricsText

    private val _lyricsError = MutableStateFlow<String?>(null)
    val lyricsError: StateFlow<String?> = _lyricsError

    // -- YouTube Music (Google OAuth + YouTube Data API v3) ------------------
    private val _youtubeConnected = MutableStateFlow(YouTubeMusicRepository.isConnected())
    val youtubeConnected: StateFlow<Boolean> = _youtubeConnected

    private val _youtubePlaylists = MutableStateFlow<List<YouTubePlaylist>>(emptyList())
    val youtubePlaylists: StateFlow<List<YouTubePlaylist>> = _youtubePlaylists

    private val _youtubeBusy = MutableStateFlow(false)
    val youtubeBusy: StateFlow<Boolean> = _youtubeBusy

    private val _youtubeError = MutableStateFlow<String?>(null)
    val youtubeError: StateFlow<String?> = _youtubeError

    private val _ytPlaylistTracks = MutableStateFlow<List<Track>>(emptyList())
    val ytPlaylistTracks: StateFlow<List<Track>> = _ytPlaylistTracks

    private val _ytPlaylistLoading = MutableStateFlow(false)
    val ytPlaylistLoading: StateFlow<Boolean> = _ytPlaylistLoading

    private var searchJob: Job? = null
    private var lyricsJob: Job? = null
    private var ytPlaylistJob: Job? = null

    private var activeQueue: List<Track> = emptyList()
    private var activeQueueIndex: Int = -1

    private val _hasLoadedInitialRemote = MutableStateFlow(false)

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
                // Position only moves while playing; the player listener
                // publishes state changes, so don't poll when paused.
                if (playerSnapshot.value.isPlaying) player.publish()
                delay(if (playerSnapshot.value.isPlaying) 500 else 2_000)
            }
        }
        // Purge any legacy Spotify or demo/catalog rows and mirror persisted tracks into Catalog.
        viewModelScope.launch {
            db.importedTracks().deleteBySources(
                listOf("spotify", "catalog", "bhariya", "musicapi", "massivemusic")
            )
            val existing = db.importedTracks().getAll()
            if (existing.isNotEmpty()) {
                Catalog.registerTracks(existing.map { it.toTrack() })
            }
            importedTracks.collect { rows ->
                if (rows.isNotEmpty()) Catalog.registerTracks(rows)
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

    // -- Remote discovery & import -------------------------------------------

    fun syncStarterCatalog(provider: MusicProvider = MusicProvider.YOUTUBE) {
        if (_catalogSyncing.value) return
        _catalogSyncing.value = true
        _catalogError.value = null
        _statusNotice.value = null
        viewModelScope.launch {
            when (val result = RemoteMusicRepository.fetchStarterCatalog(provider)) {
                is RemoteSearchResult.Success -> {
                    Catalog.registerTracks(result.tracks)
                    db.importedTracks().upsertAll(result.tracks.map { it.toImportedEntity() })
                    _catalogError.value = null
                    _statusNotice.value = "Extracted ${result.tracks.size} songs from ${provider.label}."
                }
                is RemoteSearchResult.Error -> {
                    _catalogError.value = result.message
                    _statusNotice.value = null
                }
            }
            _catalogSyncing.value = false
        }
    }

    fun ensureInitialRemoteLoaded() {
        if (_hasLoadedInitialRemote.value) return
        _hasLoadedInitialRemote.value = true
        if (_searchProvider.value == MusicProvider.YOUTUBE &&
            !YouTubeMusicRepository.isConnected()
        ) {
            // First launch without Google connected: show iTunes previews
            // instead of an empty screen with a connect error.
            _searchProvider.value = MusicProvider.ITUNES
        }
        searchRemote(_remoteQuery.value)
    }

    fun setRemoteQuery(value: String) {
        _remoteQuery.value = value
    }

    fun selectProvider(provider: MusicProvider) {
        _searchProvider.value = provider
        _remoteError.value = null
        if (_remoteQuery.value.isNotBlank()) {
            searchRemote(_remoteQuery.value, provider)
        }
    }

    fun searchRemote(
        query: String = _remoteQuery.value,
        provider: MusicProvider = _searchProvider.value
    ) {
        _remoteQuery.value = query
        _remoteError.value = null
        _statusNotice.value = null
        _remoteSearching.value = true
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            when (val result = RemoteMusicRepository.search(provider, query)) {
                is RemoteSearchResult.Success -> {
                    _remoteResults.value = result.tracks
                    _remoteError.value = null
                }
                is RemoteSearchResult.Error -> {
                    _remoteResults.value = emptyList()
                    _remoteError.value = result.message
                }
            }
            _remoteSearching.value = false
        }
    }

    fun importTrack(track: Track) {
        viewModelScope.launch {
            var streamMissing = false
            val resolved = if (track.streamUrl.isBlank()) {
                val url = RemoteMusicRepository.resolveStreamUrl(track)
                if (url.isNullOrBlank()) {
                    streamMissing = true
                    track
                } else {
                    track.copy(streamUrl = url)
                }
            } else {
                track
            }
            Catalog.registerTracks(listOf(resolved))
            // Persist YouTube tracks without the preview URL: it is re-resolved
            // (and re-verified) on play, never stored in the database/backup.
            val toPersist = if (resolved.source == MusicProvider.YOUTUBE.id) {
                resolved.copy(streamUrl = "")
            } else {
                resolved
            }
            db.importedTracks().upsertAll(listOf(toPersist.toImportedEntity()))
            _remoteResults.value = _remoteResults.value.map {
                if (it.id == resolved.id) resolved else it
            }
            _statusNotice.value = if (streamMissing) {
                "Imported \"${resolved.title}\", but no verified preview match was found yet."
            } else {
                "Imported \"${resolved.title}\""
            }
        }
    }

    fun importAllResults() {
        val batch = _remoteResults.value
        if (batch.isEmpty()) return
        viewModelScope.launch {
            Catalog.registerTracks(batch)
            db.importedTracks().upsertAll(batch.map { it.toImportedEntity() })
            val unresolved = batch.count { it.streamUrl.isBlank() }
            _statusNotice.value = if (unresolved > 0) {
                "Imported ${batch.size} songs ($unresolved will look up a preview when played)."
            } else {
                "Imported ${batch.size} songs with artwork to your library."
            }
        }
    }

    fun removeImportedTrack(trackId: String) {
        viewModelScope.launch {
            db.importedTracks().deleteById(trackId)
        }
    }

    fun clearStatusNotice() {
        _statusNotice.value = null
    }

    fun clearPlaybackError() {
        player.clearError()
    }

    fun loadLyricsFor(track: Track) {
        _lyricsLoading.value = true
        _lyricsText.value = null
        _lyricsError.value = null
        lyricsJob?.cancel()
        lyricsJob = viewModelScope.launch {
            when (val res = RemoteMusicRepository.fetchLyrics(track)) {
                is RemoteMusicRepository.LyricsResult.Found -> {
                    _lyricsText.value = res.text
                    _lyricsError.value = null
                }
                is RemoteMusicRepository.LyricsResult.Missing -> {
                    _lyricsText.value = null
                    _lyricsError.value = res.message
                }
            }
            _lyricsLoading.value = false
        }
    }

    fun clearLyrics() {
        _lyricsLoading.value = false
        _lyricsText.value = null
        _lyricsError.value = null
    }

    // -- YouTube Music OAuth & playlist actions ------------------------------

    fun onYouTubeAuthorized(accessToken: String) {
        YouTubeMusicRepository.setAccessToken(accessToken)
        _youtubeConnected.value = true
        _youtubeError.value = null
        _statusNotice.value = "Connected to YouTube Music. Extracting your songs & playlists..."
        refreshYouTubePlaylists()
        syncStarterCatalog(MusicProvider.YOUTUBE)
        // No extra search here: each search.list costs 100 quota units and
        // the starter catalog already populates Home.
    }

    fun onYouTubeAuthError(message: String) {
        _youtubeError.value = message
    }

    fun clearYouTubeError() {
        _youtubeError.value = null
    }

    fun disconnectYouTube() {
        YouTubeMusicRepository.clearToken()
        _youtubeConnected.value = false
        _youtubePlaylists.value = emptyList()
        _ytPlaylistTracks.value = emptyList()
        _youtubeError.value = null
        _statusNotice.value = "Disconnected from YouTube Music."
    }

    fun refreshYouTubePlaylists() {
        if (!YouTubeMusicRepository.isConnected()) {
            _youtubeConnected.value = false
            return
        }
        _youtubeBusy.value = true
        _youtubeError.value = null
        viewModelScope.launch {
            when (val res = YouTubeMusicRepository.listMyPlaylists()) {
                is YouTubeResult.Success -> {
                    _youtubePlaylists.value = res.data
                }
                is YouTubeResult.Error -> {
                    if (res.needsReauth) _youtubeConnected.value = false
                    _youtubeError.value = res.message
                }
            }
            _youtubeBusy.value = false
        }
    }

    fun loadYouTubePlaylistTracks(playlistId: String) {
        if (!YouTubeMusicRepository.isConnected()) {
            _youtubeConnected.value = false
            _youtubeError.value = "Connect your YouTube account first."
            return
        }
        _ytPlaylistLoading.value = true
        _ytPlaylistTracks.value = emptyList()
        _youtubeError.value = null
        ytPlaylistJob?.cancel()
        ytPlaylistJob = viewModelScope.launch {
            when (val res = YouTubeMusicRepository.fetchPlaylistItems(playlistId)) {
                is YouTubeResult.Success -> {
                    _ytPlaylistTracks.value = res.data
                    if (res.data.isNotEmpty()) {
                        Catalog.registerTracks(res.data)
                        db.importedTracks().upsertAll(res.data.map { it.toImportedEntity() })
                        _statusNotice.value = "Extracted ${res.data.size} songs from YouTube playlist."
                    } else {
                        _statusNotice.value = "This YouTube playlist is empty."
                    }
                }
                is YouTubeResult.Error -> {
                    if (res.needsReauth) _youtubeConnected.value = false
                    _youtubeError.value = res.message
                    _statusNotice.value = "Could not extract playlist: ${res.message}"
                }
            }
            _ytPlaylistLoading.value = false
        }
    }

    fun createYouTubePlaylist(title: String, description: String) {
        if (!YouTubeMusicRepository.isConnected()) {
            _youtubeError.value = "Connect your YouTube account first."
            return
        }
        _youtubeBusy.value = true
        _youtubeError.value = null
        viewModelScope.launch {
            when (val res = YouTubeMusicRepository.createPlaylist(title, description)) {
                is YouTubeResult.Success -> {
                    _youtubePlaylists.value = listOf(res.data) + _youtubePlaylists.value
                    _statusNotice.value = "Created YouTube playlist \"${res.data.title}\"."
                }
                is YouTubeResult.Error -> {
                    if (res.needsReauth) _youtubeConnected.value = false
                    _youtubeError.value = res.message
                }
            }
            _youtubeBusy.value = false
        }
    }

    fun addTrackToYouTubePlaylist(playlistId: String, track: Track) {
        val videoId = track.remoteId
        if (track.source != MusicProvider.YOUTUBE.id || videoId.isNullOrBlank()) {
            _statusNotice.value = "Only YouTube Music tracks have a videoId to add directly to YouTube playlists."
            return
        }
        if (!YouTubeMusicRepository.isConnected()) {
            _youtubeError.value = "Connect your YouTube account first."
            return
        }
        _youtubeBusy.value = true
        _youtubeError.value = null
        viewModelScope.launch {
            when (val res = YouTubeMusicRepository.addPlaylistItem(playlistId, videoId)) {
                is YouTubeResult.Success -> {
                    _youtubePlaylists.value = _youtubePlaylists.value.map { pl ->
                        if (pl.id == playlistId) pl.copy(itemCount = pl.itemCount + 1) else pl
                    }
                    _statusNotice.value = "Added \"${track.title}\" to your YouTube playlist."
                }
                is YouTubeResult.Error -> {
                    if (res.needsReauth) _youtubeConnected.value = false
                    _youtubeError.value = res.message
                    _statusNotice.value = "Could not add track to YouTube playlist: ${res.message}"
                }
            }
            _youtubeBusy.value = false
        }
    }

    /**
     * Native equivalent of:
     *   playlistId = yt.create_playlist(title, description)
     *   search_results = yt.search(query)
     *   yt.add_playlist_items(playlistId, [search_results[0]['videoId']])
     */
    fun runYouTubeQuickWorkflow(
        playlistTitle: String,
        playlistDescription: String,
        searchQuery: String
    ) {
        if (!YouTubeMusicRepository.isConnected()) {
            _youtubeError.value = "Connect your YouTube account first."
            return
        }
        _youtubeBusy.value = true
        _youtubeError.value = null
        viewModelScope.launch {
            when (
                val res = YouTubeMusicRepository.createPlaylistAndAddFirstMatch(
                    playlistTitle = playlistTitle,
                    playlistDescription = playlistDescription,
                    searchQuery = searchQuery
                )
            ) {
                is YouTubeResult.Success -> {
                    val created = res.data
                    _youtubePlaylists.value = listOf(created.playlist) + _youtubePlaylists.value
                    _statusNotice.value =
                        "Created \"${created.playlist.title}\" and added \"${created.addedTrack.title}\"."
                }
                is YouTubeResult.Error -> {
                    if (res.needsReauth) _youtubeConnected.value = false
                    _youtubeError.value = res.message
                }
            }
            _youtubeBusy.value = false
        }
    }

    // -- Convenience actions used by screens ---------------------------------

    fun playTracks(tracks: List<Track>, startIndex: Int) {
        if (tracks.isEmpty()) return
        val safeIndex = startIndex.coerceIn(0, tracks.lastIndex)
        Catalog.registerTracks(tracks)
        val clicked = tracks[safeIndex]
        if (tracks.none { it.streamUrl.isBlank() }) {
            activeQueue = tracks
            activeQueueIndex = safeIndex
            dispatch(Event.PlayQueue(tracks.map { it.id }, safeIndex))
            return
        }
        // Resolve the whole queue up front (verified previews for YouTube
        // tracks) so Next/auto-advance don't collapse to a single song.
        _statusNotice.value = "Resolving audio for \"${clicked.title}\"..."
        viewModelScope.launch {
            val resolved = coroutineScope {
                tracks.map { track ->
                    async {
                        if (track.streamUrl.isNotBlank()) track
                        else RemoteMusicRepository.resolveStreamUrl(track)
                            ?.let { track.copy(streamUrl = it) } ?: track
                    }
                }.awaitAll()
            }
            val playable = resolved.filter { it.streamUrl.isNotBlank() }
            if (playable.isEmpty()) {
                _statusNotice.value =
                    "No verified preview match for \"${clicked.title}\". Open it in YouTube Music for the full song."
                return@launch
            }
            Catalog.registerTracks(resolved)
            activeQueue = playable
            val startAt = playable.indexOfFirst { it.id == clicked.id }
                .takeIf { it >= 0 } ?: 0
            activeQueueIndex = startAt
            if (playable.size < resolved.size) {
                _statusNotice.value =
                    "${resolved.size - playable.size} track(s) had no verified preview and were skipped."
            } else {
                _statusNotice.value = null
            }
            dispatch(Event.PlayQueue(playable.map { it.id }, startAt))
        }
    }

    fun togglePlayPause() = dispatch(Event.TogglePlayPause)

    fun next() = dispatch(Event.Next)

    fun previous() = dispatch(Event.Previous)

    fun toggleShuffle() = dispatch(Event.ToggleShuffle)
    fun cycleRepeat() = dispatch(Event.CycleRepeat)
    fun seekTo(ms: Long) = dispatch(Event.SeekTo(ms))

    fun downloadContext(contextId: String, trackIds: List<String>) {
        // Preview-only sources (YouTube/iTunes) must not be downloaded.
        // Offline downloads unlock when a licensed catalog is connected.
        val downloadable = trackIds.filter { id ->
            val source = Catalog.track(id)?.source
            source != null && source != MusicProvider.YOUTUBE.id &&
                source != MusicProvider.ITUNES.id
        }
        if (downloadable.isEmpty()) {
            _statusNotice.value =
                "Offline downloads need a licensed catalog. YouTube tracks and iTunes previews can't be downloaded."
            return
        }
        refreshBlocker()
        dispatch(Event.DownloadContext(contextId, downloadable))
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
            Catalog.track(trackId)?.let { track ->
                if (track.source != "catalog") {
                    db.importedTracks().upsertAll(listOf(track.toImportedEntity()))
                }
            }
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
