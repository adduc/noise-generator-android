// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 John Long

package com.adduc.noisegenerator.presets

import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import com.adduc.noisegenerator.noise.BAND_COUNT
import java.io.File
import java.io.IOException

@Serializable
private data class StoredPreset(val name: String, val bands: List<Float>)

@Serializable
private data class PresetFile(val presets: List<StoredPreset> = emptyList())

private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }

/** The user's saved EQ presets, kept in a small JSON file. */
class PresetLibrary(private val file: File) {
    private val presets = LinkedHashMap<String, FloatArray>()

    init {
        try {
            if (file.exists()) {
                json.decodeFromString<PresetFile>(file.readText()).presets
                    .filter { isValidName(it.name) && it.bands.size == BAND_COUNT }
                    .forEach { presets[it.name] = it.bands.toFloatArray() }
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

    fun get(name: String): FloatArray? = presets[name]?.copyOf()

    /** Saves (or overwrites) a preset. [name] must pass [isValidName]. */
    @Throws(IOException::class)
    fun save(name: String, bandDb: FloatArray) {
        require(isValidName(name)) { "invalid preset name: $name" }
        presets[name] = bandDb.copyOf()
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
        val bandDb = presets[old] ?: return RenameResult.NotFound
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
            presets[old] = bandDb
            RenameResult.Failed(e)
        }
    }

    /** Writes to a temporary file and renames it over the old one, so a crash can't truncate it. */
    private fun write() {
        val stored = PresetFile(presets.map { (name, bands) -> StoredPreset(name, bands.toList()) })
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
