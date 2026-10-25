// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 John Long

package com.adduc.noisegenerator.playback

import android.app.PendingIntent
import android.content.Intent
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSession.MediaItemsWithStartPosition
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.adduc.noisegenerator.MainActivity
import com.adduc.noisegenerator.NoiseApp
import com.adduc.noisegenerator.R

/**
 * Keeps noise playing with the app in the background or the screen off, and
 * publishes the media session behind the notification, lock-screen and
 * Bluetooth controls. Media3 moves it in and out of the foreground as
 * playback starts and stops.
 */
@OptIn(UnstableApi::class)
class NoiseService : MediaSessionService() {
    private var session: MediaSession? = null

    private val controller get() = (application as NoiseApp).controller

    override fun onCreate() {
        super.onCreate()
        setMediaNotificationProvider(
            DefaultMediaNotificationProvider.Builder(this).build().apply { setSmallIcon(R.drawable.ic_notification) },
        )
        val player = NoisePlayer(controller)
        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        session = MediaSession.Builder(this, player)
            .setSessionActivity(openApp)
            .setCallback(object : MediaSession.Callback {
                // A headset or Bluetooth play button after the app was killed:
                // resume whatever was last selected.
                override fun onPlaybackResumption(
                    mediaSession: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    isForPlayback: Boolean,
                ): ListenableFuture<MediaItemsWithStartPosition> = Futures.immediateFuture(
                    MediaItemsWithStartPosition(listOf(player.currentMediaItem()), 0, 0),
                )
            })
            .build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Swiping the app away while paused shouldn't leave the service behind.
        if (!controller.state.value.playing) stopSelf()
    }

    override fun onDestroy() {
        controller.setPlaying(false)
        session?.run {
            player.release()
            release()
        }
        session = null
        super.onDestroy()
    }
}
