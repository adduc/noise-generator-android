// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 John Long

package com.adduc.noisegenerator.presets

import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import com.adduc.noisegenerator.noise.BAND_COUNT
import com.adduc.noisegenerator.noise.MAX_DB
import com.adduc.noisegenerator.noise.MIN_DB
import com.adduc.noisegenerator.noise.Setting
import com.adduc.noisegenerator.noise.Sound
import java.io.File
import java.io.IOException

/**
 * A preset as written to disk: a tone (`"sound": "tone"` with `"tone"` in
 * dB/octave), `"grey"`, `"green"`, or `"custom"` with the band levels. A preset
 * without a sound is from before the colors had their own generators, and is
 * loaded as a custom EQ.
 */
@Serializable
private data class StoredPreset(
    val name: String,
    val sound: String? = null,
    val tone: Float? = null,
    val bands: List<Float>? = null,
)

/** The number of bands before the 16 Hz band was added below the 31 Hz one. */
private const val LEGACY_BAND_COUNT = 10

/** Band levels as stored, or null if they aren't usable. Older 10-band lists gain a 16 Hz band level with 31 Hz. */
internal fun storedBands(bands: List<Float>?): List<Float>? {
    val upgraded = when (bands?.size) {
        BAND_COUNT -> bands
        LEGACY_BAND_COUNT -> listOf(bands.first()) + bands
        else -> return null
    }
    return upgraded.map { if (it.isFinite()) it.coerceIn(MIN_DB, MAX_DB) else 0f }
}

/** The setting a stored sound describes, or null if it's unreadable. */
internal fun storedSetting(sound: String?, tone: Float?, bands: List<Float>?): Setting? = when (sound) {
    "tone" -> tone?.takeIf { it.isFinite() }?.let { Setting.of(Sound.Tone(it)) }
    "grey" -> Setting.of(Sound.Grey)
    "green" -> Setting.of(Sound.Green)
    "custom", null -> storedBands(bands)?.let { Setting.of(Sound.Custom, it) }
    else -> null
}

/** How a setting is stored: its sound's name, plus the tone or the band levels when it needs them. */
internal fun storedSound(setting: Setting): String = when (setting.sound) {
    is Sound.Tone -> "tone"
    Sound.Grey -> "grey"
    Sound.Green -> "green"
    Sound.Custom -> "custom"
}

private fun StoredPreset.setting() = storedSetting(sound, tone, bands)

private fun stored(name: String, setting: Setting) = StoredPreset(
    name = name,
    sound = storedSound(setting),
    tone = (setting.sound as? Sound.Tone)?.slope,
    bands = setting.bandDb.takeIf { setting.sound == Sound.Custom },
)

@Serializable
private data class PresetFile(val presets: List<StoredPreset> = emptyList())

private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }

/** The user's saved presets, kept in a small JSON file. */
class PresetLibrary(private val file: File) {
    private val presets = LinkedHashMap<String, Setting>()

    init {
        try {
            if (file.exists()) {
                json.decodeFromString<PresetFile>(file.readText()).presets
                    .filter { isValidName(it.name) }
                    .forEach { stored -> stored.setting()?.let { presets[stored.name] = it } }
            }
        } catch (e: IOException) {
            backUp(e)
        } catch (e: SerializationException) {
            backUp(e)
        } catch (e: IllegalArgumentException) {
            backUp(e)
        }
    }

    /**
     * A file that exists but can't be parsed would be overwritten by the next
     * save, losing every preset. Move it aside instead.
     */
    private fun backUp(error: Exception) {
        val backup = File(file.path + ".bak")
        System.err.println("unreadable presets file ($error); moving it to $backup")
        file.renameTo(backup)
        presets.clear()
    }

    /** Preset names, sorted case-insensitively. */
    fun names(): List<String> = presets.keys.sortedBy { it.lowercase() }

    fun get(name: String): Setting? = presets[name]

    /** Saves (or overwrites) a preset. [name] must pass [isValidName]. */
    @Throws(IOException::class)
    fun save(name: String, setting: Setting) {
        require(isValidName(name)) { "invalid preset name: $name" }
        presets[name] = setting
        write()
    }

    @Throws(IOException::class)
    fun delete(name: String) {
        if (presets.remove(name) != null) write()
    }

    /**
     * Renames a preset, refusing to clobber an existing one. Renaming to the
     * same name is a no-op; a change in case only ("rain" → "Rain") is allowed.
     */
    fun rename(old: String, new: String): RenameResult {
        if (!isValidName(new)) return RenameResult.InvalidName
        if (old == new) return RenameResult.Ok
        val setting = presets[old] ?: return RenameResult.NotFound
        if (new in presets) return RenameResult.AlreadyExists
        // Rebuild the map so the renamed preset keeps its position.
        val entries = presets.entries.map { (k, v) -> (if (k == old) new else k) to v }
        presets.clear()
        entries.forEach { (k, v) -> presets[k] = v }
        return try {
            write()
            RenameResult.Ok
        } catch (e: IOException) {
            presets.remove(new)
            presets[old] = setting
            RenameResult.Failed(e)
        }
    }

    /** Writes to a temporary file and renames it over the old one, so a crash can't truncate it. */
    private fun write() {
        val stored = PresetFile(presets.map { (name, setting) -> stored(name, setting) })
        file.parentFile?.mkdirs()
        val temp = File(file.path + ".tmp")
        temp.writeText(json.encodeToString(stored))
        if (!temp.renameTo(file)) throw IOException("couldn't replace $file")
    }
}

sealed interface RenameResult {
    data object Ok : RenameResult
    data object InvalidName : RenameResult
    data object NotFound : RenameResult
    data object AlreadyExists : RenameResult
    data class Failed(val error: IOException) : RenameResult
}

/**
 * Names must be non-empty and free of control characters. Surrounding
 * whitespace would be confusing, so callers should trim first.
 */
fun isValidName(name: String): Boolean =
    name.isNotEmpty() && name == name.trim() && name.none { it.isISOControl() }
