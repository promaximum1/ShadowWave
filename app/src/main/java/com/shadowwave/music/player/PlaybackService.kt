package com.shadowwave.music.player

import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService

/**
 * Playback engine host. One service, one ExoPlayer, one MediaSession —
 * notification, lock-screen and headset controls come from Media3.
 * Declared in the manifest with foregroundServiceType="mediaPlayback".
 */
class PlaybackService : MediaSessionService() {

    private var mediaSession: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        val player = ExoPlayer.Builder(this)
            .setHandleAudioBecomingNoisy(true)
            .build()
        mediaSession = MediaSession.Builder(this, player)
            .setCallback(ControllerAccessCallback())
            .build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? =
        mediaSession

    override fun onDestroy() {
        mediaSession?.run {
            player.release()
            release()
        }
        mediaSession = null
        super.onDestroy()
    }

    /**
     * Only ShadowWave itself and trusted system controllers (media
     * notification, lock screen, Bluetooth) may control playback. The
     * service must stay exported for Media3, but arbitrary installed apps
     * must not connect as controllers and drive the user's playback.
     */
    private inner class ControllerAccessCallback : MediaSession.Callback {
        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo
        ): MediaSession.ConnectionResult {
            val allowed = controller.packageName == packageName || controller.isTrusted
            return if (allowed) {
                super.onConnect(session, controller)
            } else {
                MediaSession.ConnectionResult.reject()
            }
        }
    }
}
