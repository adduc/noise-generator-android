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

private val RATES = listOf(44_100f, 48_000f)

private val CURVES: List<Curve> =
    (0 until SLOPE_COUNT).map { Curve.Slope(slopeAt(it)) } + listOf(Curve.Grey, Curve.Green)

class ColorTest {
    @Test
    fun slopePositionsCoverTheToneSlider() {
        assertEquals(MIN_SLOPE, slopeAt(0))
        assertEquals(MAX_SLOPE, slopeAt(SLOPE_COUNT - 1))
        for (i in 0 until SLOPE_COUNT) assertEquals(i, slopeIndex(slopeAt(i)))
    }

    /**
     * The headline promise: each color follows its ideal curve across the
     * audible range. (Below 20 Hz the infrasound high-pass takes over.)
     */
    @Test
    fun colorsFollowTheirCurvesFrom20HzTo20kHz() {
        for (sampleRate in RATES) {
            val fs = sampleRate.toDouble()
            val hp = Cascade(infrasoundHighpass(fs))
            for (curve in CURVES) {
                val design = ColorDesign(curve, sampleRate)
                // Compare the color itself, with the shared high-pass divided out.
                fun db(f: Double) =
                    10 * log10(design.powerResponse(f, fs) / hp.powerResponse(f, fs)) - curve.idealDb(f)
                val reference = db(1000.0)
                val (freq, error) = (0..400)
                    .map { k -> 20 * 1000.0.pow(k / 400.0) }
                    .map { f -> f to db(f) - reference }
                    .maxBy { abs(it.second) }
                assertTrue("$sampleRate $curve: %+.2f dB at %.0f Hz".format(error, freq), abs(error) < 0.4)
            }
        }
    }

    @Test
    fun greyIsInverseAWeightingAndGreenIsTwoOctavesWide() {
        // Inverse A-weighting, relative to 1 kHz, from the IEC table.
        fun grey(f: Double) = Curve.Grey.idealDb(f) - Curve.Grey.idealDb(1000.0)
        for ((f, want) in listOf(100.0 to 19.1, 250.0 to 8.6, 4000.0 to -1.0, 10_000.0 to 2.5)) {
            assertEquals("$f Hz", want, grey(f), 0.1)
        }
        assertEquals(0.0, Curve.Green.idealDb(500.0), 1e-9)
        assertEquals(-3.01, Curve.Green.idealDb(250.0), 0.01)
        assertEquals(-3.01, Curve.Green.idealDb(1000.0), 0.01)
    }

    @Test
    fun colorsRollOffBelowHearing() {
        val fs = 48_000.0
        val curve = Curve.Slope(-6f)
        val design = ColorDesign(curve, fs.toFloat())
        fun relative(f: Double) = 10 * log10(design.powerResponse(f, fs)) - curve.idealDb(f)
        val at40 = relative(40.0)
        assertEquals(-0.5, relative(12.0) - at40, 0.2)
        assertTrue(relative(5.0) - at40 < -20)
    }

    /**
     * Generated noise has the level the normalization predicts: the audible
     * part on target (or the total at the ceiling), and no clipping.
     */
    @Test
    fun colorsAreNormalizedAndDoNotClip() {
        for (sampleRate in RATES) {
            val fs = sampleRate.toDouble()
            for (curve in CURVES) {
                val design = ColorDesign(curve, sampleRate)
                val power = { f: Double -> design.powerResponse(f, fs) }
                val total = sqrt(WHITE_VARIANCE * integratePower(power, 0.0, fs / 2, fs)).toFloat()
                val audible = sqrt(WHITE_VARIANCE * integratePower(power, AUDIBLE_FLOOR_HZ, fs / 2, fs)).toFloat()
                if (total < MAX_TOTAL_RMS * 0.999f) {
                    assertEquals("$curve audible", TARGET_RMS, audible, 1e-3f)
                } else {
                    assertEquals("$curve total", MAX_TOTAL_RMS, total, 1e-3f)
                }

                val (rms, peak) = measure(ColorVoice(design), sampleRate)
                println("$sampleRate $curve: audible %.3f total %.3f measured %.3f peak %.3f".format(audible, total, rms, peak))
                assertEquals("$curve rms", total, rms, 0.05f * total)
                assertTrue("$curve peak $peak", peak < 1f)
            }
        }
    }
}

/** RMS and peak of 20 seconds of [voice], skipping the first 2 (the start-up transient). */
internal fun measure(voice: Voice, sampleRate: Float, bandTargets: FloatArray = FloatArray(BAND_COUNT)): Pair<Float, Float> {
    val frames = 4800
    val block = DoubleArray(2 * frames)
    val left = XorShift32(1234)
    val right = XorShift32(5678)
    val blocks = (20 * sampleRate / frames).toInt()
    var sumSq = 0.0
    var count = 0
    var peak = 0.0
    for (b in 0 until blocks) {
        voice.render(block, frames, left, right, bandTargets)
        if (b < blocks / 10) continue
        for (s in block) {
            sumSq += s * s
            peak = maxOf(peak, abs(s))
        }
        count += block.size
    }
    return sqrt(sumSq / count).toFloat() to peak.toFloat()
}
