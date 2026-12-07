// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 John Long

/**
 * Building blocks shared by the noise generators: biquad sections and
 * cascades of them, the infrasound high-pass every generator ends with,
 * spectrum integration for loudness normalization, and the random source.
 *
 * Ported from the desktop app's `dsp.rs`. Filters run a whole block per
 * section rather than every section per sample, which costs less CPU.
 */
package com.adduc.noisegenerator.noise

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan
import kotlin.math.withSign

/**
 * Output RMS after normalization, so changing the sound changes its tone
 * but not its loudness. Only content at or above [AUDIBLE_FLOOR_HZ] counts.
 */
internal const val TARGET_RMS = 0.15f

/**
 * Normalization ignores content below this. Infrasound is felt more than
 * heard, so counting it would turn bass-heavy sounds' audible part down.
 */
internal const val AUDIBLE_FLOOR_HZ = 20.0

/**
 * The most total output RMS, infrasound included, that normalization may
 * produce. Peaks of Gaussian-like noise rarely pass 5.5× RMS, so this keeps
 * full volume clear of clipping. Only sounds heavy in infrasound reach it,
 * and their audible part then sits a little under [TARGET_RMS].
 */
internal const val MAX_TOTAL_RMS = 0.18f

/**
 * Corner of the infrasound high-pass every generator ends with: 4th-order
 * Butterworth, so −0.5 dB at 12 Hz (about the lowest anyone hears), −1.8 dB
 * at 10 Hz, and −21 dB at 5 Hz. Below that is only rumble that eats headroom.
 */
internal const val INFRASOUND_CORNER_HZ = 9.2

/** Variance of a uniform [-1, 1) white noise sample. */
internal const val WHITE_VARIANCE = 1.0 / 3.0

private const val TAU = 2 * PI

/**
 * One biquad section's coefficients, (b0 + b1·z⁻¹ + b2·z⁻²) / (1 + a1·z⁻¹ + a2·z⁻²).
 * Its state lives in whatever runs it (see [Cascade]). Doubles: low-frequency
 * poles sit so close to the unit circle that float coefficients would detune
 * them by a few percent.
 */
internal class Section(
    val b0: Double,
    val b1: Double,
    val b2: Double,
    val a1: Double,
    val a2: Double,
) {
    /** Power gain |H|² at [w] radians per sample. */
    fun powerResponse(w: Double): Double = powerAt(Phasor(w))

    fun powerAt(e: Phasor): Double {
        fun magSq(c0: Double, c1: Double, c2: Double): Double {
            val re = c0 + c1 * e.cos1 + c2 * e.cos2
            val im = c1 * e.sin1 + c2 * e.sin2
            return re * re + im * im
        }
        return magSq(b0, b1, b2) / magSq(1.0, a1, a2)
    }

    /** True for the all-zero section that silences a band. */
    val isSilent: Boolean get() = b0 == 0.0 && b1 == 0.0 && b2 == 0.0

    companion object {
        /** Passes its input through unchanged. */
        val IDENTITY = Section(1.0, 0.0, 0.0, 0.0, 0.0)

        /** Outputs nothing. */
        val SILENT = Section(0.0, 0.0, 0.0, 0.0, 0.0)

        /**
         * Digitizes the analog section (n2·s² + n1·s + n0) / (s² + a·s + b)
         * with the bilinear transform s = k·(1 − z⁻¹)/(1 + z⁻¹), k = 2·sample rate.
         */
        fun fromAnalog(n2: Double, n1: Double, n0: Double, a: Double, b: Double, k: Double): Section {
            val kk = k * k
            val d0 = kk + a * k + b
            return Section(
                b0 = (n2 * kk + n1 * k + n0) / d0,
                b1 = 2 * (n0 - n2 * kk) / d0,
                b2 = (n2 * kk - n1 * k + n0) / d0,
                a1 = 2 * (b - kk) / d0,
                a2 = (kk - a * k + b) / d0,
            )
        }

        /**
         * (1 − z₁·z⁻¹)(1 − z₂·z⁻¹) / ((1 − p₁·z⁻¹)(1 − p₂·z⁻¹)) for real roots in
         * the z-plane. A root of 0 contributes nothing.
         */
        fun realRoots(z1: Double, z2: Double, p1: Double, p2: Double) =
            Section(1.0, -(z1 + z2), z1 * z2, -(p1 + p2), p1 * p2)

        /** An all-pole section for the conjugate pair of [pole] (z-plane). */
        fun polePair(pole: Complex) =
            Section(1.0, 0.0, 0.0, -2 * pole.re, pole.re * pole.re + pole.im * pole.im)
    }
}

/** cos and sin of w and 2w, shared by every section evaluated at one frequency. */
internal class Phasor(w: Double) {
    val cos1 = cos(w)
    val sin1 = sin(w)
    val cos2 = cos(2 * w)
    val sin2 = sin(2 * w)
}

/**
 * Biquads in series, with separate state for the left and right channels.
 * Each [process] call is one block, run a section at a time: the section's
 * coefficients and state stay in locals, and the two channels' independent
 * chains overlap in the CPU.
 */
internal class Cascade(val sections: List<Section>) {
    /** Per section: left z1, z2, right z1, z2. */
    private val state = DoubleArray(4 * sections.size)

    /** A copy with the same coefficients and clear state. */
    fun fresh() = Cascade(sections)

    /** Power gain |H(f)|² at [freq] Hz. */
    fun powerResponse(freq: Double, sampleRate: Double): Double {
        val e = Phasor(TAU * freq / sampleRate)
        var product = 1.0
        for (s in sections) product *= s.powerAt(e)
        return product
    }

    /** Filters the first [frames] interleaved stereo frames of [buffer] in place. */
    fun process(buffer: DoubleArray, frames: Int) {
        for (i in sections.indices) {
            val s = sections[i]
            val b0 = s.b0
            val b1 = s.b1
            val b2 = s.b2
            val a1 = s.a1
            val a2 = s.a2
            var l1 = state[4 * i]
            var l2 = state[4 * i + 1]
            var r1 = state[4 * i + 2]
            var r2 = state[4 * i + 3]
            var n = 0
            val end = 2 * frames
            while (n < end) {
                // Transposed direct form II.
                val xl = buffer[n]
                val xr = buffer[n + 1]
                val yl = b0 * xl + l1
                val yr = b0 * xr + r1
                l1 = b1 * xl - a1 * yl + l2
                r1 = b1 * xr - a1 * yr + r2
                l2 = b2 * xl - a2 * yl
                r2 = b2 * xr - a2 * yr
                buffer[n] = yl
                buffer[n + 1] = yr
                n += 2
            }
            state[4 * i] = l1
            state[4 * i + 1] = l2
            state[4 * i + 2] = r1
            state[4 * i + 3] = r2
        }
    }
}

/**
 * z-plane position of a real analog root at [freq] Hz, by the matched-Z
 * transform (s = −2πf ↦ z = e^(−2πf/fs)).
 */
internal fun matchedReal(freq: Double, sampleRate: Double): Double = exp(-TAU * freq / sampleRate)

/** z-plane position of the analog root [s] (rad/s), by the matched-Z transform. */
internal fun matchedComplex(s: Complex, sampleRate: Double): Complex {
    val r = exp(s.re / sampleRate)
    val angle = s.im / sampleRate
    return Complex(r * cos(angle), r * sin(angle))
}

/** The two sections of the infrasound high-pass (see [INFRASOUND_CORNER_HZ]). */
internal fun infrasoundHighpass(sampleRate: Double): List<Section> {
    val k = 2 * sampleRate
    val corner = k * tan(PI * INFRASOUND_CORNER_HZ / sampleRate)
    // 4th-order Butterworth: two sections with Q = 1/(2·cos(π/8)) and 1/(2·cos(3π/8)).
    return listOf(PI / 8, 3 * PI / 8).map { angle ->
        val q = 1 / (2 * cos(angle))
        Section.fromAnalog(1.0, 0.0, 0.0, corner / q, corner * corner, k)
    }
}

/**
 * Share of white noise's power that passes a filter with power response
 * [power] between [low] and [high] Hz: (2/fs)·∫|H(f)|² df. Over the whole
 * band (0 Hz to Nyquist) this is the filter's noise gain, Σh[n]².
 *
 * Simpson's rule, linear below 1 Hz and in log frequency above it, so a
 * few thousand points resolve both the bass and narrow features up high.
 */
internal inline fun integratePower(power: (Double) -> Double, low: Double, high: Double, sampleRate: Double): Double {
    val split = 1.0
    var total = 0.0
    if (low < split) total += simpson(power, low, min(high, split), 200)
    if (high > split) {
        // ∫P(f) df = ∫P(eᵘ)·eᵘ du.
        total += simpson({ u -> val f = exp(u); power(f) * f }, ln(maxOf(low, split)), ln(high), 6000)
    }
    return total * 2 / sampleRate
}

internal inline fun simpson(f: (Double) -> Double, a: Double, b: Double, steps: Int): Double {
    val h = (b - a) / steps
    var sum = 0.0
    for (n in 0..steps) {
        val weight = when {
            n == 0 || n == steps -> 1.0
            n % 2 == 1 -> 4.0
            else -> 2.0
        }
        sum += weight * f(a + n * h)
    }
    return sum * h / 3
}

/**
 * The linear gain that brings a sound to [TARGET_RMS] (counting only its
 * audible part), without letting its total pass [MAX_TOTAL_RMS]. Both
 * arguments are output variances at unit gain.
 */
internal fun normalizingGain(audibleVariance: Double, totalVariance: Double): Float {
    if (audibleVariance <= 0.0) return 0f
    val target = TARGET_RMS / sqrt(audibleVariance)
    val ceiling = MAX_TOTAL_RMS / sqrt(totalVariance)
    return min(target, ceiling).toFloat()
}

/** Just enough complex arithmetic for pole calculations. */
internal data class Complex(val re: Double, val im: Double) {
    operator fun times(o: Complex) = Complex(re * o.re - im * o.im, re * o.im + im * o.re)

    fun sqrt(): Complex {
        val r = hypot(re, im)
        return Complex(sqrt((r + re) / 2), sqrt((r - re) / 2).withSign(im))
    }
}

/**
 * xorshift32: tiny, fast, allocation-free PRNG. Plenty random for audio,
 * and safe to call from the real-time audio thread.
 */
internal class XorShift32(private var state: Int) {
    fun nextFloat(): Float {
        var x = state
        x = x xor (x shl 13)
        x = x xor (x ushr 17)
        x = x xor (x shl 5)
        state = x
        // The top 24 bits as a signed value, scaled to [-1, 1). Exact in a Float.
        return (x shr 8) * (1f / (1 shl 23))
    }

    /** Fills the first [frames] frames of interleaved stereo [buffer], this source on [channel]. */
    fun fill(buffer: DoubleArray, frames: Int, channel: Int) {
        var n = channel
        val end = 2 * frames
        while (n < end) {
            buffer[n] = nextFloat().toDouble()
            n += 2
        }
    }
}
