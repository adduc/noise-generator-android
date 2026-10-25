// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 John Long

/**
 * Equalizer-shaped noise. Each octave band gets its own independent white
 * noise source, band-pass filtered and scaled by that band's gain. Because
 * the bands are uncorrelated, their powers simply add: a slider's dB value
 * is exactly the level of that band, with no phase interaction between bands.
 *
 * Ported from the desktop app's `noise.rs`, reworked to render in blocks
 * rather than a sample at a time, which costs less CPU.
 */
package com.adduc.noisegenerator.noise

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** Center frequencies of the octave bands, in Hz. */
val BAND_FREQS = floatArrayOf(
    31.25f, 62.5f, 125f, 250f, 500f, 1000f, 2000f, 4000f, 8000f, 16000f,
)
const val BAND_COUNT = 10

/** Index of the 1 kHz band, which presets pivot around (it stays at 0 dB). */
private const val REFERENCE_BAND = 5

/** Slider range in dB. Wide enough for brown/violet presets (±6 dB/octave). */
const val MIN_DB = -30f
const val MAX_DB = 30f

/** Output RMS after normalization, so the EQ changes tone but not loudness. */
internal const val TARGET_RMS = 0.15f

/** An octave-wide band has Q = √2. */
private val BAND_Q = sqrt(2f)

/** Variance of a uniform [-1, 1) white noise sample. */
private const val WHITE_VARIANCE = 1f / 3f

/** A gain this close to its target, relative to it, counts as there. */
private const val SETTLED = 1e-4f

fun bandLabel(index: Int): String {
    val f = BAND_FREQS[index]
    return if (f >= 1000f) "${(f / 1000f).roundToInt()}k" else "${f.roundToInt()}"
}

/** Classic noise colors, expressed as a constant EQ slope. */
enum class Preset(
    val label: String,
    val description: String,
    /**
     * Slope relative to white noise. Since each band is an octave, the
     * slope in dB/octave is also the step between adjacent sliders.
     */
    private val slopeDbPerOctave: Float,
) {
    WHITE("White", "Equal power at every frequency. Bright, hissy, like TV static.", 0f),
    PINK("Pink", "−3 dB/octave. Equal power per octave, like steady rain.", -3f),
    BROWN("Brown", "−6 dB/octave. Deep, soft rumble, like a waterfall or strong wind.", -6f),
    BLUE("Blue", "+3 dB/octave. Sharp and high-pitched, like a hissing spray.", 3f),
    VIOLET("Violet", "+6 dB/octave. Very high-pitched hiss, mostly treble.", 6f);

    fun bandDb(): FloatArray = FloatArray(BAND_COUNT) { i ->
        // Adding 0 turns −0 (e.g. −3 × 0) into +0: boxed Floats compare by bits, so
        // −0 wouldn't equal a slider sitting at 0 when matching saved presets.
        (slopeDbPerOctave * (i - REFERENCE_BAND)).coerceIn(MIN_DB, MAX_DB) + 0f
    }

    companion object {
        /** The preset with this label, as written to the settings. */
        fun fromLabel(label: String): Preset? = entries.find { it.label == label }
    }
}

/** RBJ "constant 0 dB peak gain" band-pass biquad. */
private class BandPass(freq: Float, q: Float, sampleRate: Float) {
    private val b0: Float
    private val a1: Float
    private val a2: Float
    // Filter state for the left and right channels.
    private var l1 = 0f
    private var l2 = 0f
    private var r1 = 0f
    private var r2 = 0f

    /** Output variance for unit-variance white input: Σh[n]². */
    val noiseGain: Float

    init {
        // Bands at or near Nyquist can't be represented; leave them silent.
        if (freq >= 0.45f * sampleRate) {
            b0 = 0f; a1 = 0f; a2 = 0f; noiseGain = 0f
        } else {
            val w0 = (2 * PI).toFloat() * freq / sampleRate
            val alpha = sin(w0) / (2f * q)
            val a0 = 1f + alpha
            b0 = alpha / a0
            a1 = -2f * cos(w0) / a0
            a2 = (1f - alpha) / a0
            // This filter equals (1 − allpass)/2, which makes Σh² = α / (1 + α).
            noiseGain = alpha / (1f + alpha)
        }
    }

    /**
     * Filters fresh noise from [left] and [right] and adds it into the
     * interleaved stereo [out] for [frames] frames, with the gain gliding
     * from [gain] toward [target] by [smoothing] per sample. Returns the
     * gain reached.
     *
     * Working a whole block per band, rather than every band per sample,
     * keeps the filter state in locals instead of fields. Each channel's
     * output depends on its previous one, so doing both in one loop lets
     * the CPU overlap the two instead of waiting on each in turn.
     */
    fun addTo(
        out: FloatArray,
        frames: Int,
        left: XorShift32,
        right: XorShift32,
        gain: Float,
        target: Float,
        smoothing: Float,
    ): Float {
        // Once the glide is inaudibly close, finish it and skip the per-sample step.
        val settled = abs(target - gain) <= SETTLED * target
        var g = if (settled) target else gain
        if (noiseGain == 0f) return g
        var l1 = l1
        var l2 = l2
        var r1 = r1
        var r2 = r2
        var s = 0
        for (n in 0 until frames) {
            if (!settled) g += (target - g) * smoothing
            // Transposed direct form II. The numerator is b0·(1 − z⁻²), so b1 = 0 and b2 = −b0.
            val xl = left.nextFloat()
            val xr = right.nextFloat()
            val yl = b0 * xl + l1
            val yr = b0 * xr + r1
            l1 = l2 - a1 * yl
            r1 = r2 - a1 * yr
            l2 = -b0 * xl - a2 * yl
            r2 = -b0 * xr - a2 * yr
            out[s] += yl * g
            out[s + 1] += yr * g
            s += 2
        }
        this.l1 = l1
        this.l2 = l2
        this.r1 = r1
        this.r2 = r2
        return g
    }
}

/**
 * Each band's output variance for white input, which depends only on the
 * sample rate. Compute once and pass to [bandGains].
 */
fun bandVariances(sampleRate: Float): FloatArray = FloatArray(BAND_COUNT) { i ->
    WHITE_VARIANCE * BandPass(BAND_FREQS[i], BAND_Q, sampleRate).noiseGain
}

/**
 * Converts slider positions (dB) into linear per-band amplitudes in [out],
 * scaled so the summed output lands at [TARGET_RMS] whatever the EQ shape.
 * Allocation-free, so it can run on the audio thread.
 */
fun bandGains(bandDb: FloatArray, bandVariances: FloatArray, out: FloatArray) {
    var variance = 0f
    for (i in 0 until BAND_COUNT) {
        val gain = 10f.pow(bandDb[i] / 20f)
        out[i] = gain
        variance += gain * gain * bandVariances[i]
    }
    if (variance > 0f) {
        val scale = TARGET_RMS / sqrt(variance)
        for (i in 0 until BAND_COUNT) out[i] *= scale
    }
}

fun bandGains(bandDb: FloatArray, bandVariances: FloatArray): FloatArray =
    FloatArray(BAND_COUNT).also { bandGains(bandDb, bandVariances, it) }

/**
 * xorshift32: tiny, fast, allocation-free PRNG. Plenty random for audio,
 * and safe to call from the real-time audio thread.
 */
private class XorShift32(private var state: Int) {
    fun nextFloat(): Float {
        var x = state
        x = x xor (x shl 13)
        x = x xor (x ushr 17)
        x = x xor (x shl 5)
        state = x
        // The top 24 bits as a signed value, scaled to [-1, 1). Exact in a Float.
        return (x shr 8) * (1f / (1 shl 23))
    }
}

/** One-pole smoothing coefficient for a ~20 ms glide, so changes don't click or "zipper". */
fun smoothing(sampleRate: Float): Float = 1f - exp(-1f / (0.02f * sampleRate))

/**
 * Stereo noise. [gains] are the starting linear band amplitudes, as
 * produced by [bandGains]; later changes glide toward their new values.
 */
class NoiseGenerator(sampleRate: Float, gains: FloatArray) {
    // Each channel has its own noise source: uncorrelated left/right noise
    // sounds wide and enveloping instead of sitting in the middle.
    private val left = XorShift32(0x9E37_79B9.toInt())
    private val right = XorShift32(0x9E37_79B9.toInt() * 2)
    private val bands = Array(BAND_COUNT) { BandPass(BAND_FREQS[it], BAND_Q, sampleRate) }
    private val gains = gains.copyOf()
    private val smoothing = smoothing(sampleRate)

    /** Writes [frames] interleaved stereo frames into [out], with the band gains gliding toward [targets]. */
    fun render(out: FloatArray, frames: Int, targets: FloatArray) {
        out.fill(0f, 0, 2 * frames)
        for (i in 0 until BAND_COUNT) {
            // The bands draw from the same sources, but never the same sample, so they stay uncorrelated.
            gains[i] = bands[i].addTo(out, frames, left, right, gains[i], targets[i], smoothing)
        }
    }
}
