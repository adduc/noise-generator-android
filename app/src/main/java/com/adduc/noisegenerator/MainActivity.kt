// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 John Long

package com.adduc.noisegenerator

import android.content.ComponentName
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import com.adduc.noisegenerator.playback.NoiseService
import com.adduc.noisegenerator.ui.NoiseScreen
import com.adduc.noisegenerator.ui.NoiseTheme

class MainActivity : ComponentActivity() {
    private val controller get() = (application as NoiseApp).controller
    private var mediaController: ListenableFuture<MediaController>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            NoiseTheme {
                val state by controller.state.collectAsStateWithLifecycle()
                NoiseScreen(state, controller, onTogglePlay = ::togglePlay)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        // Connecting creates the service, so it's ready to go foreground on play.
        val token = SessionToken(this, ComponentName(this, NoiseService::class.java))
        mediaController = MediaController.Builder(this, token).buildAsync()
    }

    override fun onStop() {
        // Sliders save after a short delay; don't lose a last change if the app is killed.
        controller.flushSave()
        mediaController?.let(MediaController::releaseFuture)
        mediaController = null
        super.onStop()
    }

    /**
     * Play and pause go through the media session, the same path as the
     * notification, so Media3 can start the foreground service properly.
     */
    private fun togglePlay() {
        val media = mediaController?.takeIf { it.isDone }?.let { runCatching { it.get() }.getOrNull() }
        when {
            media == null -> controller.toggle()
            controller.state.value.playing -> media.pause()
            else -> media.play()
        }
    }
}
