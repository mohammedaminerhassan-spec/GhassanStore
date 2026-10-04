package com.example.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import com.example.core.localization.AppLanguage

private val DarkColorScheme = darkColorScheme(

    primary = BrandLight,
    onPrimary = Color.White,
    primaryContainer = Color(0xFF3B1E8C),
    onPrimaryContainer = Color(0xFFE9D8FF),

    secondary = AccentLight,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFF1E1E6B),
    onSecondaryContainer = Color(0xFFD8D8FF),

    tertiary = GoldLight,
    onTertiary = Color(0xFF2D1B00),
    tertiaryContainer = Color(0xFF3D2800),
    onTertiaryContainer = Color(0xFFFDE68A),

    error = ErrorLight,
    // P1 FIX: onError was 0xFF690005 on ErrorLight — fails 4.5:1 contrast.
    // Use near-black for readable text on light-red error.
    onError = Color(0xFF1A0000),
    errorContainer = ErrorContainer,
    onErrorContainer = ErrorLight,

    background = DarkBackground,
    onBackground = DarkOnBackground,

    surface = DarkSurface,
    onSurface = DarkOnSurface,
    surfaceVariant = DarkSurfaceVariant,
    onSurfaceVariant = DarkOnSurfaceMuted,

    outline = DarkBorder,
    outlineVariant = DarkBorderBright,

    scrim = Color(0xFF000000),

    inverseSurface = Color(0xFFE8EAFF),
    inverseOnSurface = Color(0xFF0D0D1F),
    inversePrimary = BrandDark,

    surfaceTint = BrandLight
)

private val LightColorScheme = lightColorScheme(
    primary = Brand,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFEDE0FF),
    onPrimaryContainer = Color(0xFF21005E),

    secondary = Accent,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE0E0FF),
    onSecondaryContainer = Color(0xFF0A0060),

    tertiary = Gold,
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFFF0C8),
    onTertiaryContainer = Color(0xFF2D1B00),

    error = ErrorDark,
    onError = Color.White,
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),

    background = LightBackground,
    onBackground = LightOnBackground,
    surface = LightSurface,
    onSurface = LightOnSurface,
    surfaceVariant = LightSurfaceVariant,
    onSurfaceVariant = LightOnSurfaceMuted,

    outline = Color(0xFFB0B0C8),
    outlineVariant = Color(0xFFD8D8F0),

    inverseSurface = Color(0xFF111111),
    inverseOnSurface = Color(0xFFF0EFFE),
    inversePrimary = BrandLight,

    surfaceTint = Brand
)

@Composable
fun MyApplicationTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    language: AppLanguage = AppLanguage.ARABIC,
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit,
) {
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = androidx.compose.ui.platform.LocalContext.current
            if (darkTheme) androidx.compose.material3.dynamicDarkColorScheme(context)
            else androidx.compose.material3.dynamicLightColorScheme(context)
        }
        darkTheme -> DarkColorScheme
        else -> LightColorScheme
    }

    val appColors = if (darkTheme) DarkAppColors else LightAppColors

    val appStrings = remember(language, darkTheme) { buildAppStrings(language) }

    CompositionLocalProvider(
        LocalAppColors provides appColors,
        LocalAppStrings provides appStrings
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = AppTypography,
            shapes = AppShapes,
            content = content
        )
    }
}
