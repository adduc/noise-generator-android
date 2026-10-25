// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 John Long

package com.adduc.noisegenerator.presets

import com.adduc.noisegenerator.noise.Preset

/** The preset the sliders currently match: a built-in color or a saved one. */
sealed interface PresetRef {
    /** Display name, also used as the media session's track title. */
    val title: String

    data class Builtin(val preset: Preset) : PresetRef {
        override val title get() = "${preset.label} noise"
    }

    data class User(val name: String) : PresetRef {
        override val title get() = name
    }
}

const val CUSTOM_TITLE = "Custom EQ"

val PresetRef?.title: String get() = this?.title ?: CUSTOM_TITLE

/** Built-in presets, then saved ones: the order Next/Previous step through. */
fun presetCycle(userPresets: List<String>): List<PresetRef> =
    Preset.entries.map(PresetRef::Builtin) + userPresets.map(PresetRef::User)

/** The preset [delta] steps from [current] through [cycle], wrapping around. */
fun stepPreset(cycle: List<PresetRef>, current: PresetRef?, delta: Int): PresetRef {
    val position = cycle.indexOf(current)
    val index = when {
        position >= 0 -> (position + delta).mod(cycle.size)
        // From a custom EQ, "next" starts at the top and "previous" at the end.
        delta > 0 -> 0
        else -> cycle.lastIndex
    }
    return cycle[index]
}
