// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 John Long

package com.adduc.noisegenerator.playback

import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import com.adduc.noisegenerator.presets.PresetRef
import com.adduc.noisegenerator.presets.presetCycle

private const val CUSTOM_ID = "custom"

private val PresetRef.mediaId: String
    get() = when (this) {
        is PresetRef.Builtin -> "builtin:${preset.name}"
        is PresetRef.User -> "user:$name"
    }

/**
 * Presents [NoiseController] to Media3 as a player, the way the desktop app
 * exposes itself over MPRIS. The presets form a looping playlist, so
 * Next/Previous from the notification, lock screen or a headset step
 * through them; a custom EQ shows up as an extra item at the end, which
 * makes Next start at the top and Previous at the end, as on desktop.
 */
@OptIn(UnstableApi::class)
class NoisePlayer(private val controller: NoiseController) : SimpleBasePlayer(Looper.getMainLooper()) {
    private val scope = MainScope()

    init {
        // Changes made in the app (play/pause, presets, tones) reach the session
        // and notification. Only what the session shows counts: slider drags
        // would otherwise push a new state to every controller on each touch event.
        scope.launch {
            controller.state
                .map { listOf(it.playing, it.current, it.userPresets, it.title) }
                .distinctUntilChanged()
                .collect { invalidateState() }
        }
    }

    private fun playlist(): List<Pair<PresetRef?, MediaItem>> {
        val s = controller.state.value
        val presets = presetCycle(s.userPresets).map { it to mediaItem(it.mediaId, it.title) }
        // A custom EQ or a tone between the colors: one extra item, titled for what's playing.
        return if (s.current == null) presets + (null to mediaItem(CUSTOM_ID, s.title)) else presets
    }

    /** The item for what's playing now, for playback resumption. */
    fun currentMediaItem(): MediaItem {
        val current = controller.state.value.current
        return playlist().first { it.first == current }.second
    }

    override fun getState(): State {
        val s = controller.state.value
        val playlist = playlist()
        return State.Builder()
            .setAvailableCommands(
                Player.Commands.Builder().addAll(
                    COMMAND_PLAY_PAUSE,
                    COMMAND_STOP,
                    COMMAND_SEEK_TO_NEXT,
                    COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
                    COMMAND_SEEK_TO_PREVIOUS,
                    COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
                    COMMAND_SEEK_TO_MEDIA_ITEM,
                    COMMAND_GET_CURRENT_MEDIA_ITEM,
                    COMMAND_GET_TIMELINE,
                    COMMAND_GET_METADATA,
                ).build(),
            )
            .setPlaylist(playlist.map { (_, item) -> MediaItemData.Builder(item.mediaId).setMediaItem(item).build() })
            .setCurrentMediaItemIndex(playlist.indexOfFirst { it.first == s.current })
            .setRepeatMode(REPEAT_MODE_ALL)
            .setPlaybackState(STATE_READY)
            .setPlayWhenReady(s.playing, PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setContentPositionMs(0)
            .build()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        controller.setPlaying(playWhenReady)
        return Futures.immediateVoidFuture()
    }

    override fun handleStop(): ListenableFuture<*> {
        controller.setPlaying(false)
        return Futures.immediateVoidFuture()
    }

    override fun handleRelease(): ListenableFuture<*> {
        scope.cancel()
        return Futures.immediateVoidFuture()
    }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        playlist().getOrNull(mediaItemIndex)?.first?.let(controller::apply)
        return Futures.immediateVoidFuture()
    }
}

private fun mediaItem(id: String, title: String): MediaItem = MediaItem.Builder()
    .setMediaId(id)
    .setMediaMetadata(
        MediaMetadata.Builder()
            .setTitle(title)
            .setArtist("Noise Generator")
            .setIsPlayable(true)
            .setIsBrowsable(false)
            .build(),
    )
    .build()
