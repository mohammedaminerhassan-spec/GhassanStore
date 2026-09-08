package com.example.ui.components

import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.theme.*

// ─── SHIMMER EFFECT ────────────────────────────────────
fun Modifier.shimmerEffect(): Modifier = composed {
    val transition = rememberInfiniteTransition(label = "shimmer")
    val translateAnim by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1000f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "shimmer_translate"
    )
    background(
        Brush.linearGradient(
            colors = listOf(
                LocalAppColors.current.surface,
                LocalAppColors.current.surfaceHigh,
                LocalAppColors.current.surface
            ),
            start = Offset(translateAnim - 300f, 0f),
            end = Offset(translateAnim, 0f)
        )
    )
}

// ─── SHIMMER PLACEHOLDER ────────────────────────────────
@Composable
fun ShimmerBox(modifier: Modifier = Modifier, cornerRadius: Dp = AppRadius.sm) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(cornerRadius))
            .shimmerEffect()
    )
}

// ─── LOADING STATE ────────────────────────────────────────
@Composable
fun LoadingState(
    modifier: Modifier = Modifier,
    message: String = "جاري التحميل..."
) {
    Column(
        modifier = modifier.fillMaxWidth().padding(AppSpacing.xxl),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(AppSpacing.lg)
    ) {
        CircularProgressIndicator(
            color = BrandLight,
            modifier = Modifier.size(48.dp),
            strokeWidth = 3.dp
        )
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = LocalAppColors.current.onSurfaceMuted,
            fontWeight = FontWeight.Medium
        )
    }
}

// ─── LOADING OVERLAY ────────────────────────────────────
@Composable
fun LoadingOverlay(isVisible: Boolean) {
    if (isVisible) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.6f)),
            contentAlignment = Alignment.Center
        ) {
            CircularProgressIndicator(
                color = BrandLight,
                strokeWidth = 3.dp,
                modifier = Modifier.size(48.dp)
            )
        }
    }
}

// ─── EMPTY STATE ────────────────────────────────────────
@Composable
fun EmptyState(
    icon: ImageVector,
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
    action: (@Composable () -> Unit)? = null
) {
    Column(
        modifier = modifier.padding(AppSpacing.xxl),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(AppSpacing.lg)
    ) {
        Box(
            modifier = Modifier
                .size(80.dp)
                .background(
                    Brush.radialGradient(
                        listOf(BrandLight.copy(alpha = 0.2f), Color.Transparent)
                    ),
                    CircleShape
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = BrandLight.copy(alpha = 0.7f),
                modifier = Modifier.size(40.dp)
            )
        }
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = LocalAppColors.current.onBackground
        )
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = LocalAppColors.current.onSurfaceMuted,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            lineHeight = 20.sp
        )
        action?.invoke()
    }
}

// ─── SHIMMER PLACEHOLDER ─────────────────────────────────
@Composable
fun ShimmerPlaceholder(modifier: Modifier = Modifier, shape: RoundedCornerShape = RoundedCornerShape(AppRadius.sm)) {
    Box(modifier = modifier.clip(shape).shimmerEffect())
}

// ─── ANIMATED ICON CONTAINER ────────────────────────────
@Composable
fun AnimatedIconContainer(
    icon: ImageVector,
    modifier: Modifier = Modifier,
    outerSize: Dp = 120.dp,
    innerSize: Dp = 80.dp,
    outerColor: Color = BrandLight,
    innerColor: Color = LocalAppColors.current.surfaceVariant,
    iconColor: Color = LocalAppColors.current.onSurfaceMuted,
    iconSize: Dp = 40.dp
) {
    Box(
        modifier = modifier
            .size(outerSize)
            .background(
                Brush.radialGradient(
                    listOf(outerColor.copy(alpha = 0.2f), Color.Transparent)
                ),
                CircleShape
            ),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .size(innerSize)
                .background(innerColor, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconColor,
                modifier = Modifier.size(iconSize)
            )
        }
    }
}

// ─── PREMIUM LOCKED CARD ────────────────────────────────
@Composable
fun PremiumLockedCard(
    title: String,
    subtitle: String,
    actionLabel: String,
    onAction: () -> Unit,
    modifier: Modifier = Modifier
) {
    GsCard(
        modifier = modifier.fillMaxWidth(),
        containerColor = LocalAppColors.current.surface
    ) {
        Column(
            modifier = Modifier.padding(AppSpacing.xl),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(AppSpacing.lg)
        ) {
            Icon(
                imageVector = Icons.Default.Lock,
                contentDescription = null,
                tint = BrandLight.copy(alpha = 0.5f),
                modifier = Modifier.size(48.dp)
            )
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = LocalAppColors.current.onBackground
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = LocalAppColors.current.onSurfaceMuted,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center
            )
            PrimaryButton(text = actionLabel, onClick = onAction)
        }
    }
}

// ─── ERROR STATE ────────────────────────────────────────
@Composable
fun ErrorState(
    message: String,
    onRetry: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier.padding(AppSpacing.xxl),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(AppSpacing.lg)
    ) {
        Box(
            modifier = Modifier
                .size(72.dp)
                .background(Error.copy(alpha = 0.15f), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Default.Close,
                contentDescription = null,
                tint = Error,
                modifier = Modifier.size(36.dp)
            )
        }
        Text(
            text = "حدث خطأ ما",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = Color.White
        )
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            color = LocalAppColors.current.onSurfaceMuted,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center
        )
        if (onRetry != null) {
            PrimaryButton(text = "إعادة المحاولة", onClick = onRetry)
        }
    }
}
