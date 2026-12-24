package com.example.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import com.example.ui.theme.LocalAppColors

/**
 * Liquid Glass primitives.
 *
 * A glass surface = translucent fill + static diagonal sheen + soft base
 * border + top-edge highlight. Deliberately NO backdrop blur and NO animated
 * sheen: cheap enough to stay smooth at 120fps inside scrolling lists, and
 * the fill alphas (see theme/Color.kt Glass* tokens) keep content legible
 * with plain translucency on every API level. Text placed on glass must use
 * solid onSurface/onBackground colors — never alpha copies of muted text.
 */
@Composable
fun Modifier.liquidGlass(
    shape: Shape,
    fill: Color = LocalAppColors.current.glassFill,
): Modifier {
    val sheen = LocalAppColors.current.glassSheen
    val highlight = LocalAppColors.current.glassHighlight
    val borderColor = LocalAppColors.current.glassBorder
    return this
        .clip(shape)
        .background(fill, shape)
        .drawBehind {
            // Diagonal sheen wash (static gradient — no animation loop).
            drawRect(
                brush = Brush.linearGradient(
                    colors = sheen,
                    start = Offset.Zero,
                    end = Offset(size.width, size.height),
                )
            )
            // Rim light: bright at the top edge, fading into the base border.
            val outline = shape.createOutline(size, layoutDirection, this)
            val path = Path().apply { addOutline(outline) }
            drawPath(
                path = path,
                brush = Brush.verticalGradient(
                    colors = listOf(highlight, borderColor, Color.Transparent),
                    startY = 0f,
                    endY = size.height * 0.6f,
                ),
                style = Stroke(width = 1.dp.toPx()),
            )
        }
}

/**
 * Glass twin of GsCard: translucent container with the liquidGlass finish.
 * [onClick] uses a borderless ripple-less press (glass surfaces read better
 * without a ripple wash).
 */
@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(AppRadius.xl),
    fill: Color = LocalAppColors.current.glassFillStrong,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    Box(
        modifier = modifier
            .liquidGlass(shape, fill)
            .then(
                if (onClick != null) {
                    Modifier.clickable(
                        interactionSource = interactionSource,
                        indication = null,
                        onClick = onClick,
                    )
                } else {
                    Modifier
                }
            )
    ) {
        Column(content = content)
    }
}
