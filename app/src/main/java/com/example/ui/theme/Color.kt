package com.example.ui.theme
import androidx.compose.ui.graphics.Color

// Modern, trustworthy commerce palette (deep royal cobalt + neutral slate)
val Brand = Color(0xFF1D4ED8)
val BrandLight = Color(0xFF2563EB)
val BrandDark = Color(0xFF1E40AF)
val BrandGlow = Color(0xFF2563EB)

val Accent = Color(0xFF0F172A)
val AccentLight = Color(0xFF334155)
val AccentDark = Color(0xFF020617)

val Success = Color(0xFF10B981)
val SuccessLight = Color(0xFF34D399)
val SuccessDark = Color(0xFF059669)
val SuccessContainer = Color(0xFF064E3B)

val Error = Color(0xFFEF4444)
val ErrorLight = Color(0xFFFCA5A5)
val ErrorDark = Color(0xFFDC2626)
val ErrorContainer = Color(0xFF450A0A)

val Warning = Color(0xFFF59E0B)
val WarningLight = Color(0xFFFCD34D)
val WarningContainer = Color(0xFF451A03)

val WhatsApp = Color(0xFF25D366)
val Gold = Color(0xFFD97706)
val GoldLight = Color(0xFFFBBF24)
val GoldContainer = Color(0xFF1C1400)

// Neutral obsidian dark surfaces (no heavy purple cast)
val DarkBackground = Color(0xFF0B0E14)
val DarkSurface = Color(0xFF12161F)
val DarkSurfaceVariant = Color(0xFF1A202C)
val DarkSurfaceHigh = Color(0xFF232B3A)
val DarkBorder = Color(0xFF273041)
val DarkBorderBright = Color(0xFF3A465C)
val DarkOnBackground = Color(0xFFF8FAFC)
val DarkOnSurface = Color(0xFFE2E8F0)
val DarkOnSurfaceMuted = Color(0xFF94A3B8)
val DarkOnSurfaceDim = Color(0xFF64748B)

// Crisp, bright retail light surfaces
val LightBackground = Color(0xFFF7F8FA)
val LightSurface = Color(0xFFFFFFFF)
val LightSurfaceVariant = Color(0xFFF1F5F9)
val LightSurfaceHigh = Color(0xFFE2E8F0)
val LightOnBackground = Color(0xFF0F172A)
val LightOnSurface = Color(0xFF1E293B)
val LightOnSurfaceMuted = Color(0xFF64748B)

val GradientBrand = listOf(Color(0xFF1E40AF), Color(0xFF2563EB))
val GradientBrandSoft = listOf(Color(0xFF2563EB), Color(0xFF3B82F6))
val GradientBrandGlow = listOf(Color(0xFF2563EB).copy(alpha = 0.20f), Color.Transparent)
val GradientDark = listOf(Color(0xFF0B0E14), Color(0xFF12161F))
val GradientCard = listOf(Color(0xFF12161F), Color(0xFF1A202C))
val GradientCardHover = listOf(Color(0xFF1A202C), Color(0xFF232B3A))
val GradientSuccess = listOf(Color(0xFF059669), Color(0xFF10B981))
val GradientGold = listOf(Color(0xFFB45309), Color(0xFFD97706), Color(0xFFFBBF24))

val LightCardBorder = Color(0xFFE2E8F0)
val LightBorderBright = Color(0xFFCBD5E1)
val CallBgDeep = Color(0xFF06080D)
val CallAccentPurple = Color(0xFF0F172A)

// Liquid Glass — refined translucent surfaces over content/media.
val GlassFillLight = Color(0xB3FFFFFF)        // white 70%
val GlassFillStrongLight = Color(0xD9FFFFFF)  // white 85%
val GlassFillSubtleLight = Color(0x80FFFFFF)  // white 50%
val GlassBorderLight = Color(0x1F0F172A)      // slate 12%
val GlassHighlightLight = Color(0xE6FFFFFF)   // white 90%
val GlassScrimLight = Color(0x52000000)       // black 32%
val GlassSheenLight = listOf(Color(0x66FFFFFF), Color(0x0DFFFFFF), Color.Transparent)

val GlassFillDark = Color(0x8C12161F)         // DarkSurface @55%
val GlassFillStrongDark = Color(0xB312161F)   // DarkSurface @70%
val GlassFillSubtleDark = Color(0x6612161F)   // DarkSurface @40%
val GlassBorderDark = Color(0x26FFFFFF)       // white 15%
val GlassHighlightDark = Color(0x40FFFFFF)    // white 25%
val GlassScrimDark = Color(0x99000000)        // black 60%
val GlassSheenDark = listOf(Color(0x24FFFFFF), Color(0x08FFFFFF), Color.Transparent)
