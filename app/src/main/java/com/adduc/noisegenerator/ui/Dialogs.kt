// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 John Long

package com.adduc.noisegenerator.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.adduc.noisegenerator.R
import com.adduc.noisegenerator.presets.RenameResult
import com.adduc.noisegenerator.presets.isValidName

private val SLEEP_TIMER_MINUTES = listOf(15, 30, 45, 60, 90, 120)

@Composable
fun SavePresetDialog(existing: List<String>, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    var confirmReplace by rememberSaveable { mutableStateOf(false) }
    val name = text.trim()

    if (confirmReplace) {
        AlertDialog(
            onDismissRequest = { confirmReplace = false },
            title = { Text(stringResource(R.string.replace_preset_title, name)) },
            text = { Text(stringResource(R.string.replace_preset_message)) },
            confirmButton = { TextButton(onClick = { onSave(name) }) { Text(stringResource(R.string.replace)) } },
            dismissButton = {
                TextButton(onClick = { confirmReplace = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
        return
    }

    NameDialog(
        title = stringResource(R.string.save_preset),
        text = text,
        onTextChange = { text = it },
        error = null,
        confirmLabel = stringResource(R.string.save),
        onDismiss = onDismiss,
        onConfirm = { if (name in existing) confirmReplace = true else onSave(name) },
    )
}

@Composable
fun RenamePresetDialog(name: String, onDismiss: () -> Unit, onRename: (String) -> RenameResult) {
    var text by rememberSaveable { mutableStateOf(name) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    val exists = stringResource(R.string.preset_exists)
    val failed = stringResource(R.string.save_failed)

    NameDialog(
        title = stringResource(R.string.rename_preset),
        text = text,
        onTextChange = {
            text = it
            error = null
        },
        error = error,
        confirmLabel = stringResource(R.string.rename),
        onDismiss = onDismiss,
        onConfirm = {
            when (onRename(text.trim())) {
                RenameResult.Ok, RenameResult.NotFound -> onDismiss()
                RenameResult.AlreadyExists -> error = exists
                RenameResult.InvalidName -> {}
                is RenameResult.Failed -> error = failed
            }
        },
    )
}

/** A dialog asking for a preset name; confirm is enabled only for valid names. */
@Composable
private fun NameDialog(
    title: String,
    text: String,
    onTextChange: (String) -> Unit,
    error: String?,
    confirmLabel: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val valid = isValidName(text.trim())
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = onTextChange,
                label = { Text(stringResource(R.string.preset_name)) },
                singleLine = true,
                isError = error != null,
                supportingText = error?.let { { Text(it) } },
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = { TextButton(onClick = onConfirm, enabled = valid) { Text(confirmLabel) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
fun DeletePresetDialog(name: String, onDismiss: () -> Unit, onDelete: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.delete_preset_title, name)) },
        confirmButton = { TextButton(onClick = onDelete) { Text(stringResource(R.string.delete)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** [onPick] gets the minutes until playback stops, or null to cancel the timer. */
@Composable
fun SleepTimerDialog(active: Boolean, onDismiss: () -> Unit, onPick: (Int?) -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.sleep_timer)) },
        text = {
            Column {
                for (minutes in SLEEP_TIMER_MINUTES) {
                    TextButton(onClick = { onPick(minutes) }, Modifier.fillMaxWidth()) {
                        Text(pluralStringResource(R.plurals.sleep_timer_minutes, minutes, minutes))
                    }
                }
            }
        },
        confirmButton = {
            if (active) TextButton(onClick = { onPick(null) }) { Text(stringResource(R.string.sleep_timer_off)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
