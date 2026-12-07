// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 John Long

/**
 * Dedicated generators for the noise colors: white noise through one filter
 * designed to follow that color's ideal curve, rather than the equalizer's
 * eleven bands. Every slope on the tone slider gets one, and so do grey and
 * green. Each matches its curve within about ±0.4 dB from 20 Hz to 20 kHz,
 * then rolls off below ~10 Hz through the shared infrasound high-pass.
 *
 * Ported from the desktop app's `color.rs`.
 */
package com.adduc.noisegenerator.noise

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** Positions on the tone slider, from [MIN_SLOPE] to [MAX_SLOPE]. */
const val SLOPE_COUNT = 13

/** The slope at tone-slider position [index]. */
fun slopeAt(index: Int): Float = MIN_SLOPE + index * SLOPE_STEP

/** The tone-slider position nearest [slope]. */
fun slopeIndex(slope: Float): Int = ((slope - MIN_SLOPE) / SLOPE_STEP).roundToInt().coerceIn(0, SLOPE_COUNT - 1)

/** The slope network places a pole/zero pair this often... */
private const val PAIRS_PER_OCTAVE = 2.0

/** ...from here (well under the infrasound corner, so the slope holds through the audible range)... */
private const val NETWORK_FLOOR_HZ = 1.0

/** ...to twice the sample rate (capped), so the slope is steady up to Nyquist. */
private const val NETWORK_CEILING_HZ = 400_000.0

/**
 * Grey follows inverse A-weighting down to here, then levels off through a
 * 4th-order Butterworth knee: within 0.7 dB of the curve at 31 Hz, but no
 * endless climb (+57 dB at 16 Hz) into infrasound that would eat headroom.
 */
private const val GREY_KNEE_HZ = 25.0

/**
 * Green is a band-pass on the middle of the spectrum, two octaves wide at
 * −3 dB (250 Hz–1 kHz), falling 6 dB/octave beyond.
 */
private const val GREEN_CENTER_HZ = 500.0
private const val GREEN_Q = 2.0 / 3.0

private const val TAU = 2 * PI

/** The curve a color generator follows. */
sealed interface Curve {
    /**
     * A straight line of this many dB/octave: −6 brown, −3 pink, 0 white,
     * +3 blue, +6 violet, or anything between on the tone slider.
     */
    data class Slope(val slope: Float) : Curve

    data object Grey : Curve

    data object Green : Curve
}

/** The ideal power response in dB, up to a constant, before the infrasound high-pass. */
internal fun Curve.idealDb(freq: Double): Double = when (this) {
    is Curve.Slope -> slope * log2(freq)
    Curve.Grey -> -aWeightingDb(freq) - 10 * log10(1 + (GREY_KNEE_HZ / freq).pow(8))
    Curve.Green -> {
        val x = GREEN_Q * (freq / GREEN_CENTER_HZ - GREEN_CENTER_HZ / freq)
        -10 * log10(1 + x * x)
    }
}

/** The filter that shapes white noise into this curve, before the top-end correction and the infrasound high-pass. */
private fun Curve.design(sampleRate: Double): List<Section> = when (this) {
    is Curve.Slope -> slopeNetwork(slope.toDouble(), sampleRate)
    Curve.Grey -> {
        // Inverse A-weighting: A-weighting's poles become zeros, and its
        // four zeros at DC become the knee's four Butterworth poles.
        fun z(f: Double) = matchedReal(f, sampleRate)
        val w = TAU * GREY_KNEE_HZ
        listOf(
            Section.realRoots(z(20.6), z(20.6), 0.0, 0.0),
            Section.realRoots(z(107.7), z(737.9), 0.0, 0.0),
            Section.realRoots(z(12194.0), z(12194.0), 0.0, 0.0),
        ) + (0 until 2).map { k ->
            val angle = PI * (2 * k + 5) / 8
            Section.polePair(matchedComplex(Complex(w * cos(angle), w * sin(angle)), sampleRate))
        }
    }
    Curve.Green -> {
        // (ω₀/Q)·s / (s² + (ω₀/Q)·s + ω₀²): a zero at DC and one pole pair.
        val w0 = TAU * GREEN_CENTER_HZ
        val decay = w0 / (2 * GREEN_Q)
        val pole = Complex(-decay, sqrt(w0 * w0 - decay * decay))
        listOf(
            Section.realRoots(1.0, 0.0, 0.0, 0.0),
            Section.polePair(matchedComplex(pole, sampleRate)),
        )
    }
}

/** A-weighting in dB (IEC 61672), 0 dB at 1 kHz. */
private fun aWeightingDb(freq: Double): Double {
    val f2 = freq * freq
    fun sq(x: Double) = x * x
    val ra = sq(12194.0) * f2 * f2 /
        ((f2 + sq(20.6)) * sqrt((f2 + sq(107.7)) * (f2 + sq(737.9))) * (f2 + sq(12194.0)))
    return 20 * log10(ra) + 2
}

/**
 * A network of real poles and zeros, alternating and evenly spaced in log
 * frequency. Each pole turns the response down 6 dB/octave and each zero
 * turns it back up, so placing every zero |slope|/6 of the way to the next
 * pole averages out to exactly [slope] dB/octave (for a negative slope; a
 * positive one puts the zeros first). Two pairs per octave keep the ripple
 * to a few hundredths of a dB.
 */
private fun slopeNetwork(slope: Double, sampleRate: Double): List<Section> {
    val fraction = abs(slope) / 6
    if (fraction == 0.0) return emptyList()
    val ratio = 2.0.pow(1 / PAIRS_PER_OCTAVE)
    val top = minOf(2 * sampleRate, NETWORK_CEILING_HZ)
    // (zero, pole) pairs in the z-plane.
    val pairs = ArrayList<Pair<Double, Double>>()
    var freq = NETWORK_FLOOR_HZ
    while (freq < top) {
        val first = freq
        val second = freq * ratio.pow(fraction)
        val (zero, pole) = if (slope < 0) second to first else first to second
        pairs += matchedReal(zero, sampleRate) to matchedReal(pole, sampleRate)
        freq *= ratio
    }
    // Two first-order pairs per biquad.
    return pairs.chunked(2).map { chunk ->
        val (z1, p1) = chunk[0]
        val (z2, p2) = chunk.getOrElse(1) { 0.0 to 0.0 }
        Section.realRoots(z1, z2, p1, p2)
    }
}

/**
 * How far [sections] stray from [curve] between 1 kHz and the top of the
 * audible range, as the worst error in dB (levels relative to 1 kHz).
 */
private fun topError(sections: Cascade, curve: Curve, sampleRate: Double): Double {
    val high = minOf(20_000.0, 0.47 * sampleRate)
    fun db(f: Double) = 10 * log10(sections.powerResponse(f, sampleRate)) - curve.idealDb(f)
    val reference = db(1000.0)
    return (0..48).maxOf { k -> abs(db(1000 * (high / 1000).pow(k / 48.0)) - reference) }
}

/**
 * A first-order section, fitted per curve, that undoes how the matched-Z
 * transform bends the top octave: a zero at −t trims the highs (t > 0), a
 * pole at −|t| lifts them (t < 0). For brown, this is the difference between
 * integrated white noise, +2.6 dB at 20 kHz, and a true 1/f² curve.
 */
private fun topCorrection(sections: List<Section>, curve: Curve, sampleRate: Double): Section {
    fun section(t: Double) =
        if (t >= 0) Section.realRoots(-t, 0.0, 0.0, 0.0) else Section.realRoots(0.0, 0.0, t, 0.0)
    fun error(t: Double) = topError(Cascade(sections + section(t)), curve, sampleRate)
    // Coarse scan, then golden-section refinement around the best point.
    val span = 0.6
    val steps = 60
    val step = 2 * span / steps
    val best = (0..steps).map { -span + it * step }.minBy(::error)
    var lo = best - step
    var hi = best + step
    val golden = (sqrt(5.0) - 1) / 2
    repeat(30) {
        val m1 = hi - golden * (hi - lo)
        val m2 = lo + golden * (hi - lo)
        if (error(m1) < error(m2)) hi = m2 else lo = m1
    }
    return section((lo + hi) / 2)
}

/**
 * One color's generator as designed: its filter and the gain that
 * normalizes its loudness. Immutable, so it's shared between threads;
 * [ColorVoice] runs it.
 */
internal class ColorDesign(curve: Curve, sampleRate: Float) {
    val sections: List<Section>
    val gain: Double

    init {
        val fs = sampleRate.toDouble()
        val shape = curve.design(fs)
        sections = shape + topCorrection(shape, curve, fs) + infrasoundHighpass(fs)
        val cascade = Cascade(sections)
        val power = { f: Double -> cascade.powerResponse(f, fs) }
        val total = WHITE_VARIANCE * integratePower(power, 0.0, fs / 2, fs)
        val audible = WHITE_VARIANCE * integratePower(power, AUDIBLE_FLOOR_HZ, fs / 2, fs)
        gain = normalizingGain(audible, total).toDouble()
    }

    /** Output power response, gain included. */
    fun powerResponse(freq: Double, sampleRate: Double): Double =
        Cascade(sections).powerResponse(freq, sampleRate) * gain * gain
}
