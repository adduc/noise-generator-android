// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 John Long

package com.adduc.noisegenerator.presets

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import com.adduc.noisegenerator.noise.BAND_COUNT
import com.adduc.noisegenerator.noise.Preset
import com.adduc.noisegenerator.noise.Setting
import com.adduc.noisegenerator.noise.Sound
import java.io.File

class PresetLibraryTest {
    @get:Rule val temp = TemporaryFolder()

    private val file get() = File(temp.root, "presets.json")

    @Test
    fun saveGetDeleteRoundTripThroughDisk() {
        val rain = Setting.of(Sound.Custom, List(BAND_COUNT) { it * 1.5f - 7f })
        PresetLibrary(file).save("Rain", rain)
        PresetLibrary(file).save("attic fan", Preset.BROWN.setting)

        val reopened = PresetLibrary(file)
        assertEquals(listOf("attic fan", "Rain"), reopened.names())
        assertEquals(rain, reopened.get("Rain"))
        assertEquals(Preset.BROWN.setting, reopened.get("attic fan"))

        reopened.delete("Rain")
        assertEquals(listOf("attic fan"), PresetLibrary(file).names())
        assertNull(PresetLibrary(file).get("Rain"))
    }

    @Test
    fun corruptFileIsBackedUpNotOverwritten() {
        file.writeText("{ not json")
        val library = PresetLibrary(file)
        assertTrue(library.names().isEmpty())
        assertEquals("{ not json", File(file.path + ".bak").readText())

        library.save("New", Preset.PINK.setting)
        assertEquals(listOf("New"), PresetLibrary(file).names())
    }

    @Test
    fun renameMovesBandsAndRefusesToClobber() {
        val library = PresetLibrary(file)
        library.save("rain", Preset.PINK.setting)
        library.save("Fan", Preset.BROWN.setting)

        assertEquals(RenameResult.AlreadyExists, library.rename("rain", "Fan"))
        assertEquals(RenameResult.NotFound, library.rename("missing", "x"))
        assertEquals(RenameResult.InvalidName, library.rename("rain", " padded"))
        assertEquals(RenameResult.Ok, library.rename("rain", "Rain"))

        val reopened = PresetLibrary(file)
        assertEquals(listOf("Fan", "Rain"), reopened.names())
        assertEquals(Preset.PINK.setting, reopened.get("Rain"))
    }

    @Test
    fun everySoundRoundTripsThroughDisk() {
        val settings = mapOf(
            "deep" to Setting.of(Sound.Tone(-4f)),
            "grey" to Setting.of(Sound.Grey),
            "green" to Setting.of(Sound.Green),
            "eq" to Setting.of(Sound.Custom, List(BAND_COUNT) { -it.toFloat() }),
        )
        val library = PresetLibrary(file)
        settings.forEach { (name, setting) -> library.save(name, setting) }
        val reopened = PresetLibrary(file)
        settings.forEach { (name, setting) -> assertEquals(name, setting, reopened.get(name)) }
        // Only the custom EQ stores its bands; the rest are defined by their sound.
        val text = file.readText()
        assertEquals(1, Regex("\"bands\"").findAll(text).count())
        assertTrue(text.contains("\"tone\": -4.0"))
    }

    /** Presets saved before the colors had their own generators: 10 bands from 31 Hz, no sound. */
    @Test
    fun olderPresetsLoadAsCustomEqWithA16HzBand() {
        val old = List(10) { it - 5f }
        file.writeText("""{"presets": [{"name": "Old", "bands": ${old}}, {"name": "Broken", "bands": [1.0]}]}""")
        val library = PresetLibrary(file)
        assertEquals(listOf("Old"), library.names())
        assertEquals(Setting.of(Sound.Custom, listOf(-5f) + old), library.get("Old"))
    }

    @Test
    fun validatesNames() {
        assertTrue(isValidName("Rain [heavy]"))
        assertFalse(isValidName(""))
        assertFalse(isValidName(" Rain"))
        assertFalse(isValidName("Rain\n"))
        assertFalse(isValidName("a\u0007b"))
    }

    @Test
    fun stepsThroughBuiltinsThenSavedPresets() {
        val cycle = presetCycle(listOf("A", "B"))
        val lastBuiltin = PresetRef.Builtin(Preset.entries.last())
        assertEquals(PresetRef.User("A"), stepPreset(cycle, lastBuiltin, 1))
        assertEquals(PresetRef.Builtin(Preset.WHITE), stepPreset(cycle, PresetRef.User("B"), 1))
        assertEquals(PresetRef.User("B"), stepPreset(cycle, PresetRef.Builtin(Preset.WHITE), -1))
        // From a custom EQ, next starts at the top and previous at the end.
        assertEquals(PresetRef.Builtin(Preset.WHITE), stepPreset(cycle, null, 1))
        assertEquals(PresetRef.User("B"), stepPreset(cycle, null, -1))
    }
}
