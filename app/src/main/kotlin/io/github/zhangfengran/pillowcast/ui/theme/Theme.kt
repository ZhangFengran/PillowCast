/*
 * 枕边声 (PillowCast)
 * Copyright (C) 2026 ZhangFengran
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package io.github.zhangfengran.pillowcast.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val PillowCastDarkColors = darkColorScheme(
    primary = Color(0xFFA6B8FF),
    onPrimary = Color(0xFF0E1B4D),
    primaryContainer = Color(0xFF243366),
    onPrimaryContainer = Color(0xFFE0E7FF),
    secondary = Color(0xFFF4C97A),
    onSecondary = Color(0xFF3E2900),
    secondaryContainer = Color(0xFF4A3614),
    onSecondaryContainer = Color(0xFFFFE4B5),
    tertiary = Color(0xFF8BD3C7),
    background = Color(0xFF0D111A),
    onBackground = Color(0xFFE6EAF5),
    surface = Color(0xFF0D111A),
    onSurface = Color(0xFFE6EAF5),
    surfaceVariant = Color(0xFF1A2233),
    onSurfaceVariant = Color(0xFFA9B4CC),
    surfaceContainerLow = Color(0xFF121826),
    surfaceContainer = Color(0xFF161D2E),
    surfaceContainerHigh = Color(0xFF1D263B),
    outline = Color(0xFF36415C),
    error = Color(0xFFFF8A8A),
)

@Composable
fun PillowCastTheme(
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = PillowCastDarkColors,
        typography = Typography(),
        content = content,
    )
}
