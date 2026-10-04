package com.example.ui.components

import android.graphics.RenderEffect as AndroidRenderEffect
import android.graphics.Shader
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

@Composable
fun GlassmorphismContainer(
    modifier: Modifier = Modifier,
    blurRadius: Dp = 16.dp,
    backgroundColor: Color = Color.White.copy(alpha = 0.15f),
    cornerRadius: Dp = 16.dp,
    content: @Composable () -> Unit
) {
    val density = LocalDensity.current
    val radiusPx = with(density) { blurRadius.toPx() }
    val shape = RoundedCornerShape(cornerRadius)

    val bgModifier = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && radiusPx > 0f) {
        Modifier
            .clip(shape)
            .background(backgroundColor)
            .graphicsLayer {
                clip = true
                renderEffect = AndroidRenderEffect.createBlurEffect(radiusPx, radiusPx, Shader.TileMode.CLAMP).asComposeRenderEffect()
            }
            .border(0.5.dp, Color.White.copy(alpha = 0.18f), shape)
    } else {

        Modifier
            .clip(shape)
            .background(backgroundColor)
            .blur(blurRadius)
            .border(0.5.dp, Color.White.copy(alpha = 0.12f), shape)
    }

    Box(modifier = modifier.clip(shape)) {

        Box(modifier = Modifier.matchParentSize().then(bgModifier))

        Box(modifier = Modifier.matchParentSize()) { content() }
    }
}

@Composable
fun FullScreenGlassOverlay(
    modifier: Modifier = Modifier,
    blurRadius: Dp = 20.dp,
    alpha: Float = 0.3f
) {
    val density = LocalDensity.current
    val radiusPx = with(density) { blurRadius.toPx() }
    val overlayModifier = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && radiusPx > 0f) {
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = alpha))
            .graphicsLayer {
                renderEffect = AndroidRenderEffect.createBlurEffect(radiusPx, radiusPx, Shader.TileMode.CLAMP).asComposeRenderEffect()
            }
    } else {
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = alpha))
            .blur(blurRadius)
    }
    Box(modifier = modifier.then(overlayModifier))
}
