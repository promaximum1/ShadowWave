package com.shadowwave.music.download

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.shadowwave.music.data.Catalog
import com.shadowwave.music.data.DownloadEntity
import com.shadowwave.music.data.ShadowWaveDb
import com.shadowwave.music.domain.DownloadBlocker
import com.shadowwave.music.domain.DownloadState
import com.shadowwave.music.domain.evaluateBlocker
import com.shadowwave.music.domain.isLeaseExpired
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit

enum class DownloadQuality(val label: String) { LOW("Low"), NORMAL("Normal"), HIGH("High") }

data class DownloadSettings(
    val quality: DownloadQuality = DownloadQuality.NORMAL,
    val wifiOnly: Boolean = true,
    val allowCellular: Boolean = false,
    val leaseDays: Int = 30
)

/**
 * The download engine: contexts (playlist/album) -> items -> progress.
 * The UI issues context-level commands; the engine reconciles desired vs
 * stored state, computes the blocker, and enqueues WorkManager jobs.
 */
class DownloadEngine(private val context: Context) {

    private val dao = ShadowWaveDb.get(context).downloads()
    private val scope = CoroutineScope(Dispatchers.IO)

    fun observeDownloads(): Flow<List<DownloadEntity>> = dao.observeAll()
    fun observeDownloadedBytes(): Flow<Long> = dao.observeDownloadedBytes()

    /** Current blocker for the given settings, or null if downloads may run. */
    fun currentBlocker(settings: DownloadSettings, paused: Boolean): DownloadBlocker? {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val caps = cm?.getNetworkCapabilities(cm.activeNetwork)
        val online = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        val metered = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) != true
        return evaluateBlocker(
            online = online,
            metered = metered,
            wifiOnly = settings.wifiOnly,
            allowCellular = settings.allowCellular,
            freeBytes = Storage.freeBytes(context),
            requiredBytes = 20L * 1024 * 1024, // preflight headroom per batch
            paused = paused
        )
    }

    fun downloadContext(contextId: String, trackIds: List<String>, settings: DownloadSettings) {
        scope.launch {
            val existing = dao.forContext(contextId).associateBy { it.trackId }
            for (trackId in trackIds) {
                val current = existing[trackId]
                if (current?.state == DownloadState.DOWNLOADED.name) continue
                dao.upsert(
                    DownloadEntity(
                        contextId = contextId,
                        trackId = trackId,
                        state = DownloadState.QUEUED.name,
                        leaseDays = settings.leaseDays,
                        quality = settings.quality.label
                    )
                )
                enqueue(contextId, trackId, settings)
            }
        }
    }

    private fun enqueue(contextId: String, trackId: String, settings: DownloadSettings) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(
                if (settings.wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED
            )
            .setRequiresStorageNotLow(true)
            .build()
        val request = OneTimeWorkRequestBuilder<DownloadWorker>()
            .setInputData(
                workDataOf(
                    DownloadWorker.KEY_TRACK_ID to trackId,
                    DownloadWorker.KEY_CONTEXT_ID to contextId
                )
            )
            .setConstraints(constraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .addTag("shadowwave-downloads")
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            DownloadWorker.uniqueName(contextId, trackId),
            ExistingWorkPolicy.KEEP,
            request
        )
    }

    /** Removing a context de-offlines its items and deletes locked files. */
    fun removeContext(contextId: String, trackIds: List<String>) {
        scope.launch {
            val wm = WorkManager.getInstance(context)
            for (trackId in trackIds) {
                wm.cancelUniqueWork(DownloadWorker.uniqueName(contextId, trackId))
            }
            dao.deleteContext(contextId)
            // The offline file is shared by trackId: only delete it when no
            // other context still claims this track as downloaded.
            val remaining = dao.getAll()
            for (trackId in trackIds) {
                val stillDownloaded = remaining.any {
                    it.trackId == trackId && it.state == DownloadState.DOWNLOADED.name
                }
                if (!stillDownloaded) {
                    Storage.offlineFile(context, trackId).delete()
                    Storage.partialFile(context, trackId).delete()
                }
            }
        }
    }

    fun pauseAll() {
        WorkManager.getInstance(context).cancelAllWorkByTag("shadowwave-downloads")
    }

    /**
     * Lease revalidation stub: marks downloads whose lease has expired.
     * In a production app this is where a background entitlement refresh
     * would run; here expiry simply removes offline playability.
     */
    fun revalidateLeases() {
        scope.launch {
            val now = System.currentTimeMillis()
            for (entity in dao.getAll()) {
                if (entity.state == DownloadState.DOWNLOADED.name &&
                    isLeaseExpired(entity.downloadedAtMs, entity.leaseDays, now)
                ) {
                    dao.updateProgress(entity.contextId, entity.trackId, DownloadState.EXPIRED.name, 1f)
                }
            }
        }
    }

    fun offlineFileIfPlayable(trackId: String, downloads: List<DownloadEntity>): java.io.File? {
        val entity = downloads.firstOrNull {
            it.trackId == trackId && it.state == DownloadState.DOWNLOADED.name
        } ?: return null
        val file = Storage.offlineFile(context, trackId)
        return file.takeIf { it.exists() && it.length() > 0 && entity.filePath != null }
    }

    fun trackTitle(trackId: String): String = Catalog.track(trackId)?.title ?: trackId
}

