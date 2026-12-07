// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 John Long

package com.adduc.noisegenerator.noise

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

private const val FS = 48_000f

private fun db(power: Double) = 10 * log10(power)

/** A band's power gain at [freq] Hz. */
private fun bandPower(band: Int, freq: Double, sampleRate: Float = FS) =
    Cascade(bandFilter(band, sampleRate)).powerResponse(freq, sampleRate.toDouble())

class NoiseTest {
    /** Predicted output RMS of these gains: all of it, and the audible part. */
    private fun predictedRms(gains: FloatArray, model: BandModel): Pair<Float, Float> {
        fun rms(variances: FloatArray) = sqrt((0 until BAND_COUNT).sumOf { (gains[it] * gains[it] * variances[it]).toDouble() }).toFloat()
        return rms(model.variances) to rms(model.audibleVariances)
    }

    @Test
    fun customEqIsNormalizedAndDoesNotClip() {
        for (sampleRate in listOf(44_100f, 48_000f)) {
            val model = BandModel(sampleRate)
            for (preset in Preset.entries) {
                val gains = bandGains(preset.bandDb().toFloatArray(), model)
                val (total, audible) = predictedRms(gains, model)
                // Audible level on target, unless the headroom ceiling holds it back.
                if (total < MAX_TOTAL_RMS * 0.999f) {
                    assertEquals("$preset audible", TARGET_RMS, audible, 1e-3f * TARGET_RMS)
                } else {
                    assertEquals("$preset total", MAX_TOTAL_RMS, total, 1e-3f * MAX_TOTAL_RMS)
                    assertTrue("$preset audible $audible", audible < TARGET_RMS)
                }

                // The generator really produces the predicted total level, and the
                // infrasound on top of the target doesn't push it to clip.
                val (rms, peak) = measure(BandVoice(sampleRate, gains), sampleRate, gains)
                println("$sampleRate ${preset.label}: audible %.3f predicted %.3f measured %.3f peak %.3f".format(audible, total, rms, peak))
                assertEquals("$preset rms", total, rms, 0.05f * total)
                assertTrue("$preset peak $peak", peak <= 1f)
            }
        }
    }

    /** Spectrum integration agrees with the impulse-response sum for the band filters, which the normalization relies on. */
    @Test
    fun integratedPowerMatchesImpulseResponse() {
        for (band in 0 until BAND_COUNT) {
            val sections = bandFilter(band, FS)
            assertEquals("band $band", 1.0, integrated(sections, FS.toDouble()) / impulseEnergy(sections), 1e-3)
        }
    }

    @Test
    fun settingsPairSoundsWithTheirEqualizerApproximation() {
        val custom = List(BAND_COUNT) { 4f }
        assertEquals(custom, Setting.of(Sound.Custom, custom).bandDb)
        assertEquals(slopeBandDb(-3f), Setting.of(Sound.Tone(-3f), custom).bandDb)
        assertEquals(Sound.Grey.bandDb, Setting.of(Sound.Grey, custom).bandDb)
        // Tones snap to the slider, and −0 becomes 0.
        assertEquals(Sound.Tone(-3f), Setting.of(Sound.Tone(-3.4f), custom).sound)
        assertEquals(Sound.Tone(MIN_SLOPE), Setting.of(Sound.Tone(-9f), custom).sound)
        assertEquals(Sound.Tone(0f), Setting.of(Sound.Tone(-0.2f), custom).sound)
        assertEquals(Sound.Tone(-6f), Preset.BROWN.sound)
        assertEquals(Sound.Green, Preset.GREEN.sound)
    }

    @Test
    fun soundsRoundTripThroughTheirCodes() {
        val sounds = (0 until SLOPE_COUNT).map { Sound.Tone(slopeAt(it)) } + listOf(Sound.Grey, Sound.Green, Sound.Custom)
        for (sound in sounds) assertEquals(sound, Sound.fromCode(sound.code))
    }

    /**
     * How far the summed spectrum at each band's center is from its slider,
     * in dB, ignoring overall level (which normalization sets anyway).
     */
    private fun shapeError(bandDb: List<Float>, model: BandModel): List<Float> {
        val gains = bandGains(bandDb.toFloatArray(), model)
        val error = List(BAND_COUNT) { i ->
            val level = (0 until BAND_COUNT).map { j -> model.overlap[i][j] * gains[j] * gains[j] }.sum()
            10 * log10(level) - bandDb[i]
        }
        val mean = error.average().toFloat()
        return error.map { it - mean }
    }

    @Test
    fun spectrumMatchesSlidersAtBandCentres() {
        for (sampleRate in listOf(44_100f, 48_000f)) {
            val model = BandModel(sampleRate)
            for (preset in Preset.entries) {
                val error = shapeError(preset.bandDb(), model)
                assertTrue("$sampleRate $preset: $error", error.all { abs(it) < 0.05f })
            }
        }
    }

    @Test
    fun unreachableEqStaysFiniteAndNonNegative() {
        val model = BandModel(FS)
        // Every other band maxed: the dips between can't get that low.
        val zigzag = FloatArray(BAND_COUNT) { if (it % 2 == 0) MAX_DB else MIN_DB }
        val gains = bandGains(zigzag, model)
        assertTrue(gains.contentToString(), gains.all { it.isFinite() && it >= 0f })
        assertTrue(gains.any { it > 0f })
        // A uniform offset changes nothing: normalization undoes it.
        val low = bandGains(FloatArray(BAND_COUNT) { MIN_DB }, model)
        val flat = bandGains(FloatArray(BAND_COUNT), model)
        for (i in 0 until BAND_COUNT) assertEquals(flat[i], low[i], 1e-5f * flat[i])
    }

    /** The band filters have the Butterworth octave shape: 0 dB at the center, −3 dB at the edges, −13.3 dB an octave away. */
    @Test
    fun bandsAreButterworthOctaves() {
        val edge = sqrt(2.0)
        // Analog Butterworth: 1 / (1 + x⁴) with x = (2 − ½)/(√2 − 1/√2).
        val octaveOff = -10 * log10(1 + (1.5 / sqrt(0.5)).pow(4))
        for (i in 1 until BAND_COUNT - 1) {
            val fc = BAND_FREQS[i].toDouble()
            assertEquals("band $i center", 0.0, db(bandPower(i, fc)), 0.1)
            assertEquals("band $i low edge", -3.01, db(bandPower(i, fc / edge)), 0.05)
            assertEquals("band $i high edge", -3.01, db(bandPower(i, fc * edge)), 0.05)
            // Above ~2 kHz the bilinear transform's warping visibly reshapes the
            // skirts (the edges stay exact: they're pre-warped).
            if (fc <= 2000) assertEquals("band $i octave below", octaveOff, db(bandPower(i, fc / 2)), 0.2)
        }
    }

    /** The lowest band is a low-pass: flat from DC up, −3 dB where the next band takes over, then 12 dB/octave down. */
    @Test
    fun lowestBandIsALowPass() {
        val corner = BAND_FREQS[0] * sqrt(2.0)
        for (f in listOf(0.5, 2.0, 5.0, 10.0)) assertEquals("$f Hz", 0.0, db(bandPower(0, f)), 0.3)
        assertEquals(-3.01, db(bandPower(0, corner)), 0.05)
        // 1 / (1 + 2⁴) an octave above the corner.
        assertEquals(-12.30, db(bandPower(0, 2 * corner)), 0.1)
    }

    /** With every slider level the bands' sum is flat from a few Hz up, since the lowest band reaches DC. */
    @Test
    fun whiteReachesDownToDc() {
        val gains = bandGains(Preset.WHITE.bandDb().toFloatArray(), BandModel(FS))
        fun level(f: Double) = db((0 until BAND_COUNT).sumOf { gains[it] * gains[it] * bandPower(it, f) })
        val reference = level(1000.0)
        for (f in listOf(1.0, 4.0, 10.0, 22.0, 45.0, 90.0)) assertEquals("$f Hz", reference, level(f), 0.6)
    }

    /** Checks the power response against the filter itself: a sine comes out scaled by the predicted amount. */
    @Test
    fun powerResponseMatchesFilteredSine() {
        for ((band, freq) in listOf(0 to 5.0, 0 to 31.25, 1 to 31.25, 3 to 62.5, 6 to 2000.0, 10 to 8000.0)) {
            val cascade = Cascade(bandFilter(band, FS))
            val n = 4 * FS.toInt()
            val buffer = DoubleArray(2 * n)
            for (k in 0 until n) buffer[2 * k] = sin(2 * PI * freq * k / FS)
            cascade.process(buffer, n)
            // Skip the start-up transient; a sine's power is ½.
            val measured = (n / 2 until n).sumOf { buffer[2 * it] * buffer[2 * it] } / (n / 2) / 0.5
            assertEquals("band $band at $freq Hz", 0.0, db(measured / bandPower(band, freq)), 0.1)
        }
    }

    @Test
    fun pinkPresetStepsThreeDbPerBand() {
        val db = Preset.PINK.bandDb()
        assertEquals(0f, db[6])
        for (i in 1 until BAND_COUNT) assertEquals(-3f, db[i] - db[i - 1], 1e-6f)
    }

    @Test
    fun straightLinePresetsSitOnTheToneSlider() {
        for (preset in Preset.entries) {
            val slope = preset.slope ?: continue
            assertEquals(preset, Preset.fromSlope(slope))
            assertTrue(slope in MIN_SLOPE..MAX_SLOPE)
            assertEquals(slopeBandDb(slope), preset.bandDb())
        }
    }

    @Test
    fun nearestSlopeFitsLinesAndCurves() {
        for (preset in Preset.entries) {
            val slope = preset.slope ?: continue
            assertEquals("$preset", slope, nearestSlope(preset.bandDb()))
        }
        val bent = slopeBandDb(-4f).toMutableList().also { it[2] = 0f }
        assertEquals(-4f, nearestSlope(bent))
        // Grey's bass-heavy curve reads as deep; Green's hump as roughly flat.
        assertTrue(nearestSlope(Preset.GREY.bandDb()) <= -3f)
        assertTrue(abs(nearestSlope(Preset.GREEN.bandDb())) <= 2f)
    }

    @Test
    fun slopesFormatWithTrueMinus() {
        assertEquals("−4 dB/octave", formatSlope(-4f))
        assertEquals("0 dB/octave", formatSlope(0f))
        assertEquals("+3 dB/octave", formatSlope(3f))
    }

    @Test
    fun presetsLandOnWholeSliderSteps() {
        for (preset in Preset.entries) {
            val db = preset.bandDb()
            assertEquals("$preset", BAND_COUNT, db.size)
            assertTrue("$preset", db.all { it in MIN_DB..MAX_DB && it == it.toInt().toFloat() })
        }
    }

    @Test
    fun bandLabelsMatchDesktop() {
        assertEquals(
            listOf("16", "31", "63", "125", "250", "500", "1k", "2k", "4k", "8k", "16k"),
            (0 until BAND_COUNT).map(::bandLabel),
        )
    }

    @Test
    fun bandsNearNyquistAreSilent() {
        // At 22.05 kHz, the 16 kHz band is above 0.45 × fs.
        assertEquals(0f, BandModel(22_050f).variances[10])
    }
}
