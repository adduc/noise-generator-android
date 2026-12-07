// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 John Long

package com.adduc.noisegenerator.noise

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sqrt

class DspTest {
    @Test
    fun infrasoundHighpassIsAButterworthCorner() {
        val fs = 48_000.0
        val hp = Cascade(infrasoundHighpass(fs))
        fun db(f: Double) = 10 * log10(hp.powerResponse(f, fs))
        // Analog 4th-order Butterworth: −10·log10(1 + (fc/f)⁸).
        for (f in listOf(5.0, 9.2, 12.0, 20.0, 100.0)) {
            val want = -10 * log10(1 + (INFRASOUND_CORNER_HZ / f).pow(8))
            assertEquals("$f Hz", want, db(f), 0.02)
        }
        assertEquals(-0.5, db(12.0), 0.05)
    }

    @Test
    fun integrationMatchesImpulseResponse() {
        // A resonant low section and a one-pole low-pass, against Σh².
        val fs = 48_000.0
        val sections = listOf(
            Section.polePair(matchedComplex(Complex(-60.0, 600.0), fs)),
            Section.realRoots(0.0, 0.0, matchedReal(30.0, fs), 0.0),
        )
        assertEquals(1.0, integrated(sections, fs) / impulseEnergy(sections), 1e-4)
    }

    @Test
    fun normalizingGainTargetsAudibleLevelUnderACeiling() {
        // Plenty of headroom: the audible part lands on target.
        assertEquals(TARGET_RMS.toDouble(), normalizingGain(0.01, 0.012) * sqrt(0.01), 1e-6)
        // Mostly infrasound: the total is held at the ceiling instead.
        assertEquals(MAX_TOTAL_RMS.toDouble(), normalizingGain(0.01, 0.04) * sqrt(0.04), 1e-6)
        assertEquals(0f, normalizingGain(0.0, 1.0))
    }

    @Test
    fun cascadeRunsBothChannelsIndependently() {
        // The same input on both channels gives the same output; silence on one stays silent.
        val cascade = Cascade(listOf(Section.polePair(matchedComplex(Complex(-60.0, 600.0), 48_000.0))))
        val buffer = DoubleArray(64)
        buffer[0] = 1.0
        cascade.process(buffer, 32)
        assertTrue(buffer.filterIndexed { i, _ -> i % 2 == 1 }.all { it == 0.0 })
        assertTrue(abs(buffer[2]) > 0.0)
    }
}

/** (2/fs)·∫|H|² over the whole band, which should equal Σh². */
internal fun integrated(sections: List<Section>, fs: Double): Double {
    val cascade = Cascade(sections)
    return integratePower({ cascade.powerResponse(it, fs) }, 0.0, fs / 2, fs)
}

/** Σh² of the sections' impulse response, summed until what's left is negligible. */
internal fun impulseEnergy(sections: List<Section>): Double {
    val cascade = Cascade(sections)
    val frames = 4096
    val buffer = DoubleArray(2 * frames)
    buffer[0] = 1.0
    var total = 0.0
    while (true) {
        cascade.process(buffer, frames)
        var block = 0.0
        for (n in 0 until frames) block += buffer[2 * n] * buffer[2 * n]
        total += block
        if (block < 1e-12 * total) return total
        buffer.fill(0.0)
    }
}
