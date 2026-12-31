package com.shadowwave.music.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.net.UnknownHostException

enum class MusicProvider(val id: String, val label: String, val subtitle: String) {
    YOUTUBE(
        id = "youtube",
        label = "YouTube Music",
        subtitle = "YouTube Data API v3 search, playlists & add-by-videoId (Google OAuth)"
    ),
    MASSIVEMUSIC(
        id = "massivemusic",
        label = "MassiveMusic",
        subtitle = "MassiveMusic (7digital) catalog, artwork & OAuth 1.0a streaming"
    ),
    ITUNES(
        id = "itunes",
        label = "iTunes (ytmdl)",
        subtitle = "Metadata & artwork via ytmdl's iTunes provider with audio previews"
    ),
    BHARIYA(
        id = "bhariya",
        label = "BhariyaMusic",
        subtitle = "BhariyaConnect/BhariyaMusic REST API (/prepare & /fetch)"
    ),
    MUSIC_API(
        id = "musicapi",
        label = "Music API",
        subtitle = "mohd-baquir-qureshi/music-api (unofficial, deprecated)"
    )
}

enum class MusicApiEngine(val queryValue: String, val label: String) {
    GAAMA("gaama", "Gaama"),
    SEEVN("seevn", "Seevn"),
    HUNJAMA("hunjama", "Hunjama"),
    MTMUSIC("mtmusic", "MtMusic"),
    WUNK("wunk", "Wunk")
}

sealed interface RemoteSearchResult {
    data class Success(val tracks: List<Track>) : RemoteSearchResult
    data class Error(val message: String) : RemoteSearchResult
}

/**
 * Fetches real songs, thumbnails, and playable HTTPS stream URLs from:
 *  - YouTube Data API v3 (primary, via YouTubeMusicRepository + Google OAuth)
 *  - iTunes Search API (keyless metadata & preview provider)
 *  - BhariyaConnect/BhariyaMusic (/music/api/prepare, /fetch, /audio)
 *  - mohd-baquir-qureshi/music-api (/search, /fetch)
 *
 * No Spotify credentials, hardcoded API keys, or demo data are used.
 */
object RemoteMusicRepository {

    private const val ITUNES_BASE_URL = "https://itunes.apple.com"
    private const val BHARIYA_BASE_URL = "https://bhindi1.ddns.net"
    private const val MUSIC_API_BASE_URL = "https://musicapi.x007.workers.dev"

    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 15_000
    private const val MAX_RESPONSE_BYTES = 2 * 1024 * 1024

    suspend fun search(
        provider: MusicProvider,
        query: String,
        engine: MusicApiEngine = MusicApiEngine.GAAMA
    ): RemoteSearchResult = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            return@withContext RemoteSearchResult.Error("Enter a song, artist, or album to search.")
        }
        if (provider == MusicProvider.YOUTUBE) {
            return@withContext YouTubeMusicRepository.searchTracks(trimmed)
        }
        if (provider == MusicProvider.MASSIVEMUSIC) {
            return@withContext MassiveMusicRepository.searchTracks(trimmed)
        }
        try {
            val tracks = when (provider) {
                MusicProvider.ITUNES -> searchItunes(trimmed)
                MusicProvider.BHARIYA -> searchBhariya(trimmed)
                MusicProvider.MUSIC_API -> searchMusicApi(trimmed, engine)
                MusicProvider.YOUTUBE,
                MusicProvider.MASSIVEMUSIC -> emptyList()
            }
            if (tracks.isEmpty()) {
                RemoteSearchResult.Error("No tracks found on ${provider.label} for \"$trimmed\".")
            } else {
                Catalog.registerTracks(tracks)
                RemoteSearchResult.Success(tracks)
            }
        } catch (e: Exception) {
            RemoteSearchResult.Error(friendlyError(provider, e))
        }
    }

    /**
     * Extracts real tracks from YouTube Music (default) or iTunes fallback.
     */
    suspend fun fetchStarterCatalog(
        provider: MusicProvider = MusicProvider.YOUTUBE
    ): RemoteSearchResult = withContext(Dispatchers.IO) {
        if (provider == MusicProvider.YOUTUBE) {
            return@withContext YouTubeMusicRepository.fetchStarterCatalog()
        }
        val queries = listOf("top hits", "lofi chill", "bollywood hits", "classic jazz")
        val collected = LinkedHashMap<String, Track>()
        var lastError: Exception? = null

        for (q in queries) {
            try {
                searchItunes(q).take(10).forEach { collected.putIfAbsent(it.id, it) }
            } catch (e: Exception) {
                lastError = e
            }
        }

        if (collected.isEmpty()) {
            val err = lastError ?: IllegalStateException("No tracks returned")
            RemoteSearchResult.Error(friendlyError(provider, err))
        } else {
            val tracks = collected.values.toList()
            Catalog.registerTracks(tracks)
            RemoteSearchResult.Success(tracks)
        }
    }

    /**
     * Resolves a fresh playable HTTPS stream URL for tracks whose API requires
     * a secondary /fetch call (Music API) or has no direct audio stream (YouTube Music).
     */
    suspend fun resolveStreamUrl(track: Track): String? = withContext(Dispatchers.IO) {
        sanitizeHttpsUrl(track.streamUrl)?.let { return@withContext it }
        try {
            when (track.source) {
                MusicProvider.MASSIVEMUSIC.id -> {
                    MassiveMusicRepository.resolveStreamUrl(track)
                }
                MusicProvider.YOUTUBE.id -> {
                    val matchQuery = "${track.title} ${track.artist.substringBefore(",")}".trim()
                    if (matchQuery.isEmpty()) return@withContext null
                    searchItunes(matchQuery).firstOrNull()?.streamUrl
                }
                MusicProvider.MUSIC_API.id -> {
                    val remoteId = track.remoteId?.takeIf { it.isNotBlank() } ?: return@withContext null
                    val encodedId = encodeQuery(remoteId)
                    val json = JSONObject(getText("$MUSIC_API_BASE_URL/fetch?id=$encodedId"))
                    if (json.optInt("status", 200) !in 200..299) return@withContext null
                    sanitizeHttpsUrl(json.optString("response").trim())
                }
                MusicProvider.BHARIYA.id -> {
                    val remoteId = track.remoteId?.takeIf { it.isNotBlank() } ?: return@withContext null
                    val encodedId = encodePathSegment(remoteId)
                    val json = JSONObject(getText("$BHARIYA_BASE_URL/music/api/fetch/$encodedId"))
                    val candidate = json.optString("audio_url")
                        .ifBlank { json.optString("stream_url") }
                        .ifBlank { "$BHARIYA_BASE_URL/music/api/audio/$encodedId" }
                    sanitizeHttpsUrl(candidate)
                }
                else -> sanitizeHttpsUrl(track.streamUrl)
            }
        } catch (_: Exception) {
            null
        }
    }

    sealed interface LyricsResult {
        data class Found(val text: String, val synced: Boolean) : LyricsResult
        data class Missing(val message: String) : LyricsResult
    }

    /**
     * Fetches real lyrics via LRCLIB (keyless public lyrics API).
     */
    suspend fun fetchLyrics(track: Track): LyricsResult = withContext(Dispatchers.IO) {
        val primaryArtist = track.artist.substringBefore(",").trim()
        val url = "https://lrclib.net/api/get?artist_name=${encodeQuery(primaryArtist)}&track_name=${encodeQuery(track.title.trim())}"
        try {
            val json = JSONObject(getText(url))
            val plain = json.optString("plainLyrics").takeIf { it.isNotBlank() && it != "null" }
            val synced = json.optString("syncedLyrics").takeIf { it.isNotBlank() && it != "null" }
            when {
                plain != null -> LyricsResult.Found(plain.trim(), synced = false)
                synced != null -> LyricsResult.Found(stripLrcTimestamps(synced), synced = true)
                else -> LyricsResult.Missing("No lyrics available for \"${track.title}\".")
            }
        } catch (e: HttpStatusException) {
            if (e.code == 404) LyricsResult.Missing("No lyrics found for \"${track.title}\".")
            else LyricsResult.Missing("Could not load lyrics (${e.message}).")
        } catch (e: Exception) {
            LyricsResult.Missing("Could not load lyrics (${e.message ?: "network error"}).")
        }
    }

    private fun stripLrcTimestamps(lrc: String): String =
        lrc.lineSequence()
            .map { line -> line.replace(Regex("^\\[\\d{2}:\\d{2}(?:\\.\\d{2,3})?]\\s*"), "") }
            .filter { it.isNotBlank() }
            .joinToString("\n")

    // -- iTunes Search API (ytmdl metadata provider) -------------------------

    private fun searchItunes(query: String): List<Track> {
        val url = "$ITUNES_BASE_URL/search?term=${encodeQuery(query)}&media=music&entity=song&limit=25"
        val body = getText(url)
        val root = JSONObject(body)
        val results = root.optJSONArray("results") ?: return emptyList()
        val list = mutableListOf<Track>()
        for (i in 0 until results.length()) {
            val item = results.optJSONObject(i) ?: continue
            val trackId = item.optLong("trackId", 0L)
            val title = item.optString("trackName").trim()
            val artist = item.optString("artistName").trim().ifBlank { "Unknown artist" }
            val album = item.optString("collectionName").trim().ifBlank { "Single" }
            val previewUrl = sanitizeHttpsUrl(item.optString("previewUrl")) ?: continue
            if (trackId == 0L || title.isEmpty()) continue
            val artwork = sanitizeHttpsUrl(
                item.optString("artworkUrl100")
                    .replace("100x100bb", "600x600bb")
                    .replace("100x100", "600x600")
            )
            val durationMs = item.optLong("trackTimeMillis", 0L)
            list.add(
                Track(
                    id = "itunes-$trackId",
                    title = title,
                    artist = artist,
                    album = album,
                    durationLabel = formatDurationMs(durationMs),
                    streamUrl = previewUrl,
                    artSeed = "$trackId$title".hashCode() and 0x7FFFFFFF,
                    artworkUrl = artwork,
                    source = MusicProvider.ITUNES.id,
                    remoteId = trackId.toString()
                )
            )
        }
        return list
    }

    // -- BhariyaConnect/BhariyaMusic ----------------------------------------

    private fun searchBhariya(query: String): List<Track> {
        val encodedQuery = encodePathSegment(query)
        val prepareBody = getText("$BHARIYA_BASE_URL/music/api/prepare/$encodedQuery")
        val prepareJson = JSONObject(prepareBody)
        val songId = prepareJson.optString("song_id")
            .ifBlank { prepareJson.optString("id") }
            .ifBlank { prepareJson.optString("songId") }
            .trim()
        if (songId.isEmpty()) return emptyList()

        val encodedId = encodePathSegment(songId)
        val fetchJson = JSONObject(getText("$BHARIYA_BASE_URL/music/api/fetch/$encodedId"))
        val title = fetchJson.optString("title")
            .ifBlank { fetchJson.optString("name") }
            .ifBlank { query }
            .trim()
        val artist = fetchJson.optString("artist")
            .ifBlank { fetchJson.optString("channel") }
            .ifBlank { "BhariyaMusic" }
            .trim()
        val album = fetchJson.optString("album")
            .ifBlank { "BhariyaMusic API" }
            .trim()
        val duration = fetchJson.optString("duration").trim().ifBlank { "--:--" }
        val thumbnail = sanitizeHttpsUrl(
            fetchJson.optString("thumbnail")
                .ifBlank { fetchJson.optString("img") }
                .ifBlank { fetchJson.optString("image") }
        )
        val audioUrl = sanitizeHttpsUrl(
            fetchJson.optString("audio_url")
                .ifBlank { fetchJson.optString("stream_url") }
                .ifBlank { fetchJson.optString("url") }
                .ifBlank { "$BHARIYA_BASE_URL/music/api/audio/$encodedId" }
        ) ?: return emptyList()

        return listOf(
            Track(
                id = "bhariya-${songId.hashCode().toUInt()}",
                title = title,
                artist = artist,
                album = album,
                durationLabel = duration,
                streamUrl = audioUrl,
                artSeed = songId.hashCode() and 0x7FFFFFFF,
                artworkUrl = thumbnail,
                source = MusicProvider.BHARIYA.id,
                remoteId = songId
            )
        )
    }

    // -- mohd-baquir-qureshi/music-api --------------------------------------

    private fun searchMusicApi(query: String, engine: MusicApiEngine): List<Track> {
        val url = "$MUSIC_API_BASE_URL/search?q=${encodeQuery(query)}&searchEngine=${encodeQuery(engine.queryValue)}"
        val root = JSONObject(getText(url))
        val arr = root.optJSONArray("response") ?: return emptyList()
        val list = mutableListOf<Track>()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val remoteId = item.optString("id").trim()
            val title = item.optString("title").trim()
            if (remoteId.isEmpty() || title.isEmpty()) continue
            val thumb = sanitizeHttpsUrl(
                item.optString("img").ifBlank { item.optString("image") }
            )
            val safeKey = remoteId.hashCode() and 0x7FFFFFFF
            list.add(
                Track(
                    id = "musicapi-${engine.queryValue}-$safeKey",
                    title = title,
                    artist = engine.label,
                    album = "Music API",
                    durationLabel = "Stream",
                    // Resolved lazily via /fetch?id=... when played or downloaded.
                    streamUrl = "",
                    artSeed = safeKey,
                    artworkUrl = thumb,
                    source = MusicProvider.MUSIC_API.id,
                    remoteId = remoteId
                )
            )
        }
        return list
    }

    // -- Networking helpers --------------------------------------------------

    private class HttpStatusException(val code: Int, val serverMessage: String? = null) :
        IllegalStateException(
            if (!serverMessage.isNullOrBlank()) "HTTP $code: $serverMessage" else "HTTP $code"
        )

    private fun getText(urlString: String): String {
        val safeUrl = sanitizeHttpsUrl(urlString)
            ?: throw IllegalArgumentException("Blocked non-HTTPS URL: $urlString")
        val conn = (URL(safeUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", "ShadowWave/1.0 (Android)")
        }
        return try {
            val code = conn.responseCode
            if (code !in 200..299) {
                val errBody = try {
                    conn.errorStream?.let { readStreamText(it) }.orEmpty()
                } catch (_: Exception) {
                    ""
                }
                throw HttpStatusException(code, extractErrorMessage(errBody))
            }
            readStreamText(conn.inputStream)
        } finally {
            conn.disconnect()
        }
    }

    private fun readStreamText(stream: InputStream): String =
        stream.use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            var total = 0
            while (true) {
                val read = input.read(buf)
                if (read < 0) break
                total += read
                if (total > MAX_RESPONSE_BYTES) {
                    throw IllegalStateException("Response exceeded size limit")
                }
                out.write(buf, 0, read)
            }
            out.toString(Charsets.UTF_8.name())
        }

    private fun extractErrorMessage(body: String): String? {
        val trimmed = body.trim()
        if (trimmed.isEmpty()) return null
        return try {
            val json = JSONObject(trimmed)
            val errObj = json.optJSONObject("error")
            errObj?.optString("message")?.takeIf { it.isNotBlank() }
                ?: json.optString("error_description").takeIf { it.isNotBlank() }
                ?: json.optString("error").takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            trimmed.take(120)
        }
    }

    private fun sanitizeHttpsUrl(raw: String?): String? {
        val value = raw?.trim().orEmpty()
        if (value.isEmpty()) return null
        return try {
            val uri = URI(value)
            if (uri.scheme.equals("https", ignoreCase = true) && !uri.host.isNullOrBlank()) {
                value
            } else {
                null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun encodeQuery(value: String): String =
        URLEncoder.encode(value, Charsets.UTF_8.name())

    private fun encodePathSegment(value: String): String =
        URLEncoder.encode(value, Charsets.UTF_8.name()).replace("+", "%20")

    private fun formatDurationMs(ms: Long): String {
        if (ms <= 0L) return "--:--"
        val totalSec = ms / 1000L
        return "%d:%02d".format(totalSec / 60L, totalSec % 60L)
    }

    private fun friendlyError(provider: MusicProvider, error: Exception): String {
        val detail = error.message?.takeIf { it.isNotBlank() } ?: error.javaClass.simpleName
        when (error) {
            is UnknownHostException ->
                return "No internet connection or ${provider.label} could not be reached. Check your connection and retry."
            is SocketTimeoutException ->
                return "${provider.label} timed out. Please try again in a moment."
            is ConnectException ->
                return "Could not connect to ${provider.label}. The server may be temporarily unavailable."
            is HttpStatusException -> {
                val serverDetail = error.serverMessage?.takeIf { it.isNotBlank() }?.let { ": $it" }.orEmpty()
                return when (provider) {
                    MusicProvider.YOUTUBE ->
                        "YouTube Data API error (HTTP ${error.code}$serverDetail). Check your Google OAuth connection."
                    MusicProvider.MASSIVEMUSIC ->
                        "MassiveMusic error (HTTP ${error.code}$serverDetail). Verify your MassiveMusic Secrets."
                    MusicProvider.BHARIYA ->
                        "BhariyaMusic server returned an error (HTTP ${error.code}$serverDetail). Try YouTube Music or iTunes (ytmdl)."
                    MusicProvider.MUSIC_API ->
                        "Music API (deprecated worker) returned an error (HTTP ${error.code}$serverDetail). Try YouTube Music or iTunes (ytmdl)."
                    MusicProvider.ITUNES ->
                        "iTunes search failed (HTTP ${error.code}$serverDetail). Please try again shortly."
                }
            }
        }
        return when (provider) {
            MusicProvider.YOUTUBE ->
                "YouTube search failed ($detail). Reconnect your YouTube account and try again."
            MusicProvider.MASSIVEMUSIC ->
                "MassiveMusic request failed ($detail). Verify MASSIVEMUSIC_CONSUMER_KEY and MASSIVEMUSIC_CONSUMER_SECRET in the Secrets panel."
            MusicProvider.BHARIYA ->
                "Could not reach BhariyaMusic server ($detail). Try YouTube Music or iTunes (ytmdl)."
            MusicProvider.MUSIC_API ->
                "Could not reach Music API (deprecated worker) ($detail). Try YouTube Music or iTunes (ytmdl)."
            MusicProvider.ITUNES ->
                "Search failed on iTunes ($detail). Check your internet connection and try again."
        }
    }
}
