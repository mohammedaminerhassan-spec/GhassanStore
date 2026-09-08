package com.example.ui.components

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

// ─── PRIMARY BUTTON — Premium gradient + glow ───────────────
@Composable
fun PrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: ImageVector? = null,
    isLoading: Boolean = false
) {
    val gradient = if (enabled && !isLoading) GradientBrandSoft else listOf(LocalAppColors.current.surfaceVariant, LocalAppColors.current.surfaceVariant)
    Box(
        modifier = modifier
            .height(52.dp)
            .clip(RoundedCornerShape(AppRadius.lg))
            .background(Brush.linearGradient(gradient))
            .then(
                if (enabled && !isLoading) Modifier
                    .border(1.dp, Color.White.copy(alpha=0.12f), RoundedCornerShape(AppRadius.lg))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) { onClick() }
                else Modifier
            ),
        contentAlignment = Alignment.Center
    ) {
        if (isLoading) {
            CircularProgressIndicator(modifier = Modifier.size(20.dp), color = Color.White, strokeWidth = 2.dp)
        } else {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm)) {
                if (icon != null) Icon(icon, null, modifier = Modifier.size(18.dp), tint = Color.White)
                Text(text, fontWeight = FontWeight.ExtraBold, fontSize = 15.sp, color = if (enabled) Color.White else LocalAppColors.current.onSurfaceMuted)
            }
        }
    }
}

// ─── SECONDARY BUTTON ───────────────────────────────────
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
        border = ButtonDefaults.outlinedButtonBorder.copy(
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

// ─── SELECTABLE CHIP ────────────────────────────────────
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
    Box(
        modifier = modifier
            .background(
                if (isSelected) selectedColor.copy(alpha = 0.2f) else unselectedColor,
                RoundedCornerShape(AppRadius.md)
            )
            .border(
                1.dp,
                if (isSelected) selectedBorderColor else unselectedBorderColor,
                RoundedCornerShape(AppRadius.md)
            )
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) { onClick() }
            .padding(horizontal = AppSpacing.md, vertical = AppSpacing.sm)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
            color = if (isSelected) selectedBorderColor else LocalAppColors.current.onSurfaceMuted
        )
    }
}

// ─── GRADIENT ACTION BUTTON ─────────────────────────────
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

// ─── PROFILE ACTION BUTTON ──────────────────────────────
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

// GsIconButton moved to MaterialComponents.kt
