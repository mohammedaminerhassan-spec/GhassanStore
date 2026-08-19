package com.example.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * A highly reusable Glassmorphism component for premium UI overlays.
 * Applies a true background blur on supported Android versions.
 */
@Composable
fun GlassmorphismContainer(
    modifier: Modifier = Modifier,
    blurRadius: Dp = 16.dp,
    backgroundColor: Color = Color.White.copy(alpha = 0.15f),
    cornerRadius: Dp = 16.dp,
    content: @Composable () -> Unit
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(cornerRadius))
            .background(backgroundColor)
            // Real blur requires Android 12+. For older versions, the semi-transparent background acts as a fallback.
            .blur(blurRadius)
    ) {
        content()
    }
}

/**
 * A full-screen glass overlay, often used behind dialogs or bottom sheets.
 */
@Composable
fun FullScreenGlassOverlay(
    modifier: Modifier = Modifier,
    blurRadius: Dp = 20.dp,
    alpha: Float = 0.3f
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = alpha))
            .blur(blurRadius)
    )
}
