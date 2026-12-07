// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 John Long

package com.adduc.noisegenerator.playback

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import com.adduc.noisegenerator.noise.BAND_COUNT
import com.adduc.noisegenerator.noise.NoiseEngine
import com.adduc.noisegenerator.noise.Preset
import com.adduc.noisegenerator.noise.Setting
import com.adduc.noisegenerator.noise.Sound
import com.adduc.noisegenerator.noise.bandLabel
import com.adduc.noisegenerator.noise.formatSlope
import com.adduc.noisegenerator.presets.PresetLibrary
import com.adduc.noisegenerator.presets.PresetRef
import com.adduc.noisegenerator.presets.RenameResult
import com.adduc.noisegenerator.presets.presetCycle
import com.adduc.noisegenerator.presets.stepPreset
import com.adduc.noisegenerator.presets.storedBands
import com.adduc.noisegenerator.presets.storedSetting
import com.adduc.noisegenerator.presets.storedSound
import com.adduc.noisegenerator.presets.title
import java.io.File
import java.io.IOException

private const val BUILTIN_PRESET_KEY = "builtin_preset"
private const val USER_PRESET_KEY = "user_preset"
private const val VOLUME_KEY = "volume"
private const val DEFAULT_VOLUME = 0.5f
private const val MIX_KEY = "mix_with_other_audio"
private const val SOUND_KEY = "sound"
private const val TONE_KEY = "tone"
private const val EQ_EXPANDED_KEY = "eq_expanded"

/** How long the sleep timer takes to fade out before pausing. */
private const val SLEEP_FADE_MS = 30_000L

/** How long slider changes wait before being written to the settings. */
private const val SAVE_DELAY_MS = 500L

/** Named by frequency, like the desktop app's: band_16, band_31, … band_16k. */
private fun bandKey(band: Int) = "band_${bandLabel(band)}"

/** Keys from before the colors had their own generators: ten bands by index, 31 Hz first. */
private fun legacyBandKey(band: Int) = "band_$band"
private const val LEGACY_BAND_COUNT = 10

data class PlayerState(
    val playing: Boolean,
    val volume: Float,
    /** What's playing, and the equalizer settings shown for it. */
    val setting: Setting,
    /** The preset playing, or null for a custom EQ or a tone between the colors. */
    val current: PresetRef?,
    val userPresets: List<String>,
    /** When the sleep timer stops playback, in [SystemClock.elapsedRealtime] millis. */
    val sleepTimerEnd: Long? = null,
    /** Play alongside other apps' audio instead of taking audio focus. */
    val mixWithOthers: Boolean = false,
    /** Whether the equalizer is showing. */
    val eqExpanded: Boolean = false,
) {
    val bandDb: List<Float> get() = setting.bandDb

    /** The preset's title, or e.g. "−4 dB/octave noise" for a tone between the named colors. */
    val title: String
        get() {
            val sound = setting.sound
            return if (current == null && sound is Sound.Tone) "${formatSlope(sound.slope)} noise" else current.title
        }
}

/**
 * What's playing and how it's shaped, shared by the UI and the media session.
 * Main thread only; the audio itself runs on [NoiseEngine]'s render thread.
 */
class NoiseController(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val library = PresetLibrary(File(context.filesDir, "presets.json"))
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private val scope = MainScope()

    private val _state = MutableStateFlow(load())
    val state: StateFlow<PlayerState> = _state.asStateFlow()

    /** Created on first play, so just opening the app doesn't claim audio output. */
    private var engine: NoiseEngine? = null
    private var sleepJob: Job? = null
    private var saveJob: Job? = null

    /** Paused by a transient focus loss (e.g. a phone call), to resume when it ends. */
    private var resumeOnFocusGain = false

    private val focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(NoiseEngine.AUDIO_ATTRIBUTES)
        // Ducking for notifications and navigation prompts is left to the system,
        // which does it automatically since Android 8 unless we ask otherwise.
        .setOnAudioFocusChangeListener(::onAudioFocusChange)
        .build()

    init {
        // Headphones unplugged or Bluetooth dropped: don't blast noise from the speaker.
        val noisy = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                resumeOnFocusGain = false
                setPlaying(false)
            }
        }
        ContextCompat.registerReceiver(
            context,
            noisy,
            IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
    }

    fun setPlaying(playing: Boolean) {
        if (playing == state.value.playing) return
        if (playing) {
            if (!state.value.mixWithOthers && !requestFocus()) return
        } else {
            audioManager.abandonAudioFocusRequest(focusRequest)
            cancelSleepTimer()
        }
        resumeOnFocusGain = false
        startOrPause(playing)
    }

    fun toggle() = setPlaying(!state.value.playing)

    private fun requestFocus() =
        audioManager.requestAudioFocus(focusRequest) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED

    /**
     * Mixing means not holding audio focus at all: other apps neither pause us
     * nor get paused by us. (Holding focus and ignoring its loss doesn't work;
     * since Android 12 the system fades out whoever loses focus.) The catch is
     * that without focus we also hear nothing about phone calls.
     */
    fun setMixWithOthers(mix: Boolean) {
        if (mix == state.value.mixWithOthers) return
        update { it.copy(mixWithOthers = mix) }
        if (!state.value.playing) return
        if (mix) {
            resumeOnFocusGain = false
            audioManager.abandonAudioFocusRequest(focusRequest)
        } else if (!requestFocus()) {
            setPlaying(false)
        }
    }

    private fun startOrPause(playing: Boolean) {
        val engine = engine ?: state.value.let { s ->
            NoiseEngine(s.setting, s.volume).also { engine = it }
        }
        engine.setPlaying(playing)
        _state.update { it.copy(playing = playing) }
    }

    private fun onAudioFocusChange(change: Int) {
        when (change) {
            AudioManager.AUDIOFOCUS_GAIN -> if (resumeOnFocusGain) {
                resumeOnFocusGain = false
                startOrPause(true)
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> if (state.value.playing) {
                resumeOnFocusGain = true
                startOrPause(false)
            }
            AudioManager.AUDIOFOCUS_LOSS -> {
                resumeOnFocusGain = false
                setPlaying(false)
            }
        }
    }

    fun setVolume(volume: Float) {
        val clamped = volume.coerceIn(0f, 1f)
        engine?.setVolume(clamped)
        updateDeferred { it.copy(volume = clamped) }
    }

    /**
     * An equalizer slider moved by hand: the custom EQ takes over, starting
     * from the levels shown, and the sound no longer matches any preset.
     */
    fun setBandDb(band: Int, db: Float) {
        val bandDb = state.value.bandDb.toMutableList().also { it[band] = db }
        playSetting(Setting.of(Sound.Custom, bandDb))
        updateDeferred { it.copy(setting = Setting.of(Sound.Custom, bandDb), current = null) }
    }

    /** The tone slider moved: a color if one sits at [slope], otherwise a tone between them. */
    fun setTone(slope: Float) {
        val preset = Preset.fromSlope(slope)
        val setting = preset?.setting ?: Setting.of(Sound.Tone(slope))
        val current = preset?.let { PresetRef.Builtin(it) }
        // A drag reports every touch event; only a new position changes anything.
        if (setting == state.value.setting && current == state.value.current) return
        playSetting(setting)
        updateDeferred { it.copy(setting = setting, current = current) }
    }

    /** Plays a preset. Returns false if a user preset is gone. */
    fun apply(preset: PresetRef): Boolean {
        val setting = presetSetting(preset) ?: return false
        playSetting(setting)
        update { it.copy(setting = setting, current = preset) }
        return true
    }

    fun setEqExpanded(expanded: Boolean) = update { it.copy(eqExpanded = expanded) }

    /** Hands [setting] to the engine: the levels first, so the custom EQ starts with them. */
    private fun playSetting(setting: Setting) {
        val engine = engine ?: return
        setting.bandDb.forEachIndexed { band, db -> engine.setBandDb(band, db) }
        engine.setSound(setting.sound)
    }

    fun nextPreset() = stepPreset(1)

    fun previousPreset() = stepPreset(-1)

    private fun stepPreset(delta: Int) {
        val s = state.value
        apply(stepPreset(presetCycle(s.userPresets), s.current, delta))
    }

    /** Saves the current sound under [name], replacing any preset already called that. */
    fun savePreset(name: String): Boolean {
        try {
            library.save(name, state.value.setting)
        } catch (e: IOException) {
            return false
        }
        update { it.copy(current = PresetRef.User(name), userPresets = library.names()) }
        return true
    }

    fun renamePreset(old: String, new: String): RenameResult {
        val result = library.rename(old, new)
        if (result == RenameResult.Ok) {
            update { s ->
                s.copy(
                    current = if (s.current == PresetRef.User(old)) PresetRef.User(new) else s.current,
                    userPresets = library.names(),
                )
            }
        }
        return result
    }

    fun deletePreset(name: String): Boolean {
        try {
            library.delete(name)
        } catch (e: IOException) {
            return false
        }
        update { s ->
            s.copy(
                current = if (s.current == PresetRef.User(name)) null else s.current,
                userPresets = library.names(),
            )
        }
        return true
    }

    /** Pauses after [minutes], fading out over the last 30 seconds. Null cancels. */
    fun setSleepTimer(minutes: Int?) {
        cancelSleepTimer()
        if (minutes == null) return
        val end = SystemClock.elapsedRealtime() + minutes * 60_000L
        _state.update { it.copy(sleepTimerEnd = end) }
        sleepJob = scope.launch {
            delay(end - SLEEP_FADE_MS - SystemClock.elapsedRealtime())
            val fadeStart = SystemClock.elapsedRealtime()
            while (true) {
                val t = (SystemClock.elapsedRealtime() - fadeStart).toFloat() / SLEEP_FADE_MS
                if (t >= 1f) break
                // The engine's own smoothing turns these steps into a continuous ramp.
                engine?.setAttenuation(1f - t)
                delay(100)
            }
            sleepJob = null
            setPlaying(false)
        }
    }

    private fun cancelSleepTimer() {
        sleepJob?.cancel()
        sleepJob = null
        // Safe even mid-fade: when pausing, the engine is already fading to silence.
        engine?.setAttenuation(1f)
        _state.update { it.copy(sleepTimerEnd = null) }
    }

    /** A preset's setting, or null if it's a user preset that no longer exists. */
    private fun presetSetting(preset: PresetRef): Setting? = when (preset) {
        is PresetRef.Builtin -> preset.preset.setting
        is PresetRef.User -> library.get(preset.name)
    }

    private fun update(change: (PlayerState) -> PlayerState) {
        _state.update(change)
        saveJob?.cancel()
        saveJob = null
        save(state.value)
    }

    /** Writes a deferred save now, e.g. before the app may be killed. */
    fun flushSave() {
        if (saveJob == null) return
        saveJob?.cancel()
        saveJob = null
        save(state.value)
    }

    /**
     * Like [update], but saves once things settle. A slider drag changes state
     * on every touch event, and each save rewrites the settings file.
     */
    private fun updateDeferred(change: (PlayerState) -> PlayerState) {
        _state.update(change)
        saveJob?.cancel()
        saveJob = scope.launch {
            delay(SAVE_DELAY_MS)
            saveJob = null
            save(state.value)
        }
    }

    private fun load(): PlayerState {
        val legacy = !prefs.contains(SOUND_KEY) && prefs.contains(legacyBandKey(0))
        val firstRun = !prefs.contains(SOUND_KEY) && !legacy
        fun band(key: String) = prefs.getFloat(key, 0f)
        val bands = if (legacy) {
            List(LEGACY_BAND_COUNT) { band(legacyBandKey(it)) }
        } else {
            List(BAND_COUNT) { band(bandKey(it)) }
        }
        val volume = prefs.getFloat(VOLUME_KEY, DEFAULT_VOLUME)
            .takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: DEFAULT_VOLUME
        val saved = when {
            firstRun -> PresetRef.Builtin(Preset.WHITE)
            else -> prefs.getString(BUILTIN_PRESET_KEY, null)?.let(Preset::fromLabel)?.let(PresetRef::Builtin)
                ?: prefs.getString(USER_PRESET_KEY, null)?.let(PresetRef::User)
        }
        val tone = if (prefs.contains(TONE_KEY)) prefs.getFloat(TONE_KEY, 0f) else null
        val setting = when {
            firstRun -> Setting.DEFAULT
            // Older settings only had the EQ, which approximated the colors: play the color itself.
            legacy && saved is PresetRef.Builtin -> saved.preset.setting
            else -> storedSetting(prefs.getString(SOUND_KEY, null), tone, bands)
                ?: Setting.of(Sound.Custom, storedBands(bands) ?: List(BAND_COUNT) { 0f })
        }
        // Only trust the remembered preset if it still plays this: the preset
        // may have been edited or deleted since.
        val current = saved?.takeIf { presetSetting(it) == setting }
        return PlayerState(
            playing = false,
            volume = volume,
            setting = setting,
            current = current,
            userPresets = library.names(),
            mixWithOthers = prefs.getBoolean(MIX_KEY, false),
            eqExpanded = prefs.getBoolean(EQ_EXPANDED_KEY, false),
        )
    }

    private fun save(state: PlayerState) = prefs.edit {
        val sound = state.setting.sound
        putString(SOUND_KEY, storedSound(state.setting))
        if (sound is Sound.Tone) putFloat(TONE_KEY, sound.slope) else remove(TONE_KEY)
        state.bandDb.forEachIndexed { band, db -> putFloat(bandKey(band), db) }
        for (band in 0 until LEGACY_BAND_COUNT) remove(legacyBandKey(band))
        putBoolean(EQ_EXPANDED_KEY, state.eqExpanded)
        putFloat(VOLUME_KEY, state.volume)
        putBoolean(MIX_KEY, state.mixWithOthers)
        remove(BUILTIN_PRESET_KEY)
        remove(USER_PRESET_KEY)
        when (val current = state.current) {
            is PresetRef.Builtin -> putString(BUILTIN_PRESET_KEY, current.preset.label)
            is PresetRef.User -> putString(USER_PRESET_KEY, current.name)
            null -> {}
        }
    }
}
