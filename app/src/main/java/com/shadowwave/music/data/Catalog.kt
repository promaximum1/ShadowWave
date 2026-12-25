package com.shadowwave.music.data

/**
 * Original fictional catalog. Audio URLs point at SoundHelix sample MP3s as
 * placeholder audio only — replace [Track.streamUrl] values (or this whole
 * object) with your own catalog/backend. See README.
 */
data class Track(
    val id: String,
    val title: String,
    val artist: String,
    val album: String,
    val durationLabel: String,
    val streamUrl: String,
    /** Seed for generated gradient artwork fallback when artworkUrl is null/unavailable. */
    val artSeed: Int,
    /** Remote HTTPS thumbnail/cover art URL when provided by a music API. */
    val artworkUrl: String? = null,
    /** Origin identifier, e.g. "catalog", "itunes", "bhariya", or "musicapi". */
    val source: String = "catalog",
    /** Provider-specific ID used for lazy stream resolution (e.g. Music API /fetch?id=...). */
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
    /** Demo catalog removed: all songs are loaded live from Spotify / online APIs and persisted in Room. */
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
