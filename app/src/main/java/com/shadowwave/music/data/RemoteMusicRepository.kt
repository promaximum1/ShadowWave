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
    AUDIUS(
        id = "audius",
        label = "Audius",
        subtitle = "Full-song streaming from independent artists via the open Audius API"
    ),
    YOUTUBE(
        id = "youtube",
        label = "YouTube Music",
        subtitle = "YouTube Data API v3 search, playlists & add-by-videoId (Google OAuth). In-app audio is a matched 30s preview; open in YouTube Music for the full song."
    ),
    ITUNES(
        id = "itunes",
        label = "iTunes",
        subtitle = "Metadata, artwork & 30s audio previews via the iTunes Search API"
    )
}

sealed interface RemoteSearchResult {
    data class Success(val tracks: List<Track>) : RemoteSearchResult
    data class Error(val message: String) : RemoteSearchResult
}

/**
 * Lawful remote sources only:
 *  - YouTube Data API v3 (official, via YouTubeMusicRepository + Google OAuth)
 *    for search/playlists. It provides no audio stream, so in-app playback
 *    uses a verified iTunes preview match and full songs open in YouTube Music.
 *  - iTunes Search API (keyless metadata, artwork and 30s previews).
 *  - Audius open API (full-song streaming of independent artists; only an
 *    app_name identifier is sent, no secret or bearer token in the app).
 *
 * Unofficial full-song providers were removed: they streamed/downloaded
 * protected music without a licence and sent queries to unknown servers.
 * Full-track playback/downloads need a licensed catalog (for example the
 * user's own backend) signing requests server-side; no API secret belongs
 * in the APK.
 */
object RemoteMusicRepository {

    private const val ITUNES_BASE_URL = "https://itunes.apple.com"
    private const val AUDIUS_BASE_URL = "https://api.audius.co/v1"
    private const val AUDIUS_APP_NAME = "ShadowWave"

    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 15_000
    private const val MAX_RESPONSE_BYTES = 2 * 1024 * 1024

    suspend fun search(
        provider: MusicProvider,
        query: String
    ): RemoteSearchResult = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            return@withContext RemoteSearchResult.Error("Enter a song, artist, or album to search.")
        }
        if (provider == MusicProvider.YOUTUBE) {
            return@withContext YouTubeMusicRepository.searchTracks(trimmed)
        }
        try {
            val tracks = if (provider == MusicProvider.AUDIUS) {
                searchAudius(trimmed)
            } else {
                searchItunes(trimmed)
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
     * Starter catalog from YouTube Music (default) or iTunes fallback.
     */
    suspend fun fetchStarterCatalog(
        provider: MusicProvider = MusicProvider.YOUTUBE
    ): RemoteSearchResult = withContext(Dispatchers.IO) {
        if (provider == MusicProvider.YOUTUBE) {
            return@withContext YouTubeMusicRepository.fetchStarterCatalog()
        }
        if (provider == MusicProvider.AUDIUS) {
            return@withContext try {
                val tracks = fetchAudiusTrending()
                if (tracks.isEmpty()) {
                    RemoteSearchResult.Error("No trending tracks returned by Audius.")
                } else {
                    Catalog.registerTracks(tracks)
                    RemoteSearchResult.Success(tracks)
                }
            } catch (e: Exception) {
                RemoteSearchResult.Error(friendlyError(provider, e))
            }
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
     * Resolves a playable HTTPS preview URL. For YouTube tracks this is a
     * *verified* iTunes match: the candidate title must substantially match
     * the cleaned YouTube title and the artist must match the channel/title,
     * otherwise nothing is returned instead of playing the wrong song.
     */
    suspend fun resolveStreamUrl(track: Track): String? = withContext(Dispatchers.IO) {
        sanitizeHttpsUrl(track.streamUrl)?.let { return@withContext it }
        try {
            when (track.source) {
                MusicProvider.YOUTUBE.id -> findVerifiedPreview(track)?.streamUrl
                else -> sanitizeHttpsUrl(track.streamUrl)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun findVerifiedPreview(track: Track): Track? {
        val cleanTitle = cleanYouTubeTitle(track.title)
        if (cleanTitle.isBlank()) return null
        val channel = track.artist.substringBefore(",").trim()
        val query = listOf(cleanTitle, channel.removeSuffix("- Topic").trim())
            .filter { it.isNotBlank() }
            .joinToString(" ")
        val candidates = searchItunes(query)
        return candidates
            .map { it to matchScore(cleanTitle, channel, it) }
            .filter { (_, score) -> score >= MIN_MATCH_SCORE }
            .maxByOrNull { (_, score) -> score }
            ?.first
    }

    private const val MIN_MATCH_SCORE = 0.65

    /** 0..1 similarity: title overlap weighted most, artist must also agree. */
    private fun matchScore(cleanTitle: String, channel: String, candidate: Track): Double {
        val titleScore = tokenOverlap(normalize(cleanTitle), normalize(candidate.title))
        if (titleScore < 0.6) return 0.0
        val channelNorm = normalize(channel.removeSuffix("- Topic"))
        val artistNorm = normalize(candidate.artist)
        val artistScore = when {
            channelNorm.isBlank() -> 0.5
            channelNorm == artistNorm -> 1.0
            channelNorm.contains(artistNorm) || artistNorm.contains(channelNorm) -> 0.9
            else -> tokenOverlap(channelNorm, artistNorm)
        }
        // The artist often appears inside the YouTube title itself
        // ("Artist - Song (Official Video)"), which cleanYouTubeTitle keeps.
        val artistInTitle = if (artistNorm.isNotBlank() &&
            normalize(cleanTitle).contains(artistNorm)
        ) 0.9 else 0.0
        val bestArtist = maxOf(artistScore, artistInTitle)
        if (bestArtist < 0.4) return 0.0
        return titleScore * 0.7 + bestArtist * 0.3
    }

    private fun cleanYouTubeTitle(raw: String): String =
        raw.replace(Regex("\\[[^]]*]"), " ")
            .replace(
                Regex(
                    "\\((?i)[^)]*(official|video|audio|lyrics?|visualizer|hd|4k|remaster)[^)]*\\)"
                ),
                " "
            )
            .replace(Regex("(?i)\\b(official\\s+)?(music\\s+)?(video|audio|lyrics?|visualizer)\\b"), " ")
            .replace(Regex("\\s+"), " ")
            .trim(' ', '-', '|')

    private fun normalize(value: String): String =
        value.lowercase()
            .replace(Regex("[^a-z0-9 ]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

    private fun tokenOverlap(a: String, b: String): Double {
        val aTokens = a.split(' ').filter { it.isNotBlank() }.toSet()
        val bTokens = b.split(' ').filter { it.isNotBlank() }.toSet()
        if (aTokens.isEmpty() || bTokens.isEmpty()) return 0.0
        val shared = aTokens.intersect(bTokens).size
        return shared.toDouble() / maxOf(aTokens.size, bTokens.size)
    }

    sealed interface LyricsResult {
        data class Found(val text: String, val synced: Boolean) : LyricsResult
        data class Missing(val message: String) : LyricsResult
    }

    /**
     * Fetches lyrics via LRCLIB (keyless public lyrics API).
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

    // -- iTunes Search API ---------------------------------------------------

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


    // -- Audius open API -------------------------------------------------------
    // Full-song streaming for independent artists. Requests carry only the
    // public app_name identifier; the account bearer token is a server-side
    // secret and must never ship in the app, repo, or chat.

    private fun searchAudius(query: String): List<Track> {
        val url = "$AUDIUS_BASE_URL/tracks/search?query=${encodeQuery(query)}" +
            "&app_name=$AUDIUS_APP_NAME"
        return parseAudiusTracks(getText(url))
    }

    private fun fetchAudiusTrending(): List<Track> {
        val url = "$AUDIUS_BASE_URL/tracks/trending?app_name=$AUDIUS_APP_NAME"
        return parseAudiusTracks(getText(url))
    }

    private fun parseAudiusTracks(body: String): List<Track> {
        val data = JSONObject(body).optJSONArray("data") ?: return emptyList()
        val list = mutableListOf<Track>()
        for (i in 0 until data.length()) {
            val item = data.optJSONObject(i) ?: continue
            if (!item.optBoolean("is_streamable", false)) continue
            val remoteId = item.optString("id").trim()
            val title = item.optString("title").trim()
            if (remoteId.isEmpty() || title.isEmpty()) continue
            val artist = item.optJSONObject("user")?.optString("name")?.trim()
                ?.takeIf { it.isNotBlank() } ?: "Unknown artist"
            val artwork = sanitizeHttpsUrl(
                item.optJSONObject("artwork")?.optString("480x480")
            )
            val durationSec = item.optLong("duration", 0L)
            list.add(
                Track(
                    id = "audius-$remoteId",
                    title = title,
                    artist = artist,
                    album = item.optString("genre").trim().ifBlank { "Audius" },
                    durationLabel = formatDurationMs(durationSec * 1000L),
                    // Stable stream endpoint; ExoPlayer follows the redirect
                    // to the signed audio URL, so nothing expiring is stored.
                    streamUrl = "$AUDIUS_BASE_URL/tracks/$remoteId/stream" +
                        "?app_name=$AUDIUS_APP_NAME",
                    artSeed = "$remoteId$title".hashCode() and 0x7FFFFFFF,
                    artworkUrl = artwork,
                    source = MusicProvider.AUDIUS.id,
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
            ?: throw IllegalArgumentException("Blocked non-HTTPS URL")
        val conn = (URL(safeUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", "ShadowWave/1.1 (Android)")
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

    private fun formatDurationMs(ms: Long): String {
        if (ms <= 0L) return "--:--"
        val totalSec = ms / 1000L
        return "%d:%02d".format(totalSec / 60L, totalSec % 60L)
    }

    private fun friendlyError(provider: MusicProvider, error: Exception): String {
        val detail = error.message?.takeIf { it.isNotBlank() } ?: error.javaClass.simpleName
        return when (error) {
            is UnknownHostException ->
                "No internet connection or ${provider.label} could not be reached. Check your connection and retry."
            is SocketTimeoutException ->
                "${provider.label} timed out. Please try again in a moment."
            is ConnectException ->
                "Could not connect to ${provider.label}. The server may be temporarily unavailable."
            is HttpStatusException -> {
                val serverDetail = error.serverMessage?.takeIf { it.isNotBlank() }
                    ?.let { ": $it" }.orEmpty()
                "${provider.label} error (HTTP ${error.code}$serverDetail). Please try again shortly."
            }
            else -> "Search failed on ${provider.label} ($detail). Check your internet connection and try again."
        }
    }
}
