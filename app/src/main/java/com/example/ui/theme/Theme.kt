package com.example.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import com.example.service.AppThemeMode

@Composable
fun MyApplicationTheme(
    themeMode: AppThemeMode = AppThemeMode.DARK,
    content: @Composable () -> Unit
) {
    val palette = colorsForThemeMode(themeMode)
    val colorScheme = if (palette.isDark) {
        darkColorScheme(
            primary = palette.accent,
            onPrimary = palette.onAccent,
            primaryContainer = palette.accentVariant,
            onPrimaryContainer = palette.onAccent,
            secondary = palette.accent,
            onSecondary = palette.onAccent,
            background = palette.canvas,
            onBackground = palette.onCanvas,
            surface = palette.surface,
            onSurface = palette.onSurface,
            surfaceVariant = palette.surfaceElevated,
            onSurfaceVariant = palette.onSurfaceMuted,
            outline = palette.outline,
            error = palette.error,
            onError = palette.onAccent
        )
    } else {
        lightColorScheme(
            primary = palette.accent,
            onPrimary = palette.onAccent,
            primaryContainer = palette.accentSoft,
            onPrimaryContainer = palette.onCanvas,
            secondary = palette.accent,
            onSecondary = palette.onAccent,
            background = palette.canvas,
            onBackground = palette.onCanvas,
            surface = palette.surface,
            onSurface = palette.onSurface,
            surfaceVariant = palette.surfaceElevated,
            onSurfaceVariant = palette.onSurfaceMuted,
            outline = palette.outline,
            error = palette.error,
            onError = palette.onAccent
        )
    }

    CompositionLocalProvider(LocalNightbandColors provides palette) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = Typography,
            content = content
        )
    }
}
