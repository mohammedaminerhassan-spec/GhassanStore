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
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.LocalLayoutDirection
import com.example.core.localization.AppLanguage

private val DarkColorScheme = darkColorScheme(

    primary = BrandLight,
    onPrimary = Color(0xFF1E1033),
    primaryContainer = Color(0xFF3B1E8C),
    onPrimaryContainer = Color(0xFFE9D8FF),

    secondary = AccentLight,
    onSecondary = Color(0xFF0A0060),
    secondaryContainer = Color(0xFF1E1E6B),
    onSecondaryContainer = Color(0xFFD8D8FF),

    tertiary = GoldLight,
    onTertiary = Color(0xFF2D1B00),
    tertiaryContainer = Color(0xFF3D2800),
    onTertiaryContainer = Color(0xFFFDE68A),

    error = ErrorLight,
    onError = Color(0xFF1A0000),
    errorContainer = ErrorContainer,
    onErrorContainer = ErrorLight,

    background = DarkBackground,
    onBackground = DarkOnBackground,

    surface = DarkSurface,
    onSurface = DarkOnSurface,
    surfaceVariant = DarkSurfaceVariant,
    onSurfaceVariant = DarkOnSurfaceMuted,

    surfaceContainerLowest = Color(0xFF0B0B12),
    surfaceContainerLow = DarkSurface,
    surfaceContainer = DarkSurfaceVariant,
    surfaceContainerHigh = DarkSurfaceHigh,
    surfaceContainerHighest = DarkBorderBright,
    surfaceBright = DarkSurfaceHigh,
    surfaceDim = Color(0xFF101018),

    outline = Color(0xFF8E8EA3),
    outlineVariant = Color(0xFF6A6A80),

    scrim = Color(0xFF000000),

    inverseSurface = Color(0xFFE8EAFF),
    inverseOnSurface = Color(0xFF0D0D1F),
    inversePrimary = Color(0xFFA78BFA),

    surfaceTint = BrandLight
)

private val LightColorScheme = lightColorScheme(
    primary = Brand,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFEDE0FF),
    onPrimaryContainer = Color(0xFF21005E),

    secondary = Accent,
    onSecondary = Color(0xFF0A0060),
    secondaryContainer = Color(0xFFE0E0FF),
    onSecondaryContainer = Color(0xFF0A0060),

    tertiary = Gold,
    onTertiary = Color(0xFF2D1B00),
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

    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = LightSurface,
    surfaceContainer = LightSurfaceVariant,
    surfaceContainerHigh = Color(0xFFECECEC),
    surfaceContainerHighest = Color(0xFFE4E4EF),
    surfaceBright = Color(0xFFFFFFFF),
    surfaceDim = Color(0xFFECECEC),

    outline = Color(0xFF6E6E82),
    outlineVariant = Color(0xFFC3C3D4),

    inverseSurface = Color(0xFF111111),
    inverseOnSurface = Color(0xFFF0EFFE),
    inversePrimary = BrandDark,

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

    val appStrings = remember(language) { buildAppStrings(language) }

    val layoutDirection = if (language == AppLanguage.ARABIC || language == AppLanguage.AMAZIGH) {
        LayoutDirection.Rtl
    } else {
        LayoutDirection.Ltr
    }

    CompositionLocalProvider(
        LocalAppColors provides appColors,
        LocalAppStrings provides appStrings,
        LocalLayoutDirection provides layoutDirection
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = AppTypography,
            shapes = AppShapes,
            content = content
        )
    }
}
