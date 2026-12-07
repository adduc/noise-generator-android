// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 John Long

package com.adduc.noisegenerator.noise

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private const val RATE = 48_000
private const val BLOCK_FRAMES = 4096

class NoiseRendererTest {
    private val bank = SoundBank(RATE.toFloat()).apply { designAll() }

    private fun renderer(setting: Setting) =
        NoiseRenderer(RATE.toFloat(), setting.sound, setting.bandDb, BLOCK_FRAMES, bank)

    /** Renders [blocks] blocks at full volume, returning the samples. */
    private fun NoiseRenderer.play(blocks: Int): FloatArray {
        val out = FloatArray(blocks * BLOCK_FRAMES * CHANNELS)
        val block = FloatArray(BLOCK_FRAMES * CHANNELS)
        repeat(blocks) {
            render(block, 1f)
            block.copyInto(out, it * block.size)
        }
        return out
    }

    /**
     * Switching sounds while playing crossfades smoothly: no gap, no burst.
     * Deep sounds swing a lot within short windows (brown's power sits around
     * 10–20 Hz), so window power is averaged over many switches, aligned to
     * the moment of each one.
     */
    @Test
    fun switchingSoundsCrossfadesWithoutAGapOrBurst() {
        val window = 960 // 20 ms
        val windows = BLOCK_FRAMES / window
        for ((from, to) in listOf(
            Sound.Tone(0f) to Sound.Tone(-6f),
            Sound.Grey to Sound.Custom,
            Sound.Custom to Sound.Green,
        )) {
            val renderer = renderer(Setting.of(from))
            renderer.play(12) // past the master fade-in
            val trials = 60
            val power = DoubleArray(windows)
            repeat(trials) {
                renderer.setSound(from)
                renderer.play(3)
                renderer.setSound(to)
                val out = renderer.play(1)
                for (w in 0 until windows) {
                    var sum = 0.0
                    for (s in w * window * CHANNELS until (w + 1) * window * CHANNELS) sum += out[s].toDouble() * out[s]
                    power[w] += sum / (window * CHANNELS * trials)
                }
            }
            // Before and after levels, measured the same way.
            fun level(sound: Sound): Double {
                renderer.setSound(sound)
                renderer.play(3)
                val out = renderer.play(48)
                return out.sumOf { it.toDouble() * it } / out.size
            }
            val start = level(from)
            val end = level(to)
            val low = minOf(start, end) * 0.75
            val high = maxOf(start, end) * 1.25
            power.forEachIndexed { w, p ->
                assertTrue("$from → $to: window $w power %.5f, between %.5f and %.5f".format(p, start, end), p in low..high)
            }
        }
    }

    /** A sound that isn't designed yet keeps the old one playing until it is, rather than holding up a block. */
    @Test
    fun switchingWaitsForTheDesign() {
        val fresh = SoundBank(RATE.toFloat())
        val renderer = NoiseRenderer(RATE.toFloat(), Sound.Tone(0f), Preset.WHITE.bandDb(), BLOCK_FRAMES, fresh)
        renderer.setSound(Sound.Grey)
        renderer.play(1)
        assertEquals(Sound.Tone(0f), renderer.sound)
        fresh.require(Sound.Grey)
        renderer.play(1)
        assertEquals(Sound.Grey, renderer.sound)
    }
}
