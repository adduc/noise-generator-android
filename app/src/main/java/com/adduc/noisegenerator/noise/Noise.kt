// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 John Long

/**
 * What the app plays, and the custom equalizer.
 *
 * The noise colors and every tone-slider slope have dedicated generators
 * (see `Color.kt`). This file defines the [Sound] choice between those and a
 * custom EQ, the presets, and the equalizer engine behind "Custom".
 *
 * Equalizer-shaped noise: each octave band gets its own independent white
 * noise source, band-pass filtered and scaled by that band's gain. Because
 * the bands are uncorrelated, their powers simply add, with no phase
 * interaction between bands. Neighbouring filters overlap, though, so each
 * band's gain is solved for such that the *summed* spectrum at every band's
 * center frequency matches its slider.
 *
 * Ported from the desktop app's `noise.rs`.
 */
package com.adduc.noisegenerator.noise

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.math.tan

/** Center frequencies of the octave bands, in Hz. */
val BAND_FREQS = floatArrayOf(
    15.625f, 31.25f, 62.5f, 125f, 250f, 500f, 1000f, 2000f, 4000f, 8000f, 16000f,
)
const val BAND_COUNT = 11

/** Index of the 1 kHz band, which presets pivot around (it stays at 0 dB). */
private const val REFERENCE_BAND = 6

/**
 * Slider range in dB. Wide enough for brown/violet presets (±6 dB/octave)
 * to reach the 16 Hz band, six octaves below the 1 kHz reference.
 */
const val MIN_DB = -36f
const val MAX_DB = 36f

/** Tone slider range in dB/octave, from brown to violet, and its step. */
const val MIN_SLOPE = -6f
const val MAX_SLOPE = 6f
const val SLOPE_STEP = 1f

/** Each band spans one octave, from center/√2 to center·√2. */
private val BAND_EDGE = sqrt(2.0)

/**
 * Bands' upper edges are capped below Nyquist, where the bilinear
 * transform's frequency warping runs off to infinity.
 */
private const val MAX_EDGE = 0.47

/** Iterations of the overlap solve. Each shrinks the error by at least the filters' total overlap (< 0.15). */
private const val SOLVE_ITERATIONS = 40

fun bandLabel(index: Int): String {
    val f = BAND_FREQS[index]
    return if (f >= 1000f) "${(f / 1000f).roundToInt()}k" else "${f.roundToInt()}"
}

/**
 * A straight-line EQ: [slope] dB/octave, pivoting on 1 kHz. Since the bands
 * are an octave apart, the slope is also the step between adjacent sliders.
 */
fun slopeBandDb(slope: Float): List<Float> = List(BAND_COUNT) { i ->
    // Adding 0 turns −0 (e.g. −3 × 0) into +0: boxed Floats compare by bits, so
    // −0 wouldn't equal a slider sitting at 0 when matching saved presets.
    (slope * (i - REFERENCE_BAND)).coerceIn(MIN_DB, MAX_DB) + 0f
}

/**
 * The tone-slider position closest to these levels: the least-squares
 * straight line through them, snapped to the slider's steps and range.
 */
fun nearestSlope(bandDb: List<Float>): Float {
    val meanX = (BAND_COUNT - 1) / 2f
    val meanY = bandDb.sum() / BAND_COUNT
    var num = 0f
    var den = 0f
    bandDb.forEachIndexed { i, db ->
        val dx = i - meanX
        num += dx * (db - meanY)
        den += dx * dx
    }
    return snapSlope(num / den)
}

/** [slope] rounded to the tone slider's steps and range. */
fun snapSlope(slope: Float): Float =
    ((slope / SLOPE_STEP).roundToInt() * SLOPE_STEP).coerceIn(MIN_SLOPE, MAX_SLOPE) + 0f

/** A slope for display, e.g. "−4 dB/octave", with a true minus sign. */
fun formatSlope(slope: Float): String {
    val sign = when {
        slope < 0f -> "−"
        slope > 0f -> "+"
        else -> ""
    }
    val size = abs(slope)
    val number = if (size == size.roundToInt().toFloat()) "${size.roundToInt()}" else "$size"
    return "$sign$number dB/octave"
}

/**
 * Grey as equalizer settings, where the custom EQ starts from when grey is
 * playing. Grey itself has a dedicated generator; this is the nearest the
 * sliders get. It's inverse A-weighting, levelled off below 31 Hz: the curve
 * wants +40 dB there and +57 dB at 16 Hz, past the slider range and steeper
 * than the band filters can shape.
 */
private val GREY_DB = listOf(36f, 36f, 26f, 16f, 9f, 3f, 0f, -1f, -1f, 1f, 7f)

/** Green as equalizer settings: a broad hump centred on 500 Hz. */
private val GREEN_DB = listOf(-27f, -21f, -15f, -9f, -3f, 0f, -3f, -9f, -15f, -21f, -27f)

/** Classic noise colors, each played by its own dedicated generator. */
enum class Preset(
    val label: String,
    val description: String,
    /** Where this preset sits on the tone slider, or null if it isn't a straight line. */
    val slope: Float?,
) {
    WHITE("White", "Equal power at every frequency. Bright, hissy, like TV static.", 0f),
    PINK("Pink", "−3 dB/octave. Equal power per octave, like steady rain.", -3f),
    BROWN("Brown", "−6 dB/octave. Deep, soft rumble, like a waterfall or strong wind.", -6f),
    BLUE("Blue", "+3 dB/octave. Sharp and high-pitched, like a hissing spray.", 3f),
    VIOLET("Violet", "+6 dB/octave. Very high-pitched hiss, mostly treble.", 6f),
    GREY("Grey", "Inverse A-weighting. Every band sounds roughly equally loud.", null),
    GREEN("Green", "A band-pass on 500 Hz, two octaves wide. Soft, mid-range wash.", null);

    /** What plays when this preset is picked. */
    val sound: Sound
        get() = when (this) {
            GREY -> Sound.Grey
            GREEN -> Sound.Green
            else -> Sound.Tone(slope ?: 0f)
        }

    /** The preset's sound with its equalizer approximation. */
    val setting: Setting get() = Setting.of(sound)

    /** The nearest equalizer settings to this preset. */
    fun bandDb(): List<Float> = setting.bandDb

    companion object {
        /** The preset with this label, as written to the settings. */
        fun fromLabel(label: String): Preset? = entries.find { it.label == label }

        /** The straight-line preset with this slope, if one has it. */
        fun fromSlope(slope: Float): Preset? = entries.find { it.slope == slope }
    }
}

/** What the app plays: one of the dedicated generators, or the custom EQ. */
sealed interface Sound {
    /** A straight line of this many dB/octave, on the tone slider's steps. */
    data class Tone(val slope: Float) : Sound

    data object Grey : Sound

    data object Green : Sound

    /** The equalizer's bands. */
    data object Custom : Sound

    /** The dedicated generator's curve, or null for the custom EQ. */
    val curve: Curve?
        get() = when (this) {
            is Tone -> Curve.Slope(slope)
            Grey -> Curve.Grey
            Green -> Curve.Green
            Custom -> null
        }

    /** The equalizer settings nearest this sound, or null for the custom EQ, whose settings are its own. */
    val bandDb: List<Float>?
        get() = when (this) {
            is Tone -> slopeBandDb(slope)
            Grey -> GREY_DB
            Green -> GREEN_DB
            Custom -> null
        }

    /** A small integer for passing the sound to the render thread through an atomic. */
    val code: Int
        get() = when (this) {
            is Tone -> slopeIndex(slope)
            Grey -> GREY_CODE
            Green -> GREEN_CODE
            Custom -> CUSTOM_CODE
        }

    companion object {
        private const val GREY_CODE = 1000
        private const val GREEN_CODE = 1001
        private const val CUSTOM_CODE = 1002

        fun fromCode(code: Int): Sound = when (code) {
            GREY_CODE -> Grey
            GREEN_CODE -> Green
            CUSTOM_CODE -> Custom
            else -> Tone(slopeAt(code.coerceIn(0, SLOPE_COUNT - 1)))
        }
    }
}

/**
 * A sound together with the equalizer settings. For the dedicated
 * generators the equalizer just shows the nearest approximation, ready to
 * tweak from; for the custom EQ it's the sound itself. Build with [of].
 */
data class Setting(val sound: Sound, val bandDb: List<Float>) {
    companion object {
        /**
         * Pairs [sound] with equalizer settings: its own approximation, or
         * [customDb] for the custom EQ. Tones are snapped to the slider.
         */
        fun of(sound: Sound, customDb: List<Float> = List(BAND_COUNT) { 0f }): Setting {
            val snapped = if (sound is Sound.Tone) Sound.Tone(snapSlope(sound.slope)) else sound
            return Setting(snapped, snapped.bandDb ?: customDb)
        }

        val DEFAULT: Setting get() = Preset.WHITE.setting
    }
}

/**
 * One band's filter, two biquads in series. Every band but the lowest is a
 * 4th-order Butterworth band-pass one octave wide: flat across the band,
 * −3 dB at its edges, and falling 12 dB/octave outside it. The lowest band is
 * a low-pass instead, so it reaches all the way down to DC.
 */
internal fun bandFilter(band: Int, sampleRate: Float): List<Section> {
    val freq = BAND_FREQS[band].toDouble()
    // Bands at or near Nyquist can't be represented; leave them silent.
    if (freq >= 0.45 * sampleRate) return listOf(Section.SILENT, Section.SILENT)
    val fs = sampleRate.toDouble()
    val k = 2 * fs
    // Pre-warp the edges so they land exactly where asked after the
    // bilinear transform squeezes the frequency axis.
    fun warp(f: Double) = k * tan(PI * f / fs)

    if (band == 0) {
        // 2nd-order Butterworth low-pass, ω²/(s² + √2·ω·s + ω²), cornered at
        // this band's upper edge: −3 dB right where the next band's lower edge
        // is, and the same 12 dB/octave as the band skirts.
        val corner = warp(freq * BAND_EDGE)
        val lowpass = Section.fromAnalog(0.0, 0.0, corner * corner, sqrt(2.0) * corner, corner * corner, k)
        return listOf(lowpass, Section.IDENTITY)
    }

    val low = warp(freq / BAND_EDGE)
    val high = warp(minOf(freq * BAND_EDGE, MAX_EDGE * fs))
    val centerSq = low * high
    val width = high - low

    // The 2nd-order Butterworth low-pass prototype has poles at (−1 ± j)/√2.
    // Low-pass → band-pass (s → (s² + ω₀²)/(B·s)) turns the upper one, p, into
    // the two roots of s² − p·B·s + ω₀² = 0; the lower one gives their
    // conjugates. Each conjugate pair is one section.
    val half = sqrt(0.5)
    val pb = Complex(-half * width, half * width)
    val pbSq = pb * pb
    val root = Complex(pbSq.re - 4 * centerSq, pbSq.im).sqrt()
    val poles = listOf(
        Complex((pb.re + root.re) / 2, (pb.im + root.im) / 2),
        Complex((pb.re - root.re) / 2, (pb.im - root.im) / 2),
    )
    // The full filter is B²·s² over both denominators: B·s per section.
    // Section for poles q, q̄: s² − 2·Re(q)·s + |q|².
    return poles.map { q -> Section.fromAnalog(0.0, width, 0.0, -2 * q.re, q.re * q.re + q.im * q.im, k) }
}

/**
 * Where a band's slider sets the spectrum level: its center frequency, except
 * for the lowest band. That one is a low-pass reaching down to DC, already
 * ~1 dB down at its nominal center, so it's measured an octave lower, where
 * it's flat.
 */
private fun levelFreq(band: Int): Double =
    if (band == 0) BAND_FREQS[0] / 2.0 else BAND_FREQS[band].toDouble()

/**
 * How the band filters behave at one sample rate. Compute once per stream
 * (it integrates every band's spectrum, so not on a hurried thread) and pass
 * to [bandGains].
 */
class BandModel(sampleRate: Float) {
    /** Each band's output variance for white input, through the infrasound high-pass that ends the chain. */
    internal val variances: FloatArray

    /** The same, counting only content at or above [AUDIBLE_FLOOR_HZ]. */
    internal val audibleVariances: FloatArray

    /**
     * `overlap[i][j]`: band j's power gain at band i's [levelFreq]. The
     * diagonal is about 1 (or 0 for a band silenced near Nyquist).
     */
    internal val overlap: Array<FloatArray>

    init {
        val fs = sampleRate.toDouble()
        val bands = List(BAND_COUNT) { Cascade(bandFilter(it, sampleRate)) }
        val chains = List(BAND_COUNT) { Cascade(bandFilter(it, sampleRate) + infrasoundHighpass(fs)) }
        fun variance(chain: Cascade, low: Double) =
            (WHITE_VARIANCE * integratePower({ f -> chain.powerResponse(f, fs) }, low, fs / 2, fs)).toFloat()
        variances = FloatArray(BAND_COUNT) { variance(chains[it], 0.0) }
        audibleVariances = FloatArray(BAND_COUNT) { variance(chains[it], AUDIBLE_FLOOR_HZ) }
        overlap = Array(BAND_COUNT) { i ->
            FloatArray(BAND_COUNT) { j -> bands[j].powerResponse(levelFreq(i), fs).toFloat() }
        }
    }
}

/**
 * Converts slider positions (dB) into linear per-band amplitudes in [out], so
 * the summed spectrum at each band's center sits at its slider's level, and
 * the output's audible part lands at [TARGET_RMS] whatever the EQ shape
 * (unless that would push the total past [MAX_TOTAL_RMS]).
 * Allocation-free and bounded, so it can run on the audio thread.
 */
fun bandGains(bandDb: FloatArray, model: BandModel, out: FloatArray) {
    // Solve overlap · power = target for non-negative band powers, by projected
    // Gauss–Seidel. The overlap matrix is symmetric and diagonally dominant, so
    // this converges. A target that neighbours already overshoot (a slider far
    // below both its neighbours) can't be met; that band just goes silent.
    // `out` holds the band powers until the end.
    for (i in 0 until BAND_COUNT) out[i] = 10f.pow(bandDb[i] / 10f)
    repeat(SOLVE_ITERATIONS) {
        for (i in 0 until BAND_COUNT) {
            val row = model.overlap[i]
            if (row[i] == 0f) {
                out[i] = 0f
                continue
            }
            var leak = 0f
            for (j in 0 until BAND_COUNT) if (j != i) leak += row[j] * out[j]
            out[i] = ((10f.pow(bandDb[i] / 10f) - leak) / row[i]).coerceAtLeast(0f)
        }
    }
    var audible = 0f
    var total = 0f
    for (i in 0 until BAND_COUNT) {
        audible += out[i] * model.audibleVariances[i]
        total += out[i] * model.variances[i]
    }
    val scale = normalizingGain(audible.toDouble(), total.toDouble())
    for (i in 0 until BAND_COUNT) out[i] = sqrt(out[i]) * scale
}

fun bandGains(bandDb: FloatArray, model: BandModel): FloatArray =
    FloatArray(BAND_COUNT).also { bandGains(bandDb, model, it) }
