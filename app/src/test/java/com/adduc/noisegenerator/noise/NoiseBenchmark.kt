// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 John Long

package com.adduc.noisegenerator.noise

import org.junit.Test

private const val SAMPLE_RATE = 48_000
private const val FRAMES = 4096

/**
 * Times the render loop, as a check on its cost during playback. Prints
 * milliseconds of CPU per second of audio, best of several runs; see it with
 * `./gradlew :app:testDebugUnitTest --tests '*NoiseBenchmark*' -i`.
 * This runs on the desktop JVM, so compare runs with each other, not with a phone.
 */
class NoiseBenchmark {
    /** A color: the longest filter is a steep slope's (brown's). */
    @Test
    fun steadyColor() = time("brown", Preset.BROWN.setting) { renderer, buffer, _ ->
        renderer.render(buffer, 1f)
    }

    @Test
    fun steadyCustomEq() = time("custom EQ", Setting.of(Sound.Custom, Preset.PINK.bandDb())) { renderer, buffer, _ ->
        renderer.render(buffer, 1f)
    }

    /** The worst case for the EQ: a slider moving every block, so every gain is gliding. */
    @Test
    fun sliderDrag() {
        val pink = Preset.PINK.bandDb()
        val brown = Preset.BROWN.bandDb()
        time("slider drag", Setting.of(Sound.Custom, pink)) { renderer, buffer, block ->
            renderer.setBandDb(if (block % 2 == 0) pink else brown)
            renderer.render(buffer, 1f)
        }
    }

    /** The worst case for colors: switching every block, so every block warms up and crossfades. */
    @Test
    fun toneDrag() = time("tone drag", Preset.PINK.setting) { renderer, buffer, block ->
        renderer.setSound(Sound.Tone(if (block % 2 == 0) -3f else -4f))
        renderer.render(buffer, 1f)
    }

    private fun time(name: String, setting: Setting, render: (NoiseRenderer, FloatArray, Int) -> Unit) {
        val bank = SoundBank(SAMPLE_RATE.toFloat()).apply { designAll() }
        val renderer = NoiseRenderer(SAMPLE_RATE.toFloat(), setting.sound, setting.bandDb, FRAMES, bank)
        val buffer = FloatArray(FRAMES * CHANNELS)
        val blocksPerSecond = SAMPLE_RATE / FRAMES.toDouble()
        var block = 0
        fun run(seconds: Int) = repeat((seconds * blocksPerSecond).toInt()) { render(renderer, buffer, block++) }

        run(10) // warm up the JIT
        val best = List(5) {
            val start = System.nanoTime()
            run(60)
            (System.nanoTime() - start) / 1e6 / 60
        }.min()
        println("NoiseBenchmark $name: %.2f ms per second of audio".format(best))
    }
}
