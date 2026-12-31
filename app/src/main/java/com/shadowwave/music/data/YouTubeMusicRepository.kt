package com.shadowwave.music.data

import android.text.Html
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

data class YouTubePlaylist(
    val id: String,
    val title: String,
    val description: String,
    val itemCount: Int = 0,
    val thumbnailUrl: String? = null
)

data class YouTubeQuickWorkflowResult(
    val playlist: YouTubePlaylist,
    val addedTrack: Track
)

sealed interface YouTubeResult<out T> {
    data class Success<T>(val data: T) : YouTubeResult<T>
    data class Error(val message: String, val needsReauth: Boolean = false) : YouTubeResult<Nothing>
}

/**
 * Native Android/Kotlin equivalent of the ytmusicapi workflow using the official
 * YouTube Data API v3 authenticated via Google OAuth 2.0 (in-memory Bearer token).
 *
 * Maps directly to:
 *   - searchTracks(query)           <-> yt.search(query)
 *   - createPlaylist(title, desc)   <-> yt.create_playlist(title, desc)
 *   - addPlaylistItem(pid, videoId) <-> yt.add_playlist_items(pid, [videoId])
 *   - listMyPlaylists()             <-> yt.get_library_playlists()
 */
object YouTubeMusicRepository {

    const val YOUTUBE_SCOPE = "https://www.googleapis.com/auth/youtube"
    private const val API_BASE_URL = "https://www.googleapis.com/youtube/v3"
    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 15_000
    private const val MAX_RESPONSE_BYTES = 2 * 1024 * 1024
    private const val MAX_TITLE_LENGTH = 150
    private const val MAX_DESCRIPTION_LENGTH = 5000

    private val SAFE_ID_REGEX = Regex("^[A-Za-z0-9_-]{3,128}$")
    private val ALLOWED_PRIVACY = setOf("private", "unlisted", "public")

    // Kept strictly in memory — never written to disk, preferences, or logs.
    @Volatile
    private var accessToken: String? = null

    fun setAccessToken(token: String?) {
        accessToken = token?.trim()?.takeIf { it.isNotEmpty() }
    }

    fun isConnected(): Boolean = !accessToken.isNullOrBlank()

    fun clearToken() {
        accessToken = null
    }

    fun youtubeMusicVideoUrl(track: Track): String? {
        if (track.source != MusicProvider.YOUTUBE.id) return null
        val videoId = track.remoteId?.trim()?.takeIf { SAFE_ID_REGEX.matches(it) } ?: return null
        return "https://music.youtube.com/watch?v=$videoId"
    }

    fun youtubeMusicPlaylistUrl(playlistId: String): String? {
        val safeId = playlistId.trim().takeIf { SAFE_ID_REGEX.matches(it) } ?: return null
        return "https://music.youtube.com/playlist?list=$safeId"
    }

    suspend fun searchTracks(query: String, maxResults: Int = 15): RemoteSearchResult =
        withContext(Dispatchers.IO) {
            val token = accessToken
            if (token.isNullOrBlank()) {
                return@withContext RemoteSearchResult.Error(
                    "Connect your YouTube account with Google OAuth to search YouTube Music."
                )
            }
            val cleanQuery = query.trim().take(120)
            if (cleanQuery.isEmpty()) {
                return@withContext RemoteSearchResult.Error("Enter a song, artist, or album to search.")
            }
            val limit = maxResults.coerceIn(1, 25)
            val url = "$API_BASE_URL/search?part=snippet&type=video&videoCategoryId=10" +
                "&maxResults=$limit&q=${encodeQuery(cleanQuery)}"
            try {
                val root = JSONObject(request("GET", url, token))
                val items = root.optJSONArray("items")
                    ?: return@withContext RemoteSearchResult.Error(
                        "No YouTube Music results found for \"$cleanQuery\"."
                    )
                val list = mutableListOf<Track>()
                for (i in 0 until items.length()) {
                    val item = items.optJSONObject(i) ?: continue
                    val videoId = item.optJSONObject("id")?.optString("videoId")?.trim().orEmpty()
                    if (!SAFE_ID_REGEX.matches(videoId)) continue
                    val snippet = item.optJSONObject("snippet") ?: continue
                    val rawTitle = snippet.optString("title").trim()
                    if (rawTitle.isEmpty()) continue
                    val title = decodeHtml(rawTitle)
                    val channel = decodeHtml(snippet.optString("channelTitle").trim())
                        .ifBlank { "YouTube Music" }
                    val thumbs = snippet.optJSONObject("thumbnails")
                    val artworkUrl = sanitizeHttpsUrl(
                        thumbs?.optJSONObject("high")?.optString("url")
                            ?.ifBlank { null }
                            ?: thumbs?.optJSONObject("medium")?.optString("url")
                                ?.ifBlank { null }
                            ?: thumbs?.optJSONObject("default")?.optString("url")
                    )
                    list.add(
                        Track(
                            id = "yt-$videoId",
                            title = title,
                            artist = channel,
                            album = "YouTube Music",
                            durationLabel = "YT Music",
                            // Preview audio resolves lazily via iTunes when played inside ShadowWave;
                            // users can also open the full song directly in YouTube Music.
                            streamUrl = "",
                            artSeed = videoId.hashCode() and 0x7FFFFFFF,
                            artworkUrl = artworkUrl,
                            source = MusicProvider.YOUTUBE.id,
                            remoteId = videoId
                        )
                    )
                }
                if (list.isEmpty()) {
                    RemoteSearchResult.Error("No YouTube Music tracks found for \"$cleanQuery\".")
                } else {
                    Catalog.registerTracks(list)
                    RemoteSearchResult.Success(list)
                }
            } catch (e: Exception) {
                if (e is HttpStatusException && e.code == 401) clearToken()
                RemoteSearchResult.Error(friendlyYouTubeError(e))
            }
        }

    suspend fun listMyPlaylists(): YouTubeResult<List<YouTubePlaylist>> =
        withContext(Dispatchers.IO) {
            val token = accessToken
                ?: return@withContext YouTubeResult.Error(
                    "Connect your YouTube account first.",
                    needsReauth = true
                )
            val url = "$API_BASE_URL/playlists?part=snippet,contentDetails&mine=true&maxResults=25"
            try {
                val root = JSONObject(request("GET", url, token))
                val items = root.optJSONArray("items")
                val list = mutableListOf<YouTubePlaylist>()
                if (items != null) {
                    for (i in 0 until items.length()) {
                        val item = items.optJSONObject(i) ?: continue
                        val id = item.optString("id").trim()
                        if (!SAFE_ID_REGEX.matches(id)) continue
                        val snippet = item.optJSONObject("snippet")
                        val title = decodeHtml(snippet?.optString("title")?.trim().orEmpty())
                            .ifBlank { "Untitled playlist" }
                        val desc = decodeHtml(snippet?.optString("description")?.trim().orEmpty())
                        val count = item.optJSONObject("contentDetails")?.optInt("itemCount", 0) ?: 0
                        val thumbs = snippet?.optJSONObject("thumbnails")
                        val art = sanitizeHttpsUrl(
                            thumbs?.optJSONObject("high")?.optString("url")?.ifBlank { null }
                                ?: thumbs?.optJSONObject("medium")?.optString("url")?.ifBlank { null }
                                ?: thumbs?.optJSONObject("default")?.optString("url")
                        )
                        list.add(
                            YouTubePlaylist(
                                id = id,
                                title = title,
                                description = desc,
                                itemCount = count,
                                thumbnailUrl = art
                            )
                        )
                    }
                }
                YouTubeResult.Success(list)
            } catch (e: Exception) {
                val reauth = e is HttpStatusException && e.code == 401
                if (reauth) clearToken()
                YouTubeResult.Error(friendlyYouTubeError(e), needsReauth = reauth)
            }
        }

    /**
     * Extracts real music tracks from YouTube Music across a few popular music queries
     * so connecting YouTube immediately populates ShadowWave's Home screen.
     */
    suspend fun fetchStarterCatalog(): RemoteSearchResult = withContext(Dispatchers.IO) {
        if (accessToken.isNullOrBlank()) {
            return@withContext RemoteSearchResult.Error(
                "Connect your YouTube account with Google OAuth to extract YouTube Music songs."
            )
        }
        val queries = listOf("top music hits", "lofi chill beats", "pop hits official")
        val collected = LinkedHashMap<String, Track>()
        var lastError: String? = null

        for (q in queries) {
            when (val res = searchTracks(q, maxResults = 10)) {
                is RemoteSearchResult.Success -> {
                    res.tracks.forEach { collected.putIfAbsent(it.id, it) }
                }
                is RemoteSearchResult.Error -> {
                    lastError = res.message
                    if (res.message.contains("expired", ignoreCase = true) ||
                        res.message.contains("access denied", ignoreCase = true) ||
                        res.message.contains("Connect your YouTube", ignoreCase = true)
                    ) {
                        break
                    }
                }
            }
        }

        if (collected.isEmpty()) {
            RemoteSearchResult.Error(lastError ?: "Could not extract tracks from YouTube Music.")
        } else {
            val tracks = collected.values.toList()
            Catalog.registerTracks(tracks)
            RemoteSearchResult.Success(tracks)
        }
    }

    /**
     * Extracts songs inside one of the user's YouTube playlists using playlistItems.list.
     */
    suspend fun fetchPlaylistItems(
        playlistId: String,
        maxResults: Int = 50
    ): YouTubeResult<List<Track>> = withContext(Dispatchers.IO) {
        val token = accessToken
            ?: return@withContext YouTubeResult.Error(
                "Connect your YouTube account first.",
                needsReauth = true
            )
        val safePlaylistId = playlistId.trim()
        if (!SAFE_ID_REGEX.matches(safePlaylistId)) {
            return@withContext YouTubeResult.Error("Invalid YouTube playlist ID.")
        }
        val limit = maxResults.coerceIn(1, 50)
        val url = "$API_BASE_URL/playlistItems?part=snippet&playlistId=$safePlaylistId&maxResults=$limit"
        try {
            val root = JSONObject(request("GET", url, token))
            val items = root.optJSONArray("items")
            val list = mutableListOf<Track>()
            if (items != null) {
                for (i in 0 until items.length()) {
                    val item = items.optJSONObject(i) ?: continue
                    val snippet = item.optJSONObject("snippet") ?: continue
                    val videoId = snippet.optJSONObject("resourceId")
                        ?.optString("videoId")?.trim().orEmpty()
                    if (!SAFE_ID_REGEX.matches(videoId)) continue
                    val rawTitle = snippet.optString("title").trim()
                    if (rawTitle.isEmpty() || rawTitle.equals("Deleted video", ignoreCase = true) ||
                        rawTitle.equals("Private video", ignoreCase = true)
                    ) {
                        continue
                    }
                    val title = decodeHtml(rawTitle)
                    val channel = decodeHtml(
                        snippet.optString("videoOwnerChannelTitle")
                            .ifBlank { snippet.optString("channelTitle") }
                            .trim()
                    ).ifBlank { "YouTube Music" }
                    val thumbs = snippet.optJSONObject("thumbnails")
                    val artworkUrl = sanitizeHttpsUrl(
                        thumbs?.optJSONObject("high")?.optString("url")?.ifBlank { null }
                            ?: thumbs?.optJSONObject("medium")?.optString("url")?.ifBlank { null }
                            ?: thumbs?.optJSONObject("default")?.optString("url")
                    )
                    list.add(
                        Track(
                            id = "yt-$videoId",
                            title = title,
                            artist = channel,
                            album = "YouTube Playlist",
                            durationLabel = "YT Music",
                            streamUrl = "",
                            artSeed = videoId.hashCode() and 0x7FFFFFFF,
                            artworkUrl = artworkUrl,
                            source = MusicProvider.YOUTUBE.id,
                            remoteId = videoId
                        )
                    )
                }
            }
            if (list.isNotEmpty()) Catalog.registerTracks(list)
            YouTubeResult.Success(list)
        } catch (e: Exception) {
            val reauth = e is HttpStatusException && e.code == 401
            if (reauth) clearToken()
            YouTubeResult.Error(friendlyYouTubeError(e), needsReauth = reauth)
        }
    }

    suspend fun createPlaylist(
        title: String,
        description: String,
        privacyStatus: String = "private"
    ): YouTubeResult<YouTubePlaylist> = withContext(Dispatchers.IO) {
        val token = accessToken
            ?: return@withContext YouTubeResult.Error(
                "Connect your YouTube account first.",
                needsReauth = true
            )
        val cleanTitle = title.trim().take(MAX_TITLE_LENGTH)
        if (cleanTitle.isEmpty()) {
            return@withContext YouTubeResult.Error("Playlist title cannot be empty.")
        }
        val cleanDesc = description.trim().take(MAX_DESCRIPTION_LENGTH)
        val safePrivacy = privacyStatus.lowercase().takeIf { it in ALLOWED_PRIVACY } ?: "private"

        val payload = JSONObject().apply {
            put("snippet", JSONObject().apply {
                put("title", cleanTitle)
                put("description", cleanDesc)
            })
            put("status", JSONObject().apply {
                put("privacyStatus", safePrivacy)
            })
        }
        try {
            val body = request(
                method = "POST",
                urlString = "$API_BASE_URL/playlists?part=snippet,status",
                bearerToken = token,
                jsonBody = payload.toString()
            )
            val json = JSONObject(body)
            val id = json.optString("id").trim()
            if (!SAFE_ID_REGEX.matches(id)) {
                return@withContext YouTubeResult.Error("YouTube did not return a valid playlist ID.")
            }
            YouTubeResult.Success(
                YouTubePlaylist(
                    id = id,
                    title = cleanTitle,
                    description = cleanDesc,
                    itemCount = 0
                )
            )
        } catch (e: Exception) {
            val reauth = e is HttpStatusException && e.code == 401
            if (reauth) clearToken()
            YouTubeResult.Error(friendlyYouTubeError(e), needsReauth = reauth)
        }
    }

    suspend fun addPlaylistItem(
        playlistId: String,
        videoId: String
    ): YouTubeResult<String> = withContext(Dispatchers.IO) {
        val token = accessToken
            ?: return@withContext YouTubeResult.Error(
                "Connect your YouTube account first.",
                needsReauth = true
            )
        val safePlaylistId = playlistId.trim()
        val safeVideoId = videoId.trim()
        if (!SAFE_ID_REGEX.matches(safePlaylistId)) {
            return@withContext YouTubeResult.Error("Invalid YouTube playlist ID.")
        }
        if (!SAFE_ID_REGEX.matches(safeVideoId)) {
            return@withContext YouTubeResult.Error("Invalid YouTube video ID.")
        }

        val payload = JSONObject().apply {
            put("snippet", JSONObject().apply {
                put("playlistId", safePlaylistId)
                put("resourceId", JSONObject().apply {
                    put("kind", "youtube#video")
                    put("videoId", safeVideoId)
                })
            })
        }
        try {
            val body = request(
                method = "POST",
                urlString = "$API_BASE_URL/playlistItems?part=snippet",
                bearerToken = token,
                jsonBody = payload.toString()
            )
            val itemId = JSONObject(body).optString("id").trim()
            YouTubeResult.Success(itemId)
        } catch (e: Exception) {
            val reauth = e is HttpStatusException && e.code == 401
            if (reauth) clearToken()
            YouTubeResult.Error(friendlyYouTubeError(e), needsReauth = reauth)
        }
    }

    /**
     * Runs the exact workflow requested:
     *   1. Search YouTube Music for [searchQuery]
     *   2. Create playlist ([playlistTitle], [playlistDescription])
     *   3. Add the first matching track's videoId to that playlist
     *
     * Searches first so we never create an empty orphan playlist if the search fails.
     */
    suspend fun createPlaylistAndAddFirstMatch(
        playlistTitle: String,
        playlistDescription: String,
        searchQuery: String
    ): YouTubeResult<YouTubeQuickWorkflowResult> {
        val searchRes = searchTracks(searchQuery, maxResults = 5)
        val firstTrack = when (searchRes) {
            is RemoteSearchResult.Success -> searchRes.tracks.firstOrNull()
            is RemoteSearchResult.Error -> {
                val reauth = searchRes.message.contains("expired", ignoreCase = true) ||
                    searchRes.message.contains("Connect your YouTube", ignoreCase = true)
                return YouTubeResult.Error(searchRes.message, needsReauth = reauth)
            }
        } ?: return YouTubeResult.Error("No YouTube Music song found for \"$searchQuery\".")

        val videoId = firstTrack.remoteId
            ?: return YouTubeResult.Error("First search result did not include a videoId.")

        val playlist = when (val created = createPlaylist(playlistTitle, playlistDescription)) {
            is YouTubeResult.Success -> created.data
            is YouTubeResult.Error -> return created
        }

        return when (val added = addPlaylistItem(playlist.id, videoId)) {
            is YouTubeResult.Success -> YouTubeResult.Success(
                YouTubeQuickWorkflowResult(
                    playlist = playlist.copy(itemCount = 1, thumbnailUrl = firstTrack.artworkUrl),
                    addedTrack = firstTrack
                )
            )
            is YouTubeResult.Error -> YouTubeResult.Error(
                "Created playlist \"${playlist.title}\", but could not add \"${firstTrack.title}\": ${added.message}",
                needsReauth = added.needsReauth
            )
        }
    }

    // -- Networking helpers --------------------------------------------------

    private class HttpStatusException(val code: Int, val serverMessage: String? = null) :
        IllegalStateException(
            if (!serverMessage.isNullOrBlank()) "HTTP $code: $serverMessage" else "HTTP $code"
        )

    private fun request(
        method: String,
        urlString: String,
        bearerToken: String,
        jsonBody: String? = null
    ): String {
        val safeUrl = sanitizeHttpsUrl(urlString)
            ?: throw IllegalArgumentException("Blocked non-HTTPS URL")
        val conn = (URL(safeUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            setRequestProperty("Accept", "application/json")
            setRequestProperty("Authorization", "Bearer $bearerToken")
            setRequestProperty("User-Agent", "ShadowWave/1.0 (Android)")
            if (jsonBody != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            }
        }
        return try {
            if (jsonBody != null) {
                conn.outputStream.use { out ->
                    out.write(jsonBody.toByteArray(Charsets.UTF_8))
                }
            }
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
            json.optJSONObject("error")?.optString("message")?.takeIf { it.isNotBlank() }
                ?: json.optString("error_description").takeIf { it.isNotBlank() }
                ?: json.optString("error").takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            trimmed.take(140)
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

    private fun decodeHtml(raw: String): String =
        Html.fromHtml(raw, Html.FROM_HTML_MODE_LEGACY).toString()

    private fun encodeQuery(value: String): String =
        URLEncoder.encode(value, Charsets.UTF_8.name())

    private fun friendlyYouTubeError(error: Exception): String = when (error) {
        is UnknownHostException ->
            "No internet connection or YouTube API could not be reached. Check your connection and retry."
        is SocketTimeoutException ->
            "YouTube request timed out. Please try again."
        is ConnectException ->
            "Could not connect to YouTube API. Try again shortly."
        is HttpStatusException -> {
            val detail = error.serverMessage?.takeIf { it.isNotBlank() }?.let { ": $it" }.orEmpty()
            when (error.code) {
                401 -> "YouTube authorization expired (HTTP 401). Please reconnect your YouTube account."
                403 -> "YouTube Data API access denied (HTTP 403$detail). Make sure YouTube Data API v3 is enabled in Google Cloud for this project and quota is available."
                404 -> "YouTube resource not found (HTTP 404$detail)."
                429 -> "YouTube API rate limit reached (HTTP 429). Please wait and retry."
                in 500..599 -> "YouTube servers are temporarily unavailable (HTTP ${error.code}). Try again shortly."
                else -> "YouTube API error (HTTP ${error.code}$detail)."
            }
        }
        else -> "YouTube request failed (${error.message ?: error.javaClass.simpleName})."
    }
}
