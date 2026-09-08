package com.example.ui.components

import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.sin

// ═══════════════════════════════════════════════════════════════
//  PREMIUM AUDIO WAVEFORM VISUALIZER (Animated)
// ═══════════════════════════════════════════════════════════════

/**
 * A premium animated audio waveform bar visualizer.
 * Used in VoiceCallScreen to give a live-audio feel.
 *
 * @param isActive  when true the bars animate; when false they stay flat
 * @param barCount  number of bars to render
 * @param barColor  the color of each bar
 * @param barWidth  width of each individual bar
 * @param barGap    gap between bars
 */
@Composable
fun AudioWaveformVisualizer(
    modifier: Modifier = Modifier,
    isActive: Boolean = true,
    barCount: Int = 22,
    barColor: Color = Color(0xFF8B5CF6),
    barWidth: Dp = 4.dp,
    barGap: Dp = 4.dp
) {
    val infiniteTransition = rememberInfiniteTransition(label = "waveform")

    // Animate a phase offset to make the bars wave
    val phase by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = (2 * Math.PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(1200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "wave_phase"
    )

    Canvas(modifier = modifier) {
        val totalBarWidth = barWidth.toPx()
        val totalGap = barGap.toPx()
        val maxHeight = size.height
        val minHeight = maxHeight * 0.1f

        val step = totalBarWidth + totalGap
        val startX = (size.width - (barCount * step - totalGap)) / 2

        for (i in 0 until barCount) {
            val barHeight = if (isActive) {
                val angle = phase + (i.toFloat() / barCount) * 2 * Math.PI.toFloat()
                val normalized = (sin(angle.toDouble()).toFloat() + 1f) / 2f
                // Add a secondary frequency for richness
                val normalized2 = (sin((angle * 2.3).toDouble()).toFloat() + 1f) / 2f
                minHeight + (maxHeight - minHeight) * ((normalized * 0.6f + normalized2 * 0.4f))
            } else {
                minHeight
            }

            val x = startX + i * step
            val top = (maxHeight - barHeight) / 2
            drawRoundRect(
                color = barColor,
                topLeft = androidx.compose.ui.geometry.Offset(x, top),
                size = androidx.compose.ui.geometry.Size(totalBarWidth, barHeight),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(totalBarWidth / 2)
            )
        }
    }
}
