package com.shadowwave.music.data

import android.util.Base64
import com.shadowwave.music.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import kotlin.math.abs

enum class MusicProvider(val id: String, val label: String, val subtitle: String) {
    SPOTIFY(
        id = "spotify",
        label = "Spotify",
        subtitle = "Spotify Web API catalog & HD cover art (uses matching preview if Spotify omits audio)"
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
 *  - Spotify Web API (Client Credentials via BuildConfig secrets)
 *  - iTunes Search API (one of deepjyoti30/ytmdl's keyless metadata providers)
 *  - BhariyaConnect/BhariyaMusic (/music/api/prepare, /fetch, /audio)
 *  - mohd-baquir-qureshi/music-api (/search, /fetch)
 *
 * No API keys are hardcoded; all URLs are validated to HTTPS only.
 */
object RemoteMusicRepository {

    private const val SPOTIFY_TOKEN_URL = "https://accounts.spotify.com/api/token"
    private const val SPOTIFY_API_BASE_URL = "https://api.spotify.com/v1"
    private const val ITUNES_BASE_URL = "https://itunes.apple.com"
    private const val BHARIYA_BASE_URL = "https://bhindi1.ddns.net"
    private const val MUSIC_API_BASE_URL = "https://musicapi.x007.workers.dev"

    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 15_000
    private const val MAX_RESPONSE_BYTES = 2 * 1024 * 1024

    @Volatile private var cachedSpotifyToken: String? = null
    @Volatile private var spotifyTokenExpiryMs: Long = 0L

    fun hasSpotifyCredentials(): Boolean {
        val id = BuildConfig.SPOTIFY_CLIENT_ID.trim()
        val secret = BuildConfig.SPOTIFY_CLIENT_SECRET.trim()
        return id.isNotEmpty() &&
            secret.isNotEmpty() &&
            id != "your_spotify_client_id" &&
            secret != "your_spotify_client_secret"
    }

    suspend fun search(
        provider: MusicProvider,
        query: String,
        engine: MusicApiEngine = MusicApiEngine.GAAMA
    ): RemoteSearchResult = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            return@withContext RemoteSearchResult.Error("Enter a song, artist, or album to search.")
        }
        try {
            val tracks = when (provider) {
                MusicProvider.SPOTIFY -> searchSpotify(trimmed)
                MusicProvider.ITUNES -> searchItunes(trimmed)
                MusicProvider.BHARIYA -> searchBhariya(trimmed)
                MusicProvider.MUSIC_API -> searchMusicApi(trimmed, engine)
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
     * Imports a curated batch of real tracks from Spotify (respecting the
     * Development Mode limit=10 cap per /v1/search request) or iTunes fallback.
     */
    suspend fun fetchStarterCatalog(
        provider: MusicProvider = if (hasSpotifyCredentials()) MusicProvider.SPOTIFY else MusicProvider.ITUNES
    ): RemoteSearchResult = withContext(Dispatchers.IO) {
        val queries = listOf("top hits", "bollywood hits", "lofi chill", "classic jazz")
        val collected = LinkedHashMap<String, Track>()
        var lastError: Exception? = null

        for (q in queries) {
            try {
                val batch = when (provider) {
                    MusicProvider.SPOTIFY -> searchSpotify(q)
                    MusicProvider.ITUNES -> searchItunes(q).take(10)
                    else -> searchItunes(q).take(10)
                }
                batch.forEach { collected.putIfAbsent(it.id, it) }
            } catch (e: Exception) {
                lastError = e
                // Fail fast on auth errors rather than repeating 4 failed requests.
                if (e.message?.contains("auth failed", ignoreCase = true) == true ||
                    e.message?.contains("Missing SPOTIFY", ignoreCase = true) == true
                ) {
                    break
                }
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
     * a secondary /fetch call (Music API) or omitted preview_url (Spotify).
     */
    suspend fun resolveStreamUrl(track: Track): String? = withContext(Dispatchers.IO) {
        if (track.streamUrl.startsWith("https://")) return@withContext track.streamUrl
        try {
            when (track.source) {
                MusicProvider.SPOTIFY.id -> {
                    val matchQuery = "${track.title} ${track.artist.substringBefore(",")}".trim()
                    searchItunes(matchQuery).firstOrNull()?.streamUrl
                }
                MusicProvider.MUSIC_API.id -> {
                    val remoteId = track.remoteId?.takeIf { it.isNotBlank() } ?: return@withContext null
                    val encodedId = encodeQuery(remoteId)
                    val json = JSONObject(getText("$MUSIC_API_BASE_URL/fetch?id=$encodedId"))
                    if (json.optInt("status", 200) !in 200..299) return@withContext null
                    val rawUrl = json.optString("response").trim()
                    sanitizeHttpsUrl(rawUrl)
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

    fun spotifyTrackUrl(track: Track): String? {
        if (track.source != MusicProvider.SPOTIFY.id) return null
        val id = track.remoteId?.trim()?.takeIf { it.isNotEmpty() && it.all { c -> c.isLetterOrDigit() } }
            ?: return null
        return "https://open.spotify.com/track/$id"
    }

    /**
     * Fetches real lyrics via LRCLIB (keyless public lyrics API, no sp_dc cookie required).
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

    // -- Spotify Web API (Client Credentials flow) ---------------------------

    private fun fetchSpotifyToken(forceRefresh: Boolean = false): String {
        val now = System.currentTimeMillis()
        val cached = cachedSpotifyToken
        if (!forceRefresh && !cached.isNullOrBlank() && now < spotifyTokenExpiryMs) {
            return cached
        }
        if (!hasSpotifyCredentials()) {
            throw IllegalStateException(
                "Missing SPOTIFY_CLIENT_ID / SPOTIFY_CLIENT_SECRET. Add them in the AI Studio Secrets panel."
            )
        }
        val rawCreds = "${BuildConfig.SPOTIFY_CLIENT_ID.trim()}:${BuildConfig.SPOTIFY_CLIENT_SECRET.trim()}"
        val basicAuth = Base64.encodeToString(rawCreds.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)

        val conn = (URL(SPOTIFY_TOKEN_URL).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            setRequestProperty("Authorization", "Basic $basicAuth")
            setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", "ShadowWave/1.0 (Android)")
        }
        return try {
            conn.outputStream.use { out ->
                out.write("grant_type=client_credentials".toByteArray(Charsets.UTF_8))
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                val detail = extractErrorMessage(readErrorBody(conn)) ?: "HTTP $code"
                throw IllegalStateException("Spotify auth failed: $detail")
            }
            val json = JSONObject(readBody(conn))
            val token = json.optString("access_token").trim()
            if (token.isEmpty()) throw IllegalStateException("Spotify returned an empty access token")
            val expiresInSec = json.optLong("expires_in", 3600L).coerceAtLeast(120L)
            cachedSpotifyToken = token
            spotifyTokenExpiryMs = now + (expiresInSec - 60L) * 1000L
            token
        } finally {
            conn.disconnect()
        }
    }

    private fun searchSpotify(query: String, retried: Boolean = false): List<Track> {
        val token = fetchSpotifyToken(forceRefresh = retried)
        // Spotify Development Mode enforces max limit=10 on /v1/search (higher values return HTTP 400).
        val cleanQuery = query.trim().take(100)
        val url = "$SPOTIFY_API_BASE_URL/search?q=${encodeQuery(cleanQuery)}&type=track&limit=10"
        val body = try {
            getText(url, bearerToken = token)
        } catch (e: HttpStatusException) {
            if (e.code == 401 && !retried) {
                cachedSpotifyToken = null
                return searchSpotify(query, retried = true)
            }
            throw e
        }
        val items = JSONObject(body)
            .optJSONObject("tracks")
            ?.optJSONArray("items")
            ?: return emptyList()

        val list = mutableListOf<Track>()
        for (i in 0 until items.length()) {
            val item = items.optJSONObject(i) ?: continue
            val spotifyId = item.optString("id").trim()
            val title = item.optString("name").trim()
            if (spotifyId.isEmpty() || title.isEmpty()) continue

            val artistsArr = item.optJSONArray("artists")
            val artist = buildString {
                if (artistsArr != null) {
                    for (j in 0 until artistsArr.length()) {
                        val name = artistsArr.optJSONObject(j)?.optString("name")?.trim().orEmpty()
                        if (name.isNotEmpty()) {
                            if (isNotEmpty()) append(", ")
                            append(name)
                        }
                    }
                }
            }.ifBlank { "Unknown artist" }

            val albumObj = item.optJSONObject("album")
            val album = albumObj?.optString("name")?.trim().orEmpty().ifBlank { "Single" }
            val imagesArr = albumObj?.optJSONArray("images")
            val artwork = if (imagesArr != null && imagesArr.length() > 0) {
                sanitizeHttpsUrl(imagesArr.optJSONObject(0)?.optString("url"))
            } else {
                null
            }
            val durationMs = item.optLong("duration_ms", 0L)
            // Note: Spotify often returns null preview_url for newer developer apps.
            // Blank streamUrl is lazily matched via iTunes when the user hits Play.
            val previewUrl = if (item.isNull("preview_url")) {
                ""
            } else {
                sanitizeHttpsUrl(item.optString("preview_url")) ?: ""
            }

            list.add(
                Track(
                    id = "spotify-$spotifyId",
                    title = title,
                    artist = artist,
                    album = album,
                    durationLabel = formatDurationMs(durationMs),
                    streamUrl = previewUrl,
                    artSeed = abs("$spotifyId$title".hashCode()),
                    artworkUrl = artwork,
                    source = MusicProvider.SPOTIFY.id,
                    remoteId = spotifyId
                )
            )
        }
        return list
    }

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
                    artSeed = abs("$trackId$title".hashCode()),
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
                artSeed = abs(songId.hashCode()),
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
            val safeKey = abs(remoteId.hashCode())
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

    private fun getText(urlString: String, bearerToken: String? = null): String {
        val safeUrl = sanitizeHttpsUrl(urlString)
            ?: throw IllegalArgumentException("Blocked non-HTTPS URL: $urlString")
        val conn = (URL(safeUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", "ShadowWave/1.0 (Android)")
            if (!bearerToken.isNullOrBlank()) {
                setRequestProperty("Authorization", "Bearer $bearerToken")
            }
        }
        return try {
            val code = conn.responseCode
            if (code !in 200..299) {
                throw HttpStatusException(code, extractErrorMessage(readErrorBody(conn)))
            }
            readBody(conn)
        } finally {
            conn.disconnect()
        }
    }

    private fun readBody(conn: HttpURLConnection): String =
        readStreamText(conn.inputStream)

    private fun readErrorBody(conn: HttpURLConnection): String =
        try {
            conn.errorStream?.let { readStreamText(it) }.orEmpty()
        } catch (_: Exception) {
            ""
        }

    private fun readStreamText(stream: java.io.InputStream): String =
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
        return when (provider) {
            MusicProvider.SPOTIFY ->
                "Spotify search failed ($detail). Verify SPOTIFY_CLIENT_ID and SPOTIFY_CLIENT_SECRET in the Secrets panel."
            MusicProvider.BHARIYA ->
                "Could not reach BhariyaMusic demo server ($detail). Try Spotify or iTunes (ytmdl)."
            MusicProvider.MUSIC_API ->
                "Could not reach Music API (deprecated worker) ($detail). Try Spotify or iTunes (ytmdl)."
            MusicProvider.ITUNES ->
                "Search failed on iTunes ($detail). Check your internet connection and try again."
        }
    }
}
