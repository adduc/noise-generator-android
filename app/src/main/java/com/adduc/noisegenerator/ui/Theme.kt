// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 John Long

package com.adduc.noisegenerator.ui

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

// Fallbacks before Android 12's wallpaper colors, taken from the app icon.
private val Indigo = Color(0xFF34385A)
private val Periwinkle = Color(0xFFB9BEF0)
private val Pink = Color(0xFFE07A9A)

@Composable
fun NoiseTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val colors = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        dark -> darkColorScheme(primary = Periwinkle, secondary = Pink)
        else -> lightColorScheme(primary = Indigo, secondary = Pink)
    }
    MaterialTheme(colorScheme = colors, content = content)
}
