// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 John Long

package com.adduc.noisegenerator.noise

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.util.Log
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicIntegerArray
import java.util.concurrent.locks.LockSupport

private const val TAG = "NoiseEngine"

/**
 * ~85 ms per write at 48 kHz, with [BUFFERED_WRITES] of them queued (~250 ms).
 * Large writes let the CPU sleep between them; the cost is that slider,
 * volume and pause changes reach the speaker that much later, which is fine
 * for steady noise.
 */
private const val FRAMES_PER_WRITE = 4096
private const val BUFFERED_WRITES = 3

/** Below this master gain a fade-out counts as finished. */
private const val SILENT = 1e-4f

/**
 * Audio output. The UI thread and the render thread share state only
 * through atomics and volatiles, so rendering never waits on a lock while
 * playing. f32 values are stored as raw bits, since there is no AtomicFloat.
 *
 * Unlike the desktop app, whose stream runs forever, the [AudioTrack] is
 * stopped once a pause has faded out and the thread parks until the next
 * play, so a paused app costs no CPU or audio-hardware wakeups.
 */
class NoiseEngine(setting: Setting, volume: Float) {
    private val bandDb = AtomicIntegerArray(BAND_COUNT).apply {
        for (i in 0 until BAND_COUNT) set(i, setting.bandDb[i].toRawBits())
    }
    private val sound = AtomicInteger(setting.sound.code)
    private val volume = AtomicInteger(volume.coerceIn(0f, 1f).toRawBits())

    /** Extra gain on top of the volume, for the sleep timer's fade-out. */
    private val attenuation = AtomicInteger(1f.toRawBits())

    @Volatile private var playing = false
    @Volatile private var released = false
    // Default priority is enough with ~250 ms buffered, and doesn't ask the
    // scheduler for the faster, hungrier CPU cores.
    private val thread = Thread(::run, "noise-render").apply { start() }

    fun setBandDb(band: Int, db: Float) = bandDb.set(band, db.toRawBits())

    /** Switches to [sound], crossfading. Set the band levels first when switching to the custom EQ. */
    fun setSound(sound: Sound) = this.sound.set(sound.code)

    fun setVolume(volume: Float) = this.volume.set(volume.coerceIn(0f, 1f).toRawBits())

    fun setAttenuation(gain: Float) = attenuation.set(gain.coerceIn(0f, 1f).toRawBits())

    fun setPlaying(playing: Boolean) {
        this.playing = playing
        if (playing) LockSupport.unpark(thread)
    }

    fun release() {
        released = true
        LockSupport.unpark(thread)
        thread.join()
    }

    private fun run() {
        val sampleRate = AudioTrack.getNativeOutputSampleRate(AudioManager.STREAM_MUSIC)
        val track = try {
            buildTrack(sampleRate)
        } catch (e: RuntimeException) {
            Log.e(TAG, "failed to open audio output", e)
            return
        }

        val currentDb = FloatArray(BAND_COUNT)
        val wantedDb = FloatArray(BAND_COUNT)
        readBandDb(currentDb)
        // The playing sound is designed now; the rest in the background, so
        // switching to them later doesn't hold up a block.
        val bank = SoundBank(sampleRate.toFloat())
        val renderer = NoiseRenderer(
            sampleRate.toFloat(), Sound.fromCode(sound.get()), currentDb.toList(), FRAMES_PER_WRITE, bank,
        )
        Thread(bank::designAll, "noise-design").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
            start()
        }
        val buffer = FloatArray(FRAMES_PER_WRITE * CHANNELS)
        var trackPlaying = false

        while (!released) {
            if (!playing && renderer.master < SILENT) {
                if (trackPlaying) {
                    // In streaming mode stop() plays out what's already buffered, so
                    // the tail of the fade isn't cut off.
                    track.stop()
                    trackPlaying = false
                }
                renderer.silence()
                while (!playing && !released) LockSupport.park(this)
                continue
            }
            if (!trackPlaying) {
                track.play()
                trackPlaying = true
            }

            // Recompute band gains only when a slider actually moved.
            readBandDb(wantedDb)
            if (!wantedDb.contentEquals(currentDb)) {
                wantedDb.copyInto(currentDb)
                renderer.setBandDb(currentDb.asList())
            }
            renderer.setSound(Sound.fromCode(sound.get()))
            val volume = Float.fromBits(volume.get())
            // Squared for a more natural-feeling volume slider.
            val masterTarget =
                if (playing) volume * volume * Float.fromBits(attenuation.get()) else 0f

            renderer.render(buffer, masterTarget)
            val written = track.write(buffer, 0, buffer.size, AudioTrack.WRITE_BLOCKING)
            if (written < 0) {
                Log.e(TAG, "audio write failed: $written")
                break
            }
        }
        track.release()
    }

    private fun readBandDb(out: FloatArray) {
        for (i in 0 until BAND_COUNT) out[i] = Float.fromBits(bandDb.get(i))
    }

    private fun buildTrack(sampleRate: Int): AudioTrack {
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
            .setSampleRate(sampleRate)
            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
            .build()
        val minBuffer = AudioTrack.getMinBufferSize(
            sampleRate, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_FLOAT,
        )
        return AudioTrack.Builder()
            .setAudioAttributes(AUDIO_ATTRIBUTES)
            .setAudioFormat(format)
            .setBufferSizeInBytes(
                maxOf(minBuffer, BUFFERED_WRITES * FRAMES_PER_WRITE * CHANNELS * Float.SIZE_BYTES),
            )
            .setTransferMode(AudioTrack.MODE_STREAM)
            // Latency doesn't matter for noise, so ask for the deep-buffer output,
            // which mixes in large periods and lets the CPU sleep in between.
            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_POWER_SAVING)
            .build()
    }

    companion object {
        val AUDIO_ATTRIBUTES: AudioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build()
    }
}
