package com.shadowwave.music.data

import android.util.Base64
import com.shadowwave.music.BuildConfig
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
import java.security.SecureRandom
import java.util.TreeMap
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * MassiveMusic (formerly 7digital) REST API client using 2-legged OAuth 1.0a (HMAC-SHA1).
 *
 * Credentials are injected at build time from the AI Studio Secrets panel via BuildConfig:
 *   - MASSIVEMUSIC_CONSUMER_KEY
 *   - MASSIVEMUSIC_CONSUMER_SECRET
 *   - MASSIVEMUSIC_COUNTRY (optional ISO-2 code, defaults to "US")
 *
 * Note: Embedding an OAuth consumer secret in an Android APK is suitable for prototyping only.
 * For production apps, sign requests on a trusted backend server.
 */
object MassiveMusicRepository {

    private const val API_BASE_URL = "https://api.7digital.com/1.2"
    private const val STREAM_BASE_URL = "https://stream.svc.7digital.net/stream/catalogue"
    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 15_000
    private const val MAX_RESPONSE_BYTES = 2 * 1024 * 1024
    private const val OAUTH_SIG_METHOD = "HMAC-SHA1"
    private const val OAUTH_VERSION = "1.0"

    private val SAFE_TRACK_ID_REGEX = Regex("^[0-9]{1,20}$")
    private val COUNTRY_REGEX = Regex("^[A-Za-z]{2}$")
    private val secureRandom = SecureRandom()

    fun hasCredentials(): Boolean {
        val key = BuildConfig.MASSIVEMUSIC_CONSUMER_KEY.trim()
        val secret = BuildConfig.MASSIVEMUSIC_CONSUMER_SECRET.trim()
        return key.isNotEmpty() &&
            secret.isNotEmpty() &&
            key != "your_massivemusic_consumer_key" &&
            secret != "your_massivemusic_consumer_secret"
    }

    fun getCountry(): String {
        val raw = BuildConfig.MASSIVEMUSIC_COUNTRY.trim().uppercase()
        return if (COUNTRY_REGEX.matches(raw)) raw else "US"
    }

    suspend fun searchTracks(query: String, pageSize: Int = 20): RemoteSearchResult =
        withContext(Dispatchers.IO) {
            if (!hasCredentials()) {
                return@withContext RemoteSearchResult.Error(
                    "Missing MASSIVEMUSIC_CONSUMER_KEY / MASSIVEMUSIC_CONSUMER_SECRET. Add them in the AI Studio Secrets panel."
                )
            }
            val cleanQuery = query.trim().take(120)
            if (cleanQuery.isEmpty()) {
                return@withContext RemoteSearchResult.Error("Enter a song, artist, or album to search.")
            }
            val params = linkedMapOf(
                "q" to cleanQuery,
                "country" to getCountry(),
                "pageSize" to pageSize.coerceIn(1, 50).toString(),
                "usageTypes" to "adsupportedstreaming,subscriptionstreaming,download"
            )
            try {
                val body = signedGet("$API_BASE_URL/track/search", params)
                val tracks = parseSearchResults(body)
                if (tracks.isEmpty()) {
                    RemoteSearchResult.Error("No tracks found on MassiveMusic for \"$cleanQuery\".")
                } else {
                    Catalog.registerTracks(tracks)
                    RemoteSearchResult.Success(tracks)
                }
            } catch (e: Exception) {
                RemoteSearchResult.Error(friendlyError(e))
            }
        }

    /**
     * Resolves a playable HTTPS audio URL for a MassiveMusic track:
     *   1. Checks full-track streaming endpoint (OAuth 1.0a signed stream.svc.7digital.net).
     *   2. If the account lacks full-stream entitlement or returns an error, falls back to
     *      the official track/preview endpoint.
     */
    suspend fun resolveStreamUrl(track: Track): String? = withContext(Dispatchers.IO) {
        sanitizeHttpsUrl(track.streamUrl)?.let { return@withContext it }
        if (!hasCredentials()) return@withContext null
        val trackId = track.remoteId?.trim()?.takeIf { SAFE_TRACK_ID_REGEX.matches(it) }
            ?: return@withContext null
        val country = getCountry()

        // 1. Try signed full-track catalogue stream URL.
        val fullStreamUrl = buildSignedUrl(
            baseUrl = STREAM_BASE_URL,
            params = linkedMapOf(
                "trackId" to trackId,
                "country" to country,
                "formatId" to "55"
            )
        )
        if (fullStreamUrl != null && isStreamReachable(fullStreamUrl)) {
            return@withContext fullStreamUrl
        }

        // 2. Fallback: official 30s preview clip endpoint.
        val previewUrl = buildSignedUrl(
            baseUrl = "$API_BASE_URL/track/preview",
            params = linkedMapOf(
                "trackId" to trackId,
                "country" to country,
                "redirect" to "true"
            )
        )
        if (previewUrl != null && isStreamReachable(previewUrl)) {
            return@withContext previewUrl
        }

        // Return signed stream URL if HEAD/probe was blocked by proxy/CDN so ExoPlayer can still attempt.
        fullStreamUrl
    }

    private fun parseSearchResults(body: String): List<Track> {
        val root = JSONObject(body)
        val searchResults = root.optJSONObject("searchResults") ?: return emptyList()
        val arr = searchResults.optJSONArray("searchResult") ?: return emptyList()
        val list = mutableListOf<Track>()

        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val trackObj = item.optJSONObject("track") ?: continue
            val trackId = trackObj.optString("id").trim()
            val baseTitle = trackObj.optString("title").trim()
            if (!SAFE_TRACK_ID_REGEX.matches(trackId) || baseTitle.isEmpty()) continue

            val version = trackObj.optString("version").trim()
            val title = if (version.isNotEmpty() && !version.equals("null", ignoreCase = true)) {
                "$baseTitle ($version)"
            } else {
                baseTitle
            }
            val artist = trackObj.optJSONObject("artist")?.optString("name")?.trim()
                .orEmpty()
                .ifBlank { "Unknown artist" }
            val releaseObj = trackObj.optJSONObject("release")
            val album = releaseObj?.optString("title")?.trim()
                .orEmpty()
                .ifBlank { "Single" }
            val rawImage = releaseObj?.optString("image")?.trim().orEmpty()
                .ifBlank { trackObj.optString("image").trim() }
            val artworkUrl = sanitizeHttpsUrl(upgradeCoverSize(rawImage))
            val durationSec = trackObj.optLong("duration", 0L)

            list.add(
                Track(
                    id = "mm-$trackId",
                    title = title,
                    artist = artist,
                    album = album,
                    durationLabel = formatDurationSec(durationSec),
                    // Signed streaming/preview URL resolved lazily when played.
                    streamUrl = "",
                    artSeed = trackId.hashCode() and 0x7FFFFFFF,
                    artworkUrl = artworkUrl,
                    source = MusicProvider.MASSIVEMUSIC.id,
                    remoteId = trackId
                )
            )
        }
        return list
    }

    private fun upgradeCoverSize(url: String): String {
        if (url.isBlank()) return ""
        return url
            .replace("http://", "https://")
            .replace("_50.jpg", "_500.jpg")
            .replace("_100.jpg", "_500.jpg")
            .replace("_200.jpg", "_500.jpg")
    }

    private fun isStreamReachable(urlString: String): Boolean {
        val safeUrl = sanitizeHttpsUrl(urlString) ?: return false
        val conn = (URL(safeUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = "HEAD"
            instanceFollowRedirects = true
            connectTimeout = 5_000
            readTimeout = 5_000
            setRequestProperty("User-Agent", "ShadowWave/1.0 (Android)")
        }
        return try {
            val code = conn.responseCode
            code in 200..399
        } catch (_: Exception) {
            false
        } finally {
            conn.disconnect()
        }
    }

    // -- OAuth 1.0a (HMAC-SHA1) signing -------------------------------------

    private fun signedGet(baseUrl: String, queryParams: Map<String, String>): String {
        val signedUrl = buildSignedUrl(baseUrl, queryParams)
            ?: throw IllegalStateException("Could not sign MassiveMusic request URL.")
        val safeUrl = sanitizeHttpsUrl(signedUrl)
            ?: throw IllegalArgumentException("Blocked non-HTTPS URL")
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

    private fun buildSignedUrl(baseUrl: String, params: Map<String, String>): String? {
        val consumerKey = BuildConfig.MASSIVEMUSIC_CONSUMER_KEY.trim()
        val consumerSecret = BuildConfig.MASSIVEMUSIC_CONSUMER_SECRET.trim()
        if (consumerKey.isEmpty() || consumerSecret.isEmpty()) return null

        val allParams = TreeMap<String, String>()
        allParams.putAll(params)
        allParams["oauth_consumer_key"] = consumerKey
        allParams["oauth_nonce"] = generateNonce()
        allParams["oauth_signature_method"] = OAUTH_SIG_METHOD
        allParams["oauth_timestamp"] = (System.currentTimeMillis() / 1000L).toString()
        allParams["oauth_version"] = OAUTH_VERSION

        val normalizedParams = allParams.entries.joinToString("&") { (k, v) ->
            "${rfc3986Encode(k)}=${rfc3986Encode(v)}"
        }
        val signatureBase = "GET&${rfc3986Encode(baseUrl)}&${rfc3986Encode(normalizedParams)}"
        val signingKey = "${rfc3986Encode(consumerSecret)}&"
        val signature = hmacSha1Base64(signingKey, signatureBase)

        return "$baseUrl?$normalizedParams&oauth_signature=${rfc3986Encode(signature)}"
    }

    private fun generateNonce(): String {
        val bytes = ByteArray(16)
        secureRandom.nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    private fun hmacSha1Base64(key: String, data: String): String {
        val mac = Mac.getInstance("HmacSHA1")
        mac.init(SecretKeySpec(key.toByteArray(Charsets.UTF_8), "HmacSHA1"))
        val digest = mac.doFinal(data.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(digest, Base64.NO_WRAP)
    }

    private fun rfc3986Encode(value: String): String =
        URLEncoder.encode(value, Charsets.UTF_8.name())
            .replace("+", "%20")
            .replace("*", "%2A")
            .replace("%7E", "~")

    // -- Helpers -------------------------------------------------------------

    private class HttpStatusException(val code: Int, val serverMessage: String? = null) :
        IllegalStateException(
            if (!serverMessage.isNullOrBlank()) "HTTP $code: $serverMessage" else "HTTP $code"
        )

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
            json.optJSONObject("error")?.optString("errorMessage")?.takeIf { it.isNotBlank() }
                ?: json.optJSONObject("error")?.optString("message")?.takeIf { it.isNotBlank() }
                ?: json.optString("errorMessage").takeIf { it.isNotBlank() }
                ?: json.optString("message").takeIf { it.isNotBlank() }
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

    private fun formatDurationSec(seconds: Long): String {
        if (seconds <= 0L) return "--:--"
        return "%d:%02d".format(seconds / 60L, seconds % 60L)
    }

    private fun friendlyError(error: Exception): String = when (error) {
        is UnknownHostException ->
            "No internet connection or MassiveMusic could not be reached. Check your connection and retry."
        is SocketTimeoutException ->
            "MassiveMusic timed out. Please try again in a moment."
        is ConnectException ->
            "Could not connect to MassiveMusic. Try again shortly."
        is HttpStatusException -> {
            val detail = error.serverMessage?.takeIf { it.isNotBlank() }?.let { ": $it" }.orEmpty()
            when (error.code) {
                401 -> "MassiveMusic OAuth signature/key rejected (HTTP 401$detail). Verify MASSIVEMUSIC_CONSUMER_KEY and MASSIVEMUSIC_CONSUMER_SECRET in the Secrets panel."
                403 -> "MassiveMusic denied access (HTTP 403$detail). Check your partner entitlement and MASSIVEMUSIC_COUNTRY (${getCountry()})."
                429 -> "MassiveMusic rate limit reached (HTTP 429). Please wait and retry."
                in 500..599 -> "MassiveMusic servers are temporarily unavailable (HTTP ${error.code}). Try again shortly."
                else -> "MassiveMusic search failed (HTTP ${error.code}$detail)."
            }
        }
        else -> "MassiveMusic request failed (${error.message ?: error.javaClass.simpleName})."
    }
}
