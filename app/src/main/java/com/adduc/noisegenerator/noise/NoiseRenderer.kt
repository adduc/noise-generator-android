// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 John Long

package com.adduc.noisegenerator.noise

import kotlin.math.abs

internal const val CHANNELS = 2

/** A master gain this close to its target counts as there. */
private const val MASTER_SETTLED = 1e-6f

/**
 * Renders [NoiseEngine]'s interleaved stereo blocks. Free of Android APIs,
 * so tests can run and time it. Allocation-free after construction.
 */
class NoiseRenderer(sampleRate: Float, bandDb: FloatArray, private val framesPerBlock: Int) {
    private val variances = bandVariances(sampleRate)
    private val targets = bandGains(bandDb, variances)
    private val generator = NoiseGenerator(sampleRate, targets)
    private val smoothing = smoothing(sampleRate)

    /** Overall gain, gliding toward each block's target so play/pause fade. */
    var master = 0f
        private set

    fun setBandDb(bandDb: FloatArray) = bandGains(bandDb, variances, targets)

    /** Drops the master gain to silence at once, e.g. once a fade-out has finished. */
    fun silence() {
        master = 0f
    }

    /** Fills [out] with [framesPerBlock] interleaved frames. */
    fun render(out: FloatArray, masterTarget: Float) {
        generator.render(out, framesPerBlock, targets)
        val settled = abs(masterTarget - master) <= MASTER_SETTLED
        var m = if (settled) masterTarget else master
        var s = 0
        for (n in 0 until framesPerBlock) {
            if (!settled) m += (masterTarget - m) * smoothing
            for (ch in 0 until CHANNELS) {
                out[s] = (out[s] * m).coerceIn(-1f, 1f)
                s++
            }
        }
        master = m
    }
}
