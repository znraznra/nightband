package com.example.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import com.example.service.AppThemeMode

data class NightbandColors(
    val canvas: Color,
    val canvasBottom: Color,
    val surface: Color,
    val surfaceElevated: Color,
    val surfaceSubtle: Color,
    val accent: Color,
    val accentVariant: Color,
    val accentSoft: Color,
    val accentBorder: Color,
    val onAccent: Color,
    val onCanvas: Color,
    val onSurface: Color,
    val onSurfaceMuted: Color,
    val outline: Color,
    val success: Color,
    val error: Color,
    val chipSelectedBg: Color,
    val chipSelectedFg: Color,
    val miniPlayerBg: Color,
    val miniPlayerFg: Color,
    val dotOuter: Color,
    val dotInner: Color,
    val isDark: Boolean
)

val LightNightbandColors = NightbandColors(
    canvas = Color(0xFFF9F9FB),
    canvasBottom = Color(0xFFE5E5EA),
    surface = Color(0xFFFFFFFF),
    surfaceElevated = Color(0xFFF2F2F7),
    surfaceSubtle = Color(0xFFECECF1),
    accent = Color(0xFFFF3B30),
    accentVariant = Color(0xFFD92D23),
    accentSoft = Color(0x18FF3B30),
    accentBorder = Color(0x55FF3B30),
    onAccent = Color(0xFFFFFFFF),
    onCanvas = Color(0xFF1C1C1E),
    onSurface = Color(0xFF1C1C1E),
    onSurfaceMuted = Color(0xFF8E8E93),
    outline = Color(0xFFD8D8E0),
    success = Color(0xFF28CD41),
    error = Color(0xFFFF3B30),
    chipSelectedBg = Color(0xFF1C1C1E),
    chipSelectedFg = Color(0xFFFFFFFF),
    miniPlayerBg = Color(0xFF1C1C1E),
    miniPlayerFg = Color(0xFFFFFFFF),
    dotOuter = Color(0xFF8E8E93),
    dotInner = Color(0xFF1C1C1E),
    isDark = false
)

val DarkNightbandColors = NightbandColors(
    canvas = Color(0xFF131316),
    canvasBottom = Color(0xFF0E0E10),
    surface = Color(0xFF1C1C1E),
    surfaceElevated = Color(0xFF26262B),
    surfaceSubtle = Color(0xFF17171A),
    accent = Color(0xFFFF3B30),
    accentVariant = Color(0xFFE02E24),
    accentSoft = Color(0x22FF3B30),
    accentBorder = Color(0x66FF3B30),
    onAccent = Color(0xFFFFFFFF),
    onCanvas = Color(0xFFF9F9FB),
    onSurface = Color(0xFFF2F2F7),
    onSurfaceMuted = Color(0xFF8E8E93),
    outline = Color(0xFF2E2E35),
    success = Color(0xFF30D158),
    error = Color(0xFFFF453A),
    chipSelectedBg = Color(0xFFFF3B30),
    chipSelectedFg = Color(0xFFFFFFFF),
    miniPlayerBg = Color(0xFF242429),
    miniPlayerFg = Color(0xFFF9F9FB),
    dotOuter = Color(0xFF8E8E93),
    dotInner = Color(0xFFF2F2F7),
    isDark = true
)

val OledNightbandColors = NightbandColors(
    canvas = Color(0xFF000000),
    canvasBottom = Color(0xFF000000),
    surface = Color(0xFF0B0B0D),
    surfaceElevated = Color(0xFF151519),
    surfaceSubtle = Color(0xFF08080A),
    accent = Color(0xFFFF3B30),
    accentVariant = Color(0xFFE02E24),
    accentSoft = Color(0x26FF3B30),
    accentBorder = Color(0x66FF3B30),
    onAccent = Color(0xFFFFFFFF),
    onCanvas = Color(0xFFFFFFFF),
    onSurface = Color(0xFFF5F5F7),
    onSurfaceMuted = Color(0xFF8E8E93),
    outline = Color(0xFF1F1F26),
    success = Color(0xFF30D158),
    error = Color(0xFFFF453A),
    chipSelectedBg = Color(0xFFFF3B30),
    chipSelectedFg = Color(0xFFFFFFFF),
    miniPlayerBg = Color(0xFF121216),
    miniPlayerFg = Color(0xFFFFFFFF),
    dotOuter = Color(0xFF636366),
    dotInner = Color(0xFFFFFFFF),
    isDark = true
)

fun colorsForThemeMode(mode: AppThemeMode): NightbandColors = when (mode) {
    AppThemeMode.LIGHT -> LightNightbandColors
    AppThemeMode.DARK -> DarkNightbandColors
    AppThemeMode.OLED -> OledNightbandColors
}

val LocalNightbandColors = staticCompositionLocalOf { DarkNightbandColors }

val NightCanvas: Color
    @Composable @ReadOnlyComposable get() = LocalNightbandColors.current.canvas

val NightCanvasBottom: Color
    @Composable @ReadOnlyComposable get() = LocalNightbandColors.current.canvasBottom

val NightSurface: Color
    @Composable @ReadOnlyComposable get() = LocalNightbandColors.current.surface

val NightSurfaceElevated: Color
    @Composable @ReadOnlyComposable get() = LocalNightbandColors.current.surfaceElevated

val NightSurfaceSubtle: Color
    @Composable @ReadOnlyComposable get() = LocalNightbandColors.current.surfaceSubtle

val WarmGold: Color
    @Composable @ReadOnlyComposable get() = LocalNightbandColors.current.accent

val WarmGoldVariant: Color
    @Composable @ReadOnlyComposable get() = LocalNightbandColors.current.accentVariant

val WarmGoldSoft: Color
    @Composable @ReadOnlyComposable get() = LocalNightbandColors.current.accentSoft

val WarmGoldBorder: Color
    @Composable @ReadOnlyComposable get() = LocalNightbandColors.current.accentBorder

val NightOnAccent: Color
    @Composable @ReadOnlyComposable get() = LocalNightbandColors.current.onAccent

val NightOnCanvas: Color
    @Composable @ReadOnlyComposable get() = LocalNightbandColors.current.onCanvas

val NightOnSurface: Color
    @Composable @ReadOnlyComposable get() = LocalNightbandColors.current.onSurface

val NightOnSurfaceMuted: Color
    @Composable @ReadOnlyComposable get() = LocalNightbandColors.current.onSurfaceMuted

val NightOutline: Color
    @Composable @ReadOnlyComposable get() = LocalNightbandColors.current.outline

val NightSuccess: Color
    @Composable @ReadOnlyComposable get() = LocalNightbandColors.current.success

val NightError: Color
    @Composable @ReadOnlyComposable get() = LocalNightbandColors.current.error

val NightChipSelectedBg: Color
    @Composable @ReadOnlyComposable get() = LocalNightbandColors.current.chipSelectedBg

val NightChipSelectedFg: Color
    @Composable @ReadOnlyComposable get() = LocalNightbandColors.current.chipSelectedFg

val NightMiniPlayerBg: Color
    @Composable @ReadOnlyComposable get() = LocalNightbandColors.current.miniPlayerBg

val NightMiniPlayerFg: Color
    @Composable @ReadOnlyComposable get() = LocalNightbandColors.current.miniPlayerFg

val NightDotOuter: Color
    @Composable @ReadOnlyComposable get() = LocalNightbandColors.current.dotOuter

val NightDotInner: Color
    @Composable @ReadOnlyComposable get() = LocalNightbandColors.current.dotInner

val NightIsDark: Boolean
    @Composable @ReadOnlyComposable get() = LocalNightbandColors.current.isDark
