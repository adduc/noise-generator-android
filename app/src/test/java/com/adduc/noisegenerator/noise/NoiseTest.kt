// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 John Long

package com.adduc.noisegenerator.noise

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sqrt

class NoiseTest {
    @Test
    fun presetsAreNormalizedToTargetLoudness() {
        for (sampleRate in listOf(44_100f, 48_000f)) {
            for (preset in Preset.entries) {
                val gains = bandGains(preset.bandDb(), bandVariances(sampleRate))
                val generator = NoiseGenerator(sampleRate, gains)
                val frames = 4800
                val block = FloatArray(2 * frames)
                val n = 100 * block.size
                var sumSq = 0.0
                var peak = 0f
                repeat(n / block.size) {
                    generator.render(block, frames, gains)
                    for (s in block) {
                        sumSq += s.toDouble() * s
                        peak = maxOf(peak, abs(s))
                    }
                }
                val rms = sqrt(sumSq / n).toFloat()
                assertTrue("$preset at $sampleRate: rms $rms", abs(rms - TARGET_RMS) < 0.1f * TARGET_RMS)
                assertTrue("$preset at $sampleRate: peak $peak", peak <= 1f)
            }
        }
    }

    @Test
    fun pinkPresetStepsThreeDbPerBand() {
        val db = Preset.PINK.bandDb()
        assertEquals(0f, db[5])
        for (i in 1 until BAND_COUNT) assertEquals(-3f, db[i] - db[i - 1], 1e-6f)
    }

    @Test
    fun bandLabelsMatchDesktop() {
        assertEquals(
            listOf("31", "63", "125", "250", "500", "1k", "2k", "4k", "8k", "16k"),
            (0 until BAND_COUNT).map(::bandLabel),
        )
    }

    @Test
    fun bandsNearNyquistAreSilent() {
        // At 22.05 kHz, the 16 kHz band is above 0.45 × fs.
        assertEquals(0f, bandVariances(22_050f)[9])
    }
}
