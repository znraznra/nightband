package com.example.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable

private val NightColorScheme = darkColorScheme(
    primary = WarmGold,
    onPrimary = NightCanvas,
    primaryContainer = WarmGoldVariant,
    onPrimaryContainer = NightCanvas,
    secondary = WarmGold,
    onSecondary = NightCanvas,
    background = NightCanvas,
    onBackground = NightOnCanvas,
    surface = NightSurface,
    onSurface = NightOnSurface,
    surfaceVariant = NightSurfaceElevated,
    onSurfaceVariant = NightOnSurfaceMuted,
    outline = NightOutline,
    error = NightError,
    onError = NightCanvas
)

@Composable
fun MyApplicationTheme(
    darkTheme: Boolean = true,
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = NightColorScheme,
        typography = Typography,
        content = content
    )
}
