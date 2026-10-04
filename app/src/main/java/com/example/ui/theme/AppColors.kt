package com.example.ui.theme

import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color

data class AppColors(
    val background: Color,
    val surface: Color,
    val surfaceVariant: Color,
    val surfaceHigh: Color,
    val onBackground: Color,
    val onSurface: Color,
    val onSurfaceMuted: Color,
    val onSurfaceDim: Color,
    val border: Color,
    val borderBright: Color,
    val success: Color,
    val warning: Color,
    val error: Color,
    val isDark: Boolean
)

val LightAppColors = AppColors(
    background = LightBackground,
    surface = LightSurface,
    surfaceVariant = LightSurfaceVariant,
    surfaceHigh = Color(0xFFECECEC),
    onBackground = LightOnBackground,
    onSurface = LightOnSurface,
    onSurfaceMuted = LightOnSurfaceMuted,
    onSurfaceDim = Color(0xFF999999),
    border = Color(0xFFD0D0D0),
    borderBright = Color(0xFFE0E0E0),
    success = SuccessDark,
    warning = Gold,
    error = ErrorDark,
    isDark = false
)

val DarkAppColors = AppColors(
    background = DarkBackground,
    surface = DarkSurface,
    surfaceVariant = DarkSurfaceVariant,
    surfaceHigh = DarkSurfaceHigh,
    onBackground = DarkOnBackground,
    onSurface = DarkOnSurface,
    onSurfaceMuted = DarkOnSurfaceMuted,
    onSurfaceDim = DarkOnSurfaceDim,
    border = DarkBorder,
    borderBright = DarkBorderBright,
    success = Success,
    warning = Warning,
    error = Error,
    isDark = true
)

val LocalAppColors = staticCompositionLocalOf { DarkAppColors }
