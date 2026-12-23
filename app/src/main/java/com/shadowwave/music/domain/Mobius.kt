package com.shadowwave.music.domain

/**
 * Mobius-style unidirectional state, mirroring the pattern found in the
 * reference architecture: a pure [update] function maps (Model, Event) to a
 * new Model plus a set of Effects. No Android imports here, so this file is
 * fully unit-testable on the JVM.
 */

enum class RepeatMode { OFF, ALL, ONE }

enum class DownloadState { NOT_DOWNLOADED, QUEUED, DOWNLOADING, PAUSED, DOWNLOADED, EXPIRED, FAILED }

/** Why downloads cannot run right now. Computed in the engine, rendered verbatim by UI. */
enum class DownloadBlocker {
    NO_CONNECTION,
    CELLULAR_RESTRICTED,
    WIFI_ONLY,
    STORAGE_FULL,
    PAUSED
}

data class PlayerModel(
    val queueTrackIds: List<String> = emptyList(),
    val currentIndex: Int = -1,
    val isPlaying: Boolean = false,
    val shuffle: Boolean = false,
    val repeat: RepeatMode = RepeatMode.OFF,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L
) {
    val currentTrackId: String? get() = queueTrackIds.getOrNull(currentIndex)
}

data class DownloadsModel(
    /** contextId (playlist/album id) -> trackId -> state. Contexts, not files. */
    val contexts: Map<String, Map<String, DownloadState>> = emptyMap(),
    val progress: Map<String, Float> = emptyMap(),
    val blocker: DownloadBlocker? = null,
    val paused: Boolean = false
) {
    fun stateOf(trackId: String): DownloadState =
        contexts.values.firstNotNullOfOrNull { it[trackId] } ?: DownloadState.NOT_DOWNLOADED

    fun contextProgress(contextId: String): Float {
        val items = contexts[contextId] ?: return 0f
        if (items.isEmpty()) return 0f
        val done = items.values.count { it == DownloadState.DOWNLOADED }
        return done.toFloat() / items.size
    }
}

data class AppModel(
    val player: PlayerModel = PlayerModel(),
    val downloads: DownloadsModel = DownloadsModel()
)

sealed interface Event {
    data class PlayQueue(val trackIds: List<String>, val startIndex: Int) : Event
    data object TogglePlayPause : Event
    data object Next : Event
    data object Previous : Event
    data object ToggleShuffle : Event
    data object CycleRepeat : Event
    data class SeekTo(val positionMs: Long) : Event
    data class PlaybackTick(val positionMs: Long, val durationMs: Long, val isPlaying: Boolean) : Event
    data class TrackEnded(val nextIndex: Int) : Event

    data class DownloadContext(val contextId: String, val trackIds: List<String>) : Event
    data class RemoveContext(val contextId: String) : Event
    data class DownloadProgress(val trackId: String, val fraction: Float) : Event
    data class DownloadFinished(val trackId: String) : Event
    data class DownloadFailed(val trackId: String) : Event
    data class BlockerChanged(val blocker: DownloadBlocker?) : Event
    data object ToggleDownloadsPaused : Event
}

sealed interface Effect {
    data class StartPlayback(val trackIds: List<String>, val startIndex: Int) : Effect
    data object PausePlayback : Effect
    data object ResumePlayback : Effect
    data object SkipNext : Effect
    data object SkipPrevious : Effect
    data class ApplyShuffle(val enabled: Boolean) : Effect
    data class ApplyRepeat(val mode: RepeatMode) : Effect
    data class Seek(val positionMs: Long) : Effect
    data class EnqueueDownloads(val contextId: String, val trackIds: List<String>) : Effect
    data class DeleteDownloads(val contextId: String, val trackIds: List<String>) : Effect
}

data class Next(val model: AppModel, val effects: Set<Effect> = emptySet())

/** Pure update function: the heart of the Mobius loop. */
fun update(model: AppModel, event: Event): Next = when (event) {
    is Event.PlayQueue -> Next(
        model.copy(
            player = model.player.copy(
                queueTrackIds = event.trackIds,
                currentIndex = event.startIndex.coerceIn(0, (event.trackIds.size - 1).coerceAtLeast(0)),
                isPlaying = true,
                positionMs = 0L
            )
        ),
        setOf(Effect.StartPlayback(event.trackIds, event.startIndex))
    )

    Event.TogglePlayPause -> {
        val playing = !model.player.isPlaying
        Next(
            model.copy(player = model.player.copy(isPlaying = playing)),
            setOf(if (playing) Effect.ResumePlayback else Effect.PausePlayback)
        )
    }

    Event.Next -> Next(model, setOf(Effect.SkipNext))
    Event.Previous -> Next(model, setOf(Effect.SkipPrevious))

    Event.ToggleShuffle -> {
        val enabled = !model.player.shuffle
        Next(
            model.copy(player = model.player.copy(shuffle = enabled)),
            setOf(Effect.ApplyShuffle(enabled))
        )
    }

    Event.CycleRepeat -> {
        val next = when (model.player.repeat) {
            RepeatMode.OFF -> RepeatMode.ALL
            RepeatMode.ALL -> RepeatMode.ONE
            RepeatMode.ONE -> RepeatMode.OFF
        }
        Next(
            model.copy(player = model.player.copy(repeat = next)),
            setOf(Effect.ApplyRepeat(next))
        )
    }

    is Event.SeekTo -> Next(
        model.copy(player = model.player.copy(positionMs = event.positionMs)),
        setOf(Effect.Seek(event.positionMs))
    )

    is Event.PlaybackTick -> Next(
        model.copy(
            player = model.player.copy(
                positionMs = event.positionMs,
                durationMs = event.durationMs,
                isPlaying = event.isPlaying
            )
        )
    )

    is Event.TrackEnded -> Next(
        model.copy(player = model.player.copy(currentIndex = event.nextIndex, positionMs = 0L))
    )

    is Event.DownloadContext -> {
        val existing = model.downloads.contexts[event.contextId].orEmpty()
        val items = event.trackIds.associateWith { existing[it] ?: DownloadState.QUEUED }
        val toFetch = items.filterValues { it == DownloadState.QUEUED }.keys.toList()
        Next(
            model.copy(
                downloads = model.downloads.copy(
                    contexts = model.downloads.contexts + (event.contextId to items)
                )
            ),
            if (toFetch.isEmpty()) emptySet() else setOf(Effect.EnqueueDownloads(event.contextId, toFetch))
        )
    }

    is Event.RemoveContext -> {
        val items = model.downloads.contexts[event.contextId].orEmpty()
        Next(
            model.copy(
                downloads = model.downloads.copy(
                    contexts = model.downloads.contexts - event.contextId,
                    progress = model.downloads.progress - items.keys
                )
            ),
            setOf(Effect.DeleteDownloads(event.contextId, items.keys.toList()))
        )
    }

    is Event.DownloadProgress -> Next(
        model.copy(
            downloads = model.downloads.copy(
                contexts = model.downloads.contexts.mapValues { (_, items) ->
                    if (event.trackId in items) items + (event.trackId to DownloadState.DOWNLOADING) else items
                },
                progress = model.downloads.progress + (event.trackId to event.fraction.coerceIn(0f, 1f))
            )
        )
    )

    is Event.DownloadFinished -> Next(
        model.copy(
            downloads = model.downloads.copy(
                contexts = model.downloads.contexts.mapValues { (_, items) ->
                    if (event.trackId in items) items + (event.trackId to DownloadState.DOWNLOADED) else items
                },
                progress = model.downloads.progress + (event.trackId to 1f)
            )
        )
    )

    is Event.DownloadFailed -> Next(
        model.copy(
            downloads = model.downloads.copy(
                contexts = model.downloads.contexts.mapValues { (_, items) ->
                    if (event.trackId in items) items + (event.trackId to DownloadState.FAILED) else items
                }
            )
        )
    )

    is Event.BlockerChanged -> Next(
        model.copy(downloads = model.downloads.copy(blocker = event.blocker))
    )

    Event.ToggleDownloadsPaused -> {
        val paused = !model.downloads.paused
        Next(
            model.copy(
                downloads = model.downloads.copy(
                    paused = paused,
                    blocker = if (paused) DownloadBlocker.PAUSED else null
                )
            )
        )
    }
}

/**
 * Blocker state machine, computed in one place (the engine), exactly like the
 * traced DOWNLOAD_BLOCKER_* enum. Returns null when downloads may run.
 */
fun evaluateBlocker(
    online: Boolean,
    metered: Boolean,
    wifiOnly: Boolean,
    allowCellular: Boolean,
    freeBytes: Long,
    requiredBytes: Long,
    paused: Boolean
): DownloadBlocker? = when {
    paused -> DownloadBlocker.PAUSED
    !online -> DownloadBlocker.NO_CONNECTION
    freeBytes < requiredBytes -> DownloadBlocker.STORAGE_FULL
    metered && wifiOnly -> DownloadBlocker.WIFI_ONLY
    metered && !allowCellular -> DownloadBlocker.CELLULAR_RESTRICTED
    else -> null
}

/** Lease-based offline expiry: rights expire, files may remain. */
fun isLeaseExpired(downloadedAtMs: Long, leaseDays: Int, nowMs: Long): Boolean {
    if (downloadedAtMs <= 0L) return false
    val leaseMs = leaseDays.toLong() * 24L * 60L * 60L * 1000L
    return nowMs - downloadedAtMs > leaseMs
}
