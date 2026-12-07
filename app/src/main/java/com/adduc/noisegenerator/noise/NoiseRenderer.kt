// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 John Long

package com.adduc.noisegenerator.noise

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import java.util.concurrent.atomic.AtomicReferenceArray

internal const val CHANNELS = 2

/** A master gain this close to its target counts as there. */
private const val MASTER_SETTLED = 1e-6f

/** A band gain this close to its target, relative to it, counts as there. */
private const val BAND_SETTLED = 1e-4f

/** How long a new voice runs, silently, before it's heard, so its filters have settled. */
private const val WARMUP_SECONDS = 0.085f

/** Crossfade length when switching sounds. */
private const val FADE_SECONDS = 0.04f

/** One-pole smoothing coefficient for a ~20 ms glide, so changes don't click or "zipper". */
fun smoothing(sampleRate: Float): Float = 1f - exp(-1f / (0.02f * sampleRate))

/** Something that renders one sound into interleaved stereo blocks. */
internal sealed interface Voice {
    /**
     * Overwrites the first [frames] frames of [out] with this voice, at its
     * normalized level. [left] and [right] are the channels' noise sources;
     * the custom EQ's band gains glide toward [bandTargets].
     */
    fun render(out: DoubleArray, frames: Int, left: XorShift32, right: XorShift32, bandTargets: FloatArray)
}

/** Runs a [ColorDesign]: white noise through its filter. */
internal class ColorVoice(design: ColorDesign) : Voice {
    private val cascade = Cascade(design.sections)
    private val gain = design.gain

    override fun render(out: DoubleArray, frames: Int, left: XorShift32, right: XorShift32, bandTargets: FloatArray) {
        left.fill(out, frames, 0)
        right.fill(out, frames, 1)
        cascade.process(out, frames)
        for (n in 0 until 2 * frames) out[n] *= gain
    }
}

/**
 * The custom EQ's generator: each band's filter on its own noise, scaled by
 * its gain and summed, then the infrasound high-pass.
 */
internal class BandVoice(sampleRate: Float, gains: FloatArray) : Voice {
    /** Each band's two sections (see [bandFilter]). */
    private val bands = List(BAND_COUNT) { bandFilter(it, sampleRate) }
    private val silent = BooleanArray(BAND_COUNT) { bands[it][0].isSilent }

    /** Per band, per section: left z1, z2, right z1, z2. */
    private val state = DoubleArray(BAND_COUNT * 8)
    private val highpass = Cascade(infrasoundHighpass(sampleRate.toDouble()))
    private val gains = gains.copyOf()
    private val smoothing = smoothing(sampleRate)

    override fun render(out: DoubleArray, frames: Int, left: XorShift32, right: XorShift32, bandTargets: FloatArray) {
        out.fill(0.0, 0, 2 * frames)
        for (b in 0 until BAND_COUNT) {
            val target = bandTargets[b]
            // Once the glide is inaudibly close, finish it and skip the per-sample step.
            val settled = abs(target - gains[b]) <= BAND_SETTLED * target
            gains[b] = if (silent[b]) target else addBand(b, out, frames, left, right, if (settled) target else gains[b], target, settled)
        }
        highpass.process(out, frames)
    }

    /**
     * Adds band [b] into [out]: fresh noise from [left] and [right] (so the
     * bands stay uncorrelated), through both of its sections, with its gain
     * gliding from [gain] toward [target]. Returns the gain reached.
     *
     * One loop per band, rather than a pass per section, keeps the noise, both
     * sections' state and the gain in registers. This is the custom EQ's
     * inner loop, and the most expensive one in the app.
     */
    private fun addBand(
        b: Int,
        out: DoubleArray,
        frames: Int,
        left: XorShift32,
        right: XorShift32,
        gain: Float,
        target: Float,
        settled: Boolean,
    ): Float {
        val (s, t) = bands[b]
        val sb0 = s.b0; val sb1 = s.b1; val sb2 = s.b2; val sa1 = s.a1; val sa2 = s.a2
        val tb0 = t.b0; val tb1 = t.b1; val tb2 = t.b2; val ta1 = t.a1; val ta2 = t.a2
        val i = 8 * b
        var sl1 = state[i]; var sl2 = state[i + 1]; var sr1 = state[i + 2]; var sr2 = state[i + 3]
        var tl1 = state[i + 4]; var tl2 = state[i + 5]; var tr1 = state[i + 6]; var tr2 = state[i + 7]
        var g = gain
        var n = 0
        for (frame in 0 until frames) {
            if (!settled) g += (target - g) * smoothing
            // Transposed direct form II, twice.
            val xl = left.nextFloat().toDouble()
            val xr = right.nextFloat().toDouble()
            val ul = sb0 * xl + sl1
            val ur = sb0 * xr + sr1
            sl1 = sb1 * xl - sa1 * ul + sl2
            sr1 = sb1 * xr - sa1 * ur + sr2
            sl2 = sb2 * xl - sa2 * ul
            sr2 = sb2 * xr - sa2 * ur
            val yl = tb0 * ul + tl1
            val yr = tb0 * ur + tr1
            tl1 = tb1 * ul - ta1 * yl + tl2
            tr1 = tb1 * ur - ta1 * yr + tr2
            tl2 = tb2 * ul - ta2 * yl
            tr2 = tb2 * ur - ta2 * yr
            out[n] += yl * g
            out[n + 1] += yr * g
            n += 2
        }
        state[i] = sl1; state[i + 1] = sl2; state[i + 2] = sr1; state[i + 3] = sr2
        state[i + 4] = tl1; state[i + 5] = tl2; state[i + 6] = tr1; state[i + 7] = tr2
        return g
    }
}

/**
 * Every generator's design for one sample rate. Designing integrates each
 * filter's spectrum, which is too slow to do while a block is due, so the
 * playing sound is designed up front ([require]) and the rest in the
 * background ([designAll]). Safe to share between threads.
 */
class SoundBank(val sampleRate: Float) {
    /** The tone slopes by slider position, then grey, then green. */
    private val colors = AtomicReferenceArray<ColorDesign>(SLOPE_COUNT + 2)

    @Volatile private var bandModel: BandModel? = null

    private fun index(curve: Curve) = when (curve) {
        is Curve.Slope -> slopeIndex(curve.slope)
        Curve.Grey -> SLOPE_COUNT
        Curve.Green -> SLOPE_COUNT + 1
    }

    /** True if [sound] can start without designing anything. */
    fun isReady(sound: Sound): Boolean =
        sound.curve?.let { colors.get(index(it)) != null } ?: (bandModel != null)

    /** Designs [sound]'s generator now if it isn't already. */
    fun require(sound: Sound) {
        when (val curve = sound.curve) {
            null -> model()
            else -> color(curve)
        }
    }

    internal fun color(curve: Curve): ColorDesign {
        val i = index(curve)
        colors.get(i)?.let { return it }
        // Two threads may both design it; they get the same result.
        val design = ColorDesign(curve, sampleRate)
        colors.compareAndSet(i, null, design)
        return colors.get(i)
    }

    fun model(): BandModel = bandModel ?: BandModel(sampleRate).also { bandModel = it }

    /** Designs everything not yet designed. */
    fun designAll() {
        model()
        for (i in 0 until SLOPE_COUNT) color(Curve.Slope(slopeAt(i)))
        color(Curve.Grey)
        color(Curve.Green)
    }
}

/**
 * Renders [NoiseEngine]'s interleaved stereo blocks: the current sound, a
 * crossfade when it changes, and the master gain. Free of Android APIs, so
 * tests can run and time it.
 */
class NoiseRenderer(
    sampleRate: Float,
    sound: Sound,
    bandDb: List<Float>,
    private val framesPerBlock: Int,
    private val bank: SoundBank = SoundBank(sampleRate),
) {
    // Each channel has its own noise source: uncorrelated left/right noise
    // sounds wide and enveloping instead of sitting in the middle.
    private val left = XorShift32(0x9E37_79B9.toInt())
    private val right = XorShift32(0x9E37_79B9.toInt() * 2)
    private val smoothing = smoothing(sampleRate)
    private val sampleRate = sampleRate
    private val work = DoubleArray(framesPerBlock * CHANNELS)
    private val fadeWork = DoubleArray(framesPerBlock * CHANNELS)

    private val bandDb = bandDb.toFloatArray()
    private val bandTargets = FloatArray(BAND_COUNT)
    private var bandTargetsStale = true

    /** The sound playing, and the one asked for (switched to when it's ready). */
    var sound: Sound = sound
        private set
    private var wanted: Sound = sound

    private var voice: Voice
    private var fading: Voice? = null
    private val fadeLength = (FADE_SECONDS * sampleRate).toInt().coerceAtLeast(1)
    private var fadeLeft = 0

    /** Overall gain, gliding toward each block's target so play/pause fade. */
    var master = 0f
        private set

    init {
        bank.require(sound)
        voice = startVoice(sound)
    }

    fun setBandDb(bandDb: List<Float>) {
        for (i in 0 until BAND_COUNT) {
            if (this.bandDb[i] != bandDb[i]) {
                this.bandDb[i] = bandDb[i]
                bandTargetsStale = true
            }
        }
    }

    /** Switches to [sound] with a crossfade, once its generator is designed. */
    fun setSound(sound: Sound) {
        wanted = sound
    }

    /** Drops the master gain to silence at once, e.g. once a fade-out has finished. */
    fun silence() {
        master = 0f
    }

    private fun updateBandTargets() {
        if (bandTargetsStale && bank.isReady(Sound.Custom)) {
            bandGains(bandDb, bank.model(), bandTargets)
            bandTargetsStale = false
        }
    }

    /** A voice for [sound], already run long enough for its filters to settle. */
    private fun startVoice(sound: Sound): Voice {
        val voice = when (val curve = sound.curve) {
            null -> {
                updateBandTargets()
                // Start at the targets rather than gliding up from silence.
                BandVoice(sampleRate, bandTargets)
            }
            else -> ColorVoice(bank.color(curve))
        }
        var warmup = (WARMUP_SECONDS * sampleRate).toInt()
        while (warmup > 0) {
            val frames = minOf(warmup, framesPerBlock)
            voice.render(fadeWork, frames, left, right, bandTargets)
            warmup -= frames
        }
        return voice
    }

    /** Fills [out] with [framesPerBlock] interleaved frames. */
    fun render(out: FloatArray, masterTarget: Float) {
        updateBandTargets()
        // Start a switch only once the last one has finished, so a quick run of
        // changes (dragging the tone slider) never cuts a fade short.
        if (wanted != sound && fadeLeft == 0 && bank.isReady(wanted)) {
            sound = wanted
            fading = voice
            voice = startVoice(wanted)
            fadeLeft = fadeLength
        }

        voice.render(work, framesPerBlock, left, right, bandTargets)
        fading?.let { old ->
            // Equal-power crossfade: the voices are uncorrelated, so their
            // powers add, and sin² + cos² keeps the level steady.
            val frames = minOf(fadeLeft, framesPerBlock)
            old.render(fadeWork, frames, left, right, bandTargets)
            var n = 0
            for (frame in 0 until frames) {
                val t = (1f - (fadeLeft - frame).toFloat() / fadeLength) * (PI / 2)
                val fadeIn = sin(t)
                val fadeOut = cos(t)
                work[n] = work[n] * fadeIn + fadeWork[n] * fadeOut
                work[n + 1] = work[n + 1] * fadeIn + fadeWork[n + 1] * fadeOut
                n += 2
            }
            fadeLeft -= frames
            if (fadeLeft == 0) fading = null
        }

        val settled = abs(masterTarget - master) <= MASTER_SETTLED
        var m = if (settled) masterTarget else master
        var s = 0
        for (n in 0 until framesPerBlock) {
            if (!settled) m += (masterTarget - m) * smoothing
            for (ch in 0 until CHANNELS) {
                out[s] = (work[s] * m).toFloat().coerceIn(-1f, 1f)
                s++
            }
        }
        master = m
    }
}
