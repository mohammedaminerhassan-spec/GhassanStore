package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.theme.*

@Composable
fun PrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: ImageVector? = null,
    isLoading: Boolean = false
) {
    // P1 FIX: was Box+clickable(indication=null) — no ripple, no semantics,
    // not accessible. Now M3 Button (ripple + semantics + min touch target)
    // with gradient brush container.
    val gradient = if (enabled && !isLoading) GradientBrandSoft else listOf(LocalAppColors.current.surfaceVariant, LocalAppColors.current.surfaceVariant)
    Button(
        onClick = onClick,
        enabled = enabled && !isLoading,
        shape = RoundedCornerShape(AppRadius.lg),
        border = if (enabled && !isLoading) BorderStroke(1.dp, Color.White.copy(alpha = 0.12f)) else null,
        colors = ButtonDefaults.buttonColors(
            containerColor = Color.Transparent,
            contentColor = Color.White,
            disabledContainerColor = Color.Transparent,
            disabledContentColor = LocalAppColors.current.onSurfaceMuted
        ),
        contentPadding = PaddingValues(horizontal = AppSpacing.lg, vertical = AppSpacing.sm),
        modifier = modifier
            .height(52.dp)
            .background(Brush.linearGradient(gradient), RoundedCornerShape(AppRadius.lg))
    ) {
        if (isLoading) {
            CircularProgressIndicator(modifier = Modifier.size(20.dp), color = Color.White, strokeWidth = 2.dp)
        } else {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm)) {
                if (icon != null) Icon(icon, null, modifier = Modifier.size(18.dp))
                Text(text, fontWeight = FontWeight.ExtraBold, fontSize = 15.sp, fontFamily = AppFontFamily)
            }
        }
    }
}

// P1: unified alias — migrate all screens to GsPrimaryButton, then delete
// PrimaryButton / GradientActionButton / LiquidButton duplicates.
// NOTE: `typealias` cannot name a function (functions are not types) —
// use a forwarding composable instead.
@Composable
fun GsPrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: ImageVector? = null,
    isLoading: Boolean = false
) {
    PrimaryButton(text, onClick, modifier, enabled, icon, isLoading)
}

@Composable
fun SecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null
) {
    OutlinedButton(
        onClick = onClick,
        shape = RoundedCornerShape(AppRadius.lg),
        border = ButtonDefaults.outlinedButtonBorder(enabled = true).copy(
            brush = Brush.linearGradient(GradientBrand)
        ),
        colors = ButtonDefaults.outlinedButtonColors(
            contentColor = BrandLight
        ),
        modifier = modifier.height(52.dp)
    ) {
        if (icon != null) {
            Icon(imageVector = icon, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(AppSpacing.sm))
        }
        Text(text = text, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
    }
}

@Composable
fun SelectableChip(
    text: String,
    isSelected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    selectedColor: Color = BrandLight,
    unselectedColor: Color = LocalAppColors.current.surfaceHigh,
    selectedBorderColor: Color = BrandLight,
    unselectedBorderColor: Color = LocalAppColors.current.border
) {
    // P1 FIX: was Box+clickable(indication=null) — restored M3 FilterChip ripple + semantics.
    FilterChip(
        selected = isSelected,
        onClick = onClick,
        label = {
            Text(
                text = text,
                style = MaterialTheme.typography.labelMedium,
                fontFamily = AppFontFamily,
                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal
            )
        },
        shape = RoundedCornerShape(AppRadius.md),
        colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = selectedColor.copy(alpha = 0.2f),
            containerColor = unselectedColor,
            selectedLabelColor = selectedBorderColor,
            labelColor = LocalAppColors.current.onSurfaceMuted
        ),
        border = FilterChipDefaults.filterChipBorder(
            enabled = true,
            selected = isSelected,
            borderColor = unselectedBorderColor,
            selectedBorderColor = selectedBorderColor
        ),
        modifier = modifier
    )
}

@Composable
fun GradientActionButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    gradient: List<Color> = listOf(Color(0xFFEC4899), Color(0xFF8B5CF6)),
    enabled: Boolean = true
) {
    Box(
        modifier = modifier
            .height(52.dp)
            .fillMaxWidth()
            .let { mod ->
                if (enabled) mod
                    .background(Brush.linearGradient(gradient), RoundedCornerShape(AppRadius.lg))
                    .clip(RoundedCornerShape(AppRadius.lg))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) { onClick() }
                else mod
                    .background(LocalAppColors.current.surfaceVariant, RoundedCornerShape(AppRadius.lg))
            },
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            fontWeight = FontWeight.Bold,
            fontSize = 16.sp,
            color = if (enabled) Color.White else LocalAppColors.current.onSurfaceMuted
        )
    }
}

@Composable
fun ProfileActionButton(
    text: String,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    containerColor: Color = LocalAppColors.current.surface,
    iconTint: Color = BrandLight
) {
    Button(
        onClick = onClick,
        colors = ButtonDefaults.buttonColors(containerColor = containerColor),
        shape = RoundedCornerShape(AppRadius.md),
        modifier = modifier.height(44.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = text,
                tint = iconTint,
                modifier = Modifier.size(16.dp)
            )
            Text(
                text = text,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                color = LocalAppColors.current.onSurface
            )
        }
    }
}
