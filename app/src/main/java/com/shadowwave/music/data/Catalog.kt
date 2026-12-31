package com.shadowwave.music.data

/**
 * Shared track and playlist models used across YouTube Music, online providers,
 * downloads, and playback. No hardcoded demo songs or playlists are bundled.
 */
data class Track(
    val id: String,
    val title: String,
    val artist: String,
    val album: String,
    val durationLabel: String,
    val streamUrl: String,
    /** Seed for fallback cover artwork when artworkUrl is null/unavailable. */
    val artSeed: Int,
    /** Remote HTTPS thumbnail/cover art URL when provided by a music API. */
    val artworkUrl: String? = null,
    /** Origin identifier: "youtube" or "itunes" (legacy sources are purged on launch). */
    val source: String = "youtube",
    /** Provider-specific ID used for lazy stream resolution or playlist actions (e.g. YouTube videoId). */
    val remoteId: String? = null
)

data class PlaylistDef(
    val id: String,
    val title: String,
    val description: String,
    val trackIds: List<String>,
    val artSeed: Int
)

object Catalog {
    /** Empty by design: songs are extracted live from YouTube Music / online APIs and persisted in Room. */
    val tracks: List<Track> = emptyList()

    val playlists: List<PlaylistDef> = emptyList()

    private val dynamicTracks = java.util.concurrent.ConcurrentHashMap<String, Track>()

    fun registerTracks(items: List<Track>) {
        items.forEach { dynamicTracks[it.id] = it }
    }

    fun track(id: String): Track? = tracks.firstOrNull { it.id == id } ?: dynamicTracks[id]
    fun playlist(id: String): PlaylistDef? = playlists.firstOrNull { it.id == id }

    fun search(query: String, extraTracks: List<Track> = emptyList()): List<Track> {
        val pool = (tracks + extraTracks).distinctBy { it.id }
        val q = query.trim().lowercase()
        if (q.isEmpty()) return pool
        return pool.filter {
            it.title.lowercase().contains(q) ||
                it.artist.lowercase().contains(q) ||
                it.album.lowercase().contains(q)
        }
    }
}
