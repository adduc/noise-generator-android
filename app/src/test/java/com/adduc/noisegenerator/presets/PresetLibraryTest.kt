// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 John Long

package com.adduc.noisegenerator.presets

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import com.adduc.noisegenerator.noise.Preset
import java.io.File

class PresetLibraryTest {
    @get:Rule val temp = TemporaryFolder()

    private val file get() = File(temp.root, "presets.json")

    @Test
    fun saveGetDeleteRoundTripThroughDisk() {
        val bands = FloatArray(10) { it * 1.5f - 7f }
        PresetLibrary(file).save("Rain", bands)
        PresetLibrary(file).save("attic fan", Preset.BROWN.bandDb())

        val reopened = PresetLibrary(file)
        assertEquals(listOf("attic fan", "Rain"), reopened.names())
        assertArrayEquals(bands, reopened.get("Rain"), 0f)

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

        library.save("New", Preset.PINK.bandDb())
        assertEquals(listOf("New"), PresetLibrary(file).names())
    }

    @Test
    fun renameMovesBandsAndRefusesToClobber() {
        val library = PresetLibrary(file)
        library.save("rain", Preset.PINK.bandDb())
        library.save("Fan", Preset.BROWN.bandDb())

        assertEquals(RenameResult.AlreadyExists, library.rename("rain", "Fan"))
        assertEquals(RenameResult.NotFound, library.rename("missing", "x"))
        assertEquals(RenameResult.InvalidName, library.rename("rain", " padded"))
        assertEquals(RenameResult.Ok, library.rename("rain", "Rain"))

        val reopened = PresetLibrary(file)
        assertEquals(listOf("Fan", "Rain"), reopened.names())
        assertArrayEquals(Preset.PINK.bandDb(), reopened.get("Rain"), 0f)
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
        val violet = PresetRef.Builtin(Preset.VIOLET)
        assertEquals(PresetRef.User("A"), stepPreset(cycle, violet, 1))
        assertEquals(PresetRef.Builtin(Preset.WHITE), stepPreset(cycle, PresetRef.User("B"), 1))
        assertEquals(PresetRef.User("B"), stepPreset(cycle, PresetRef.Builtin(Preset.WHITE), -1))
        // From a custom EQ, next starts at the top and previous at the end.
        assertEquals(PresetRef.Builtin(Preset.WHITE), stepPreset(cycle, null, 1))
        assertEquals(PresetRef.User("B"), stepPreset(cycle, null, -1))
    }
}
