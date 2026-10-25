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
    @Test
    fun steadyPlayback() = time("steady") { renderer, buffer, _ ->
        renderer.render(buffer, 1f)
    }

    /** The worst case: a slider moving every block, so every gain is gliding. */
    @Test
    fun sliderDrag() {
        val pink = Preset.PINK.bandDb()
        val brown = Preset.BROWN.bandDb()
        time("slider drag") { renderer, buffer, block ->
            renderer.setBandDb(if (block % 2 == 0) pink else brown)
            renderer.render(buffer, 1f)
        }
    }

    private fun time(name: String, render: (NoiseRenderer, FloatArray, Int) -> Unit) {
        val renderer = NoiseRenderer(SAMPLE_RATE.toFloat(), Preset.PINK.bandDb(), FRAMES)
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
