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
import kotlin.math.exp

private const val TAG = "NoiseEngine"
private const val CHANNELS = 2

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
class NoiseEngine(bandDb: FloatArray, volume: Float) {
    private val bandDb = AtomicIntegerArray(BAND_COUNT).apply {
        for (i in 0 until BAND_COUNT) set(i, bandDb[i].toRawBits())
    }
    private val volume = AtomicInteger(volume.coerceIn(0f, 1f).toRawBits())

    /** Extra gain on top of the volume, for the sleep timer's fade-out. */
    private val attenuation = AtomicInteger(1f.toRawBits())

    @Volatile private var playing = false
    @Volatile private var released = false
    private val thread = Thread(::run, "noise-render").apply {
        priority = Thread.MAX_PRIORITY
        start()
    }

    fun setBandDb(band: Int, db: Float) = bandDb.set(band, db.toRawBits())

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

        // One generator per channel with different seeds: uncorrelated left/right
        // noise sounds wide and enveloping instead of sitting in the middle.
        val generators = Array(CHANNELS) { ch ->
            NoiseGenerator(0x9E37_79B9.toInt() * (ch + 1), sampleRate.toFloat())
        }

        // Gains are smoothed toward their targets with a one-pole filter (~20 ms
        // time constant) so slider moves and play/pause don't click or "zipper".
        val smoothing = 1f - exp(-1f / (0.02f * sampleRate))
        var master = 0f
        val variances = bandVariances(sampleRate.toFloat())
        val currentDb = FloatArray(BAND_COUNT)
        val wantedDb = FloatArray(BAND_COUNT)
        readBandDb(currentDb)
        val targets = bandGains(currentDb, variances)
        val gains = targets.copyOf()
        val buffer = FloatArray(FRAMES_PER_WRITE * CHANNELS)
        var trackPlaying = false

        while (!released) {
            if (!playing && master < SILENT) {
                if (trackPlaying) {
                    // In streaming mode stop() plays out what's already buffered, so
                    // the tail of the fade isn't cut off.
                    track.stop()
                    trackPlaying = false
                }
                master = 0f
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
                bandGains(currentDb, variances, targets)
            }
            val volume = Float.fromBits(volume.get())
            // Squared for a more natural-feeling volume slider.
            val masterTarget =
                if (playing) volume * volume * Float.fromBits(attenuation.get()) else 0f

            var s = 0
            repeat(FRAMES_PER_WRITE) {
                master += (masterTarget - master) * smoothing
                for (i in 0 until BAND_COUNT) gains[i] += (targets[i] - gains[i]) * smoothing
                for (generator in generators) {
                    buffer[s++] = (generator.next(gains) * master).coerceIn(-1f, 1f)
                }
            }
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
