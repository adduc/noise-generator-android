// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 John Long

package com.adduc.noisegenerator.ui

import android.os.SystemClock
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.adduc.noisegenerator.R
import com.adduc.noisegenerator.noise.BAND_COUNT
import com.adduc.noisegenerator.noise.MAX_DB
import com.adduc.noisegenerator.noise.MAX_SLOPE
import com.adduc.noisegenerator.noise.MIN_DB
import com.adduc.noisegenerator.noise.MIN_SLOPE
import com.adduc.noisegenerator.noise.Preset
import com.adduc.noisegenerator.noise.SLOPE_COUNT
import com.adduc.noisegenerator.noise.Setting
import com.adduc.noisegenerator.noise.Sound
import com.adduc.noisegenerator.noise.bandLabel
import com.adduc.noisegenerator.noise.formatSlope
import com.adduc.noisegenerator.noise.nearestSlope
import com.adduc.noisegenerator.noise.snapSlope
import com.adduc.noisegenerator.playback.NoiseController
import com.adduc.noisegenerator.playback.PlayerState
import com.adduc.noisegenerator.presets.PresetRef
import kotlin.math.roundToInt

/** Which dialog is showing, kept across rotation. */
private enum class Dialog { None, Save, Rename, Delete, SleepTimer }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NoiseScreen(state: PlayerState, controller: NoiseController, onTogglePlay: () -> Unit) {
    var dialog by rememberSaveable { mutableStateOf(Dialog.None) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val saveFailed = stringResource(R.string.save_failed)
    fun showError(message: String) {
        scope.launch { snackbar.showSnackbar(message) }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.app_name)) },
                actions = {
                    IconButton(onClick = { dialog = Dialog.SleepTimer }, enabled = state.playing) {
                        Icon(painterResource(R.drawable.ic_timer), stringResource(R.string.sleep_timer))
                    }
                    OverflowMenu(state.mixWithOthers, controller::setMixWithOthers)
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        BoxWithConstraints(Modifier.padding(padding).fillMaxSize()) {
            val presets: @Composable ColumnScope.() -> Unit = {
                PresetChips(state, onSelect = { controller.apply(it) })
                PresetActions(
                    state,
                    onSave = { dialog = Dialog.Save },
                    onRename = { dialog = Dialog.Rename },
                    onDelete = { dialog = Dialog.Delete },
                )
            }
            val tone: @Composable ColumnScope.() -> Unit = {
                ToneSlider(state.setting, controller::setTone)
                EqualizerHeader(state.eqExpanded, controller::setEqExpanded)
            }
            val transport: @Composable ColumnScope.() -> Unit = {
                VolumeSlider(state.volume, controller::setVolume)
                Transport(state, onTogglePlay)
            }
            if (maxWidth > maxHeight && maxWidth >= 600.dp) {
                // Landscape and tablets: the controls on the left, the equalizer
                // (when open) beside them rather than squeezed underneath.
                Row(Modifier.fillMaxSize().padding(vertical = 8.dp)) {
                    Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        presets()
                        tone()
                        Spacer(Modifier.weight(1f))
                        transport()
                    }
                    if (state.eqExpanded) {
                        Equalizer(
                            state.bandDb,
                            controller::setBandDb,
                            Modifier.weight(1f).fillMaxHeight().padding(horizontal = 8.dp),
                        )
                    }
                }
            } else {
                Column(Modifier.fillMaxSize().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    presets()
                    tone()
                    if (state.eqExpanded) {
                        Equalizer(
                            state.bandDb,
                            controller::setBandDb,
                            Modifier.weight(1f).fillMaxWidth().padding(horizontal = 8.dp),
                        )
                    } else {
                        Spacer(Modifier.weight(1f))
                    }
                    transport()
                }
            }
        }
    }

    val currentUser = (state.current as? PresetRef.User)?.name
    when (dialog) {
        Dialog.None -> {}
        Dialog.Save -> SavePresetDialog(
            existing = state.userPresets,
            onDismiss = { dialog = Dialog.None },
            onSave = { name ->
                dialog = Dialog.None
                if (!controller.savePreset(name)) showError(saveFailed)
            },
        )
        // Rename and Delete act on the selected saved preset; if it's gone, so is the dialog.
        Dialog.Rename -> if (currentUser != null) {
            RenamePresetDialog(
                name = currentUser,
                onDismiss = { dialog = Dialog.None },
                onRename = { controller.renamePreset(currentUser, it) },
            )
        }
        Dialog.Delete -> if (currentUser != null) {
            DeletePresetDialog(
                name = currentUser,
                onDismiss = { dialog = Dialog.None },
                onDelete = {
                    dialog = Dialog.None
                    if (!controller.deletePreset(currentUser)) showError(saveFailed)
                },
            )
        }
        Dialog.SleepTimer -> SleepTimerDialog(
            active = state.sleepTimerEnd != null,
            onDismiss = { dialog = Dialog.None },
            onPick = { minutes ->
                dialog = Dialog.None
                controller.setSleepTimer(minutes)
            },
        )
    }
}

@Composable
private fun OverflowMenu(mixWithOthers: Boolean, onMixChange: (Boolean) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    IconButton(onClick = { expanded = true }) {
        Icon(painterResource(R.drawable.ic_more), stringResource(R.string.more_options))
    }
    DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
        DropdownMenuItem(
            text = {
                Column {
                    Text(stringResource(R.string.mix_with_other_audio))
                    Text(
                        stringResource(R.string.mix_with_other_audio_summary),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            trailingIcon = { Checkbox(checked = mixWithOthers, onCheckedChange = null) },
            onClick = { onMixChange(!mixWithOthers) },
            modifier = Modifier.widthIn(max = 320.dp),
        )
    }
}

@Composable
private fun PresetChips(state: PlayerState, onSelect: (PresetRef) -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val presets = Preset.entries.map { PresetRef.Builtin(it) to it.label } +
            state.userPresets.map { PresetRef.User(it) to it }
        for ((preset, label) in presets) {
            FilterChip(
                selected = state.current == preset,
                onClick = { onSelect(preset) },
                label = { Text(label) },
            )
        }
    }
}

@Composable
private fun PresetActions(state: PlayerState, onSave: () -> Unit, onRename: () -> Unit, onDelete: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val description = (state.current as? PresetRef.Builtin)?.preset?.description ?: state.title
        Text(description, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        if (state.current is PresetRef.User) {
            TextButton(onClick = onRename) { Text(stringResource(R.string.rename)) }
            TextButton(onClick = onDelete) { Text(stringResource(R.string.delete)) }
        } else {
            OutlinedButton(onClick = onSave) { Text(stringResource(R.string.save_preset)) }
        }
    }
}

/** Labels under the tone slider, at the colors' slopes. */
private val TONE_MARKS = Preset.entries.mapNotNull { preset -> preset.slope?.let { it to preset.label } }

/**
 * The tone from deep to bright, in dB/octave. It shows the nearest slope for
 * grey, green or a custom EQ, dimmed, and moving it plays that slope.
 */
@Composable
private fun ToneSlider(setting: Setting, onChange: (Float) -> Unit) {
    val sound = setting.sound
    val caption = when (sound) {
        is Sound.Tone -> formatSlope(sound.slope)
        Sound.Grey -> stringResource(R.string.grey_curve)
        Sound.Green -> stringResource(R.string.green_curve)
        Sound.Custom -> stringResource(R.string.custom_eq)
    }
    val slope = (sound as? Sound.Tone)?.slope ?: nearestSlope(setting.bandDb)
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.tone), Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
            Text(caption, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        // Dimmed while it doesn't describe the sound, but still usable.
        Column(Modifier.alpha(if (sound is Sound.Tone) 1f else 0.55f)) {
            Slider(
                value = slope,
                onValueChange = { onChange(snapSlope(it)) },
                valueRange = MIN_SLOPE..MAX_SLOPE,
                // Whole dB/octave: the ends plus the positions between them.
                steps = SLOPE_COUNT - 2,
                modifier = Modifier.semantics { contentDescription = caption },
            )
            ToneMarks()
        }
    }
}

/** The color names, each centred under its point on the slider (and kept inside the edges). */
@Composable
private fun ToneMarks() {
    Layout(
        content = {
            for ((_, label) in TONE_MARKS) {
                Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
    ) { measurables, constraints ->
        val placeables = measurables.map { it.measure(constraints.copy(minWidth = 0)) }
        val width = constraints.maxWidth
        layout(width, placeables.maxOfOrNull { it.height } ?: 0) {
            placeables.forEachIndexed { i, placeable ->
                val fraction = (TONE_MARKS[i].first - MIN_SLOPE) / (MAX_SLOPE - MIN_SLOPE)
                val x = (fraction * width - placeable.width / 2f).roundToInt()
                placeable.place(x.coerceIn(0, width - placeable.width), 0)
            }
        }
    }
}

@Composable
private fun EqualizerHeader(expanded: Boolean, onExpandedChange: (Boolean) -> Unit) {
    TextButton(onClick = { onExpandedChange(!expanded) }, Modifier.padding(horizontal = 4.dp)) {
        Icon(
            painterResource(R.drawable.ic_expand),
            contentDescription = null,
            Modifier.size(20.dp).rotate(if (expanded) 180f else 0f),
        )
        Spacer(Modifier.width(4.dp))
        Text(stringResource(R.string.custom_equalizer))
    }
}

@Composable
private fun Equalizer(bandDb: List<Float>, onChange: (Int, Float) -> Unit, modifier: Modifier = Modifier) {
    Row(modifier) {
        for (band in 0 until BAND_COUNT) {
            val label = bandLabel(band)
            val unit = if (label.endsWith("k")) "kHz" else "Hz"
            Column(Modifier.weight(1f).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(formatDb(bandDb[band]), style = MaterialTheme.typography.labelSmall)
                Slider(
                    value = bandDb[band],
                    // Half-dB steps keep saved values tidy without feeling notchy.
                    onValueChange = { onChange(band, (it * 2).roundToInt() / 2f) },
                    valueRange = MIN_DB..MAX_DB,
                    modifier = Modifier
                        .weight(1f)
                        .vertical()
                        .semantics { contentDescription = "${label.removeSuffix("k")} $unit" },
                )
                Text(label, style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.Center)
            }
        }
    }
}

private fun formatDb(db: Float): String {
    val rounded = db.roundToInt()
    return if (rounded > 0) "+$rounded" else "$rounded"
}

/** Rotates a horizontal slider to run bottom (minimum) to top (maximum). */
private fun Modifier.vertical() = this
    .graphicsLayer {
        rotationZ = 270f
        transformOrigin = TransformOrigin(0f, 0f)
    }
    .layout { measurable, constraints ->
        val placeable = measurable.measure(
            Constraints(
                minWidth = constraints.minHeight,
                maxWidth = constraints.maxHeight,
                minHeight = constraints.minWidth,
                maxHeight = constraints.maxWidth,
            ),
        )
        layout(placeable.height, placeable.width) { placeable.place(-placeable.width, 0) }
    }

@Composable
private fun VolumeSlider(volume: Float, onChange: (Float) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.volume), style = MaterialTheme.typography.labelLarge)
        Slider(
            value = volume,
            onValueChange = onChange,
            modifier = Modifier.weight(1f).padding(start = 16.dp),
        )
    }
}

@Composable
private fun Transport(state: PlayerState, onTogglePlay: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        // Above the button, so the button stays put at the bottom when a timer starts.
        state.sleepTimerEnd?.let { end ->
            val lifecycle = LocalLifecycleOwner.current.lifecycle
            val remaining by produceState(end - SystemClock.elapsedRealtime(), end) {
                // Only tick while visible, so a running timer doesn't wake the app every
                // second with the screen off. The controller times the actual pause.
                lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                    while (true) {
                        value = end - SystemClock.elapsedRealtime()
                        delay(1000)
                    }
                }
            }
            val totalSeconds = (remaining.coerceAtLeast(0) + 999) / 1000
            Text(
                stringResource(R.string.sleep_timer_remaining, totalSeconds / 60, totalSeconds % 60),
                Modifier.padding(bottom = 8.dp),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        Button(onClick = onTogglePlay, modifier = Modifier.fillMaxWidth().height(64.dp)) {
            val (icon, label) = if (state.playing) {
                R.drawable.ic_pause to R.string.pause
            } else {
                R.drawable.ic_play to R.string.play
            }
            Icon(painterResource(icon), contentDescription = null, Modifier.size(28.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(label), style = MaterialTheme.typography.titleMedium)
        }
    }
}
