package com.shadowwave.music

import com.shadowwave.music.domain.AppModel
import com.shadowwave.music.domain.DownloadBlocker
import com.shadowwave.music.domain.DownloadState
import com.shadowwave.music.domain.Effect
import com.shadowwave.music.domain.Event
import com.shadowwave.music.domain.RepeatMode
import com.shadowwave.music.domain.evaluateBlocker
import com.shadowwave.music.domain.isLeaseExpired
import com.shadowwave.music.domain.update
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MobiusTest {

    @Test
    fun `play queue sets current track and emits effect`() {
        val next = update(AppModel(), Event.PlayQueue(listOf("a", "b", "c"), startIndex = 1))
        assertEquals("b", next.model.player.currentTrackId)
        assertTrue(next.model.player.isPlaying)
        assertTrue(Effect.StartPlayback(listOf("a", "b", "c"), 1) in next.effects)
    }

    @Test
    fun `toggle play pause flips state and effect`() {
        val playing = update(AppModel(), Event.PlayQueue(listOf("a"), 0)).model
        val paused = update(playing, Event.TogglePlayPause)
        assertFalse(paused.model.player.isPlaying)
        assertTrue(Effect.PausePlayback in paused.effects)
        val resumed = update(paused.model, Event.TogglePlayPause)
        assertTrue(resumed.model.player.isPlaying)
        assertTrue(Effect.ResumePlayback in resumed.effects)
    }

    @Test
    fun `repeat cycles off all one`() {
        var model = AppModel()
        model = update(model, Event.CycleRepeat).model
        assertEquals(RepeatMode.ALL, model.player.repeat)
        model = update(model, Event.CycleRepeat).model
        assertEquals(RepeatMode.ONE, model.player.repeat)
        model = update(model, Event.CycleRepeat).model
        assertEquals(RepeatMode.OFF, model.player.repeat)
    }

    @Test
    fun `download context queues items and reports progress`() {
        var model = AppModel()
        val queued = update(model, Event.DownloadContext("pl1", listOf("a", "b")))
        model = queued.model
        assertEquals(DownloadState.QUEUED, model.downloads.stateOf("a"))
        assertTrue(Effect.EnqueueDownloads("pl1", listOf("a", "b")) in queued.effects)

        model = update(model, Event.DownloadProgress("a", 0.5f)).model
        assertEquals(DownloadState.DOWNLOADING, model.downloads.stateOf("a"))

        model = update(model, Event.DownloadFinished("a")).model
        model = update(model, Event.DownloadFinished("b")).model
        assertEquals(1f, model.downloads.contextProgress("pl1"), 0.001f)
    }

    @Test
    fun `remove context clears items and emits delete effect`() {
        var model = update(AppModel(), Event.DownloadContext("pl1", listOf("a"))).model
        val removed = update(model, Event.RemoveContext("pl1"))
        model = removed.model
        assertEquals(DownloadState.NOT_DOWNLOADED, model.downloads.stateOf("a"))
        assertTrue(Effect.DeleteDownloads("pl1", listOf("a")) in removed.effects)
    }

    @Test
    fun `blocker precedence paused then offline then storage then wifi`() {
        assertEquals(
            DownloadBlocker.PAUSED,
            evaluateBlocker(false, true, true, false, 0, 100, paused = true)
        )
        assertEquals(
            DownloadBlocker.NO_CONNECTION,
            evaluateBlocker(false, false, false, true, 1_000, 100, paused = false)
        )
        assertEquals(
            DownloadBlocker.STORAGE_FULL,
            evaluateBlocker(true, false, false, true, 50, 100, paused = false)
        )
        assertEquals(
            DownloadBlocker.WIFI_ONLY,
            evaluateBlocker(true, true, true, true, 1_000, 100, paused = false)
        )
        assertEquals(
            DownloadBlocker.CELLULAR_RESTRICTED,
            evaluateBlocker(true, true, false, false, 1_000, 100, paused = false)
        )
        assertNull(
            evaluateBlocker(true, false, true, false, 1_000, 100, paused = false)
        )
    }

    @Test
    fun `lease expiry is time based`() {
        val day = 24L * 60 * 60 * 1000
        assertFalse(isLeaseExpired(downloadedAtMs = 0, leaseDays = 30, nowMs = 100 * day))
        assertFalse(isLeaseExpired(downloadedAtMs = day, leaseDays = 30, nowMs = 20 * day))
        assertTrue(isLeaseExpired(downloadedAtMs = day, leaseDays = 30, nowMs = 40 * day))
    }
}
