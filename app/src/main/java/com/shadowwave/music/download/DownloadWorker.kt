package com.shadowwave.music.download

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.shadowwave.music.data.Catalog
import com.shadowwave.music.data.RemoteMusicRepository
import com.shadowwave.music.data.ShadowWaveDb
import com.shadowwave.music.data.toTrack
import com.shadowwave.music.domain.DownloadState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * Downloads one track into the offline realm with HTTP range-resume:
 * a leftover .part file resumes instead of restarting. Progress and state
 * are written to Room; the UI observes them as a Flow (never polls).
 */
class DownloadWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val trackId = inputData.getString(KEY_TRACK_ID) ?: return@withContext Result.failure()
        val db = ShadowWaveDb.get(applicationContext)
        val track = Catalog.track(trackId)
            ?: db.importedTracks().getById(trackId)?.toTrack()
            ?: return@withContext Result.failure()
        val dao = db.downloads()

        val partial = Storage.partialFile(applicationContext, trackId)
        val target = Storage.offlineFile(applicationContext, trackId)
        if (target.exists() && target.length() > 0) {
            dao.markDownloaded(
                trackId, DownloadState.DOWNLOADED.name, target.absolutePath,
                target.length(), System.currentTimeMillis()
            )
            return@withContext Result.success()
        }

        val resolvedUrl = RemoteMusicRepository.resolveStreamUrl(track)
        if (resolvedUrl.isNullOrBlank() || resolvedUrl.contains(".m3u8", ignoreCase = true)) {
            dao.updateProgress(trackId, DownloadState.FAILED.name, 0f)
            return@withContext Result.failure()
        }

        dao.updateProgress(trackId, DownloadState.DOWNLOADING.name, 0f)
        var conn: HttpURLConnection? = null
        try {
            val existing = if (partial.exists()) partial.length() else 0L
            conn = (URL(resolvedUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 30_000
                if (existing > 0) setRequestProperty("Range", "bytes=$existing-")
            }
            conn.connect()
            val code = conn.responseCode
            val resumed = existing > 0 && code == HttpURLConnection.HTTP_PARTIAL
            if (code !in 200..299) {
                dao.updateProgress(trackId, DownloadState.FAILED.name, 0f)
                return@withContext if (code in 400..499 && code != 408 && code != 429) {
                    Result.failure()
                } else {
                    Result.retry()
                }
            }
            val total = conn.contentLengthLong.let { if (it > 0) it + (if (resumed) existing else 0) else -1L }
            var downloaded = if (resumed) existing else 0L
            conn.inputStream.use { input ->
                FileOutputStream(partial, resumed).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var lastReported = -1
                    while (true) {
                        if (isStopped) return@withContext Result.retry()
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        downloaded += read
                        if (total > 0) {
                            val pct = (downloaded * 100 / total).toInt()
                            if (pct != lastReported) {
                                lastReported = pct
                                dao.updateProgress(
                                    trackId, DownloadState.DOWNLOADING.name,
                                    downloaded.toFloat() / total
                                )
                            }
                        }
                    }
                }
            }
            if (target.exists()) target.delete()
            partial.renameTo(target)
            dao.markDownloaded(
                trackId, DownloadState.DOWNLOADED.name, target.absolutePath,
                target.length(), System.currentTimeMillis()
            )
            Result.success()
        } catch (e: Exception) {
            dao.updateProgress(trackId, DownloadState.FAILED.name, 0f)
            Result.retry()
        } finally {
            conn?.disconnect()
        }
    }

    companion object {
        const val KEY_TRACK_ID = "trackId"
        fun uniqueName(contextId: String, trackId: String) = "download-$contextId-$trackId"
    }
}
