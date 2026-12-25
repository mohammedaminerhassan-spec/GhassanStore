package com.ghassanstore.app.ui.components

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
import com.ghassanstore.app.ui.theme.LocalAppColors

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
            drawRect(
                brush = Brush.linearGradient(
                    colors = sheen,
                    start = Offset.Zero,
                    end = Offset(size.width, size.height),
                )
            )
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
