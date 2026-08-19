package com.example.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

// ══════════════════════════════════════════════════════════
// GHASSANSTORE PREMIUM DESIGN SYSTEM — UNIFIED COLOR PALETTE
// ══════════════════════════════════════════════════════════

// Brand Primary — Deep Violet / Indigo
val Brand = Color(0xFF7C3AED)
val BrandLight = Color(0xFF8B5CF6)
val BrandDark = Color(0xFF5B21B6)
val BrandGlow = Color(0xFF7C3AED)

// Brand Secondary — Electric Indigo
val Accent = Color(0xFF6366F1)
val AccentLight = Color(0xFF818CF8)
val AccentDark = Color(0xFF4338CA)

// Success — Emerald
val Success = Color(0xFF10B981)
val SuccessLight = Color(0xFF34D399)
val SuccessDark = Color(0xFF059669)
val SuccessContainer = Color(0xFF064E3B)

// Error — Rose
val Error = Color(0xFFEF4444)
val ErrorLight = Color(0xFFFCA5A5)
val ErrorDark = Color(0xFFDC2626)
val ErrorContainer = Color(0xFF450A0A)

// Warning — Amber
val Warning = Color(0xFFF59E0B)
val WarningLight = Color(0xFFFCD34D)
val WarningContainer = Color(0xFF451A03)

// WhatsApp
val WhatsApp = Color(0xFF25D366)

// Gold Accent — Moroccan
val Gold = Color(0xFFD97706)
val GoldLight = Color(0xFFFBBF24)
val GoldContainer = Color(0xFF1C1400)

// ── STATIC DARK VALUES (used in Theme.kt colorScheme) ────
val DarkBackground = Color(0xFF09090B) // Premium very dark gray/blue
val DarkSurface = Color(0xFF141417)
val DarkSurfaceVariant = Color(0xFF1E1E24)
val DarkSurfaceHigh = Color(0xFF27272F)
val DarkBorder = Color(0xFF2C2C35)
val DarkBorderBright = Color(0xFF3F3F4A)
val DarkOnBackground = Color(0xFFFFFFFF)
val DarkOnSurface = Color(0xFFF0F0F0)
val DarkOnSurfaceMuted = Color(0xFF888888)
val DarkOnSurfaceDim = Color(0xFF555555)

val LightBackground = Color(0xFFFFFFFF)
val LightSurface = Color(0xFFFFFFFF)
val LightSurfaceVariant = Color(0xFFF5F5F5)
val LightOnBackground = Color(0xFF000000)
val LightOnSurface = Color(0xFF111111)
val LightOnSurfaceMuted = Color(0xFF666666)

// ── GRADIENT PRESETS ─────────────────────────────────────
val GradientBrand = listOf(Color(0xFF7C3AED), Color(0xFF6366F1))
val GradientBrandExtended = listOf(Color(0xFF9333EA), Color(0xFF7C3AED), Color(0xFF6366F1))
val GradientDark = listOf(Color(0xFF000000), Color(0xFF0A0A0A))
val GradientCard = listOf(Color(0xFF1A1A25), Color(0xFF22222F))
val GradientSuccess = listOf(Color(0xFF059669), Color(0xFF10B981))
val GradientGold = listOf(Color(0xFFB45309), Color(0xFFD97706), Color(0xFFFBBF24))
val GradientMoroccan = listOf(Color(0xFF7C3AED), Color(0xFF4338CA))
val GradientCool = listOf(Color(0xFF1E3A5F), Color(0xFF0F2A44))

// ── NEON / GLOW ACCENTS ───────────────────────────────────
val NeonPurple = Color(0xFFBF5FFF)
val NeonBlue = Color(0xFF38BDF8)
val NeonGreen = Color(0xFF22D3EE)
val NeonPink = Color(0xFFEC4899)

// ── GLASSMORPHISM SURFACE TOKENS ──────────────────────────
val GlassSurface = Color(0x1AFFFFFF)          // 10% white — glass bg
val GlassBorder = Color(0x33FFFFFF)            // 20% white — glass border
val GlassSurfaceDark = Color(0x14000000)       // 8%  black — dark glass bg
val GlassBorderDark = Color(0x1AFFFFFF)        // 10% white — dark glass border

// ── CALL SCREEN SPECIFIC ──────────────────────────────────
val CallBgDeep = Color(0xFF040412)
val CallAccentPurple = Color(0xFF1A0050)
