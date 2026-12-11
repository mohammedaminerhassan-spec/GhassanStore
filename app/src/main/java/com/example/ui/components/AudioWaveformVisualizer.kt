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
@Composable
fun AudioWaveformVisualizer(
    modifier: Modifier = Modifier,
    isActive: Boolean = true,
    barCount: Int = 22,
    barColor: Color = Color(0xFF8B5CF6),
    barWidth: Dp = 4.dp,
    barGap: Dp = 4.dp
) {
    // Unconditional transition (was conditionally created only when active —
    // a composition-structure change on every toggle) and the phase is read
    // INSIDE the Canvas draw block (draw-phase read), so animation frames
    // invalidate only the canvas, never recompose the caller.
    val infiniteTransition = rememberInfiniteTransition(label = "waveform")
    val animatedPhase by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = (2 * Math.PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(2000, easing = LinearEasing), // Reduced from 1200ms to 2000ms for lower CPU
            repeatMode = RepeatMode.Restart
        ),
        label = "wave_phase"
    )
    Canvas(modifier = modifier) {
        val phase = if (isActive) animatedPhase else 0f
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
