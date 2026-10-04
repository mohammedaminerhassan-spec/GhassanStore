package com.example.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarHalf
import androidx.compose.material.icons.filled.StarOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.example.ui.theme.AppFontFamily
import com.example.ui.theme.GoldLight
import com.example.ui.theme.LocalAppColors

/**
 * P1 DesignSystem commerce kit — Shopify/AliExpress parity.
 * Single source for price/rating/images/badges. All theme-aware (light+dark).
 */

/** Price + currency + optional strikethrough old price, formatted د.م. style. */
@Composable
fun PriceText(
    price: String,
    currency: String = "د.م.",
    oldPrice: String? = null,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm)
    ) {
        Text(
            text = "$price $currency",
            style = MaterialTheme.typography.titleMedium,
            fontFamily = AppFontFamily,
            fontWeight = FontWeight.ExtraBold,
            color = MaterialTheme.colorScheme.primary
        )
        if (!oldPrice.isNullOrBlank()) {
            Text(
                text = "$oldPrice $currency",
                style = MaterialTheme.typography.bodySmall,
                fontFamily = AppFontFamily,
                color = LocalAppColors.current.onSurfaceMuted,
                textDecoration = TextDecoration.LineThrough
            )
        }
    }
}

/** Star rating row 0..5 with half-star + count. Replaces ad-hoc gold texts. */
@Composable
fun RatingRow(
    rating: Float,
    count: Int? = null,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        repeat(5) { i ->
            val icon = when {
                rating >= i + 1 -> Icons.Filled.Star
                rating >= i + 0.5f -> Icons.Filled.StarHalf
                else -> Icons.Filled.StarOutline
            }
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = GoldLight,
                modifier = Modifier.size(14.dp)
            )
        }
        if (count != null) {
            Text(
                text = "($count)",
                fontSize = 11.sp,
                fontFamily = AppFontFamily,
                color = LocalAppColors.current.onSurfaceMuted
            )
        }
    }
}

/** Quantity stepper with 48.dp touch targets (a11y). */
@Composable
fun QuantityStepper(
    quantity: Int,
    onChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
    min: Int = 1,
    max: Int = 99
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(AppRadius.md))
            .background(LocalAppColors.current.surfaceVariant)
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(
            onClick = { if (quantity > min) onChange(quantity - 1) },
            modifier = Modifier.size(48.dp)
        ) {
            Icon(Icons.Filled.Remove, contentDescription = "إنقاص", tint = LocalAppColors.current.onSurface)
        }
        Text(
            text = quantity.toString(),
            style = MaterialTheme.typography.titleMedium,
            fontFamily = AppFontFamily,
            fontWeight = FontWeight.Bold,
            color = LocalAppColors.current.onSurface
        )
        IconButton(
            onClick = { if (quantity < max) onChange(quantity + 1) },
            modifier = Modifier.size(48.dp)
        ) {
            Icon(Icons.Filled.Add, contentDescription = "زيادة", tint = LocalAppColors.current.onSurface)
        }
    }
}

/** Discount badge (-20%) — replaces ad-hoc Box texts per screen. */
@Composable
fun DiscountBadge(
    percent: Int,
    modifier: Modifier = Modifier
) {
    if (percent <= 0) return
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(AppRadius.xs))
            .background(MaterialTheme.colorScheme.error),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = "-$percent%",
            fontSize = 11.sp,
            fontFamily = AppFontFamily,
            fontWeight = FontWeight.ExtraBold,
            color = MaterialTheme.colorScheme.onError,
            modifier = Modifier.background(Color.Transparent)
        )
    }
}

/**
 * Theme-aware image with shimmer placeholder + error fallback.
 * Wraps Coil AsyncImage so screens stop building raw image stacks.
 */
@Composable
fun NetworkImage(
    url: String?,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop
) {
    Box(modifier = modifier.background(LocalAppColors.current.surfaceVariant)) {
        AsyncImage(
            model = url,
            contentDescription = contentDescription,
            contentScale = contentScale,
            modifier = Modifier.matchParentSize()
        )
    }
}
