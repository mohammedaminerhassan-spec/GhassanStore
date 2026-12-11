package com.example.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.example.data.database.ProductEntity
import com.example.data.database.ReelEntity
import com.example.ui.theme.GoldLight
import com.example.ui.theme.LocalAppColors

/**
 * Shared profile-grid components (previously copy-pasted, diverged, in
 * ProfileScreen and MerchantProfileScreen).
 *
 * Thumbnail rule (C5): a blank reel thumbnail shows the placeholder icon.
 * NEVER fall back to `videoUri` — Coil would download/decode an mp4 as an
 * image.
 */
@Composable
fun ProductProfileThumbnail(
    product: ProductEntity,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val displayImage = remember(product.logoUri, product.imagesUris) {
        val raw = when {
            product.logoUri.isNotBlank() && product.logoUri != "placeholder" &&
                product.logoUri != "logo_store" && product.logoUri != "default_logo" -> product.logoUri
            product.imagesUris.isNotBlank() ->
                product.imagesUris.split(",").firstOrNull()?.trim()?.takeIf { it.isNotBlank() } ?: ""
            else -> ""
        }
        if (raw.isBlank()) "" else com.example.core.util.MediaUtils.resolveMediaUrl(raw)
    }
    Box(
        modifier = modifier
            .aspectRatio(1f)
            .clip(RoundedCornerShape(14.dp))
            .background(LocalAppColors.current.surfaceVariant)
            .clickable { onClick() }
    ) {
        if (displayImage.isBlank()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Brush.linearGradient(listOf(Color(0xFF1E293B), Color(0xFF334155)))),
                contentAlignment = Alignment.Center
            ) {
                Text(product.title.take(1).uppercase(), color = Color.White, fontWeight = FontWeight.Black, fontSize = 24.sp)
            }
        } else {
            AsyncImage(
                model = rememberThumbRequest(displayImage, 480),
                contentDescription = product.title,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop
            )
        }
        Box(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(6.dp)
                .background(Color.Black.copy(alpha = 0.65f), RoundedCornerShape(7.dp))
                .padding(horizontal = 6.dp, vertical = 3.dp)
        ) {
            Text(
                text = remember(product.price, product.currency) { formatPrice(product.price, product.currency) },
                color = GoldLight, fontSize = 10.sp, fontWeight = FontWeight.Bold
            )
        }
    }
}

@Composable
fun ReelProfileThumbnail(
    reel: ReelEntity,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    showLike: Boolean = false,
    isLiked: Boolean = false,
    onToggleLike: (() -> Unit)? = null,
    square: Boolean = false,
) {
    val thumbUrl = remember(reel.thumbnailUri) {
        reel.thumbnailUri.takeIf { it.isNotBlank() }
            ?.let { com.example.core.util.MediaUtils.resolveMediaUrl(it) }
            .orEmpty()
    }
    Box(
        modifier = modifier
            .aspectRatio(if (square) 1f else 9f / 16f)
            .clip(RoundedCornerShape(AppRadius.sm))
            .background(LocalAppColors.current.surfaceVariant)
            .clickable { onClick() }
    ) {
        if (thumbUrl.isNotBlank()) {
            AsyncImage(
                model = rememberThumbRequest(thumbUrl, 480),
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop
            )
        } else {
            Box(
                modifier = Modifier.fillMaxSize().background(Color(0xFF1E293B)),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Default.PlayCircle, contentDescription = null, tint = Color.White.copy(alpha = 0.5f), modifier = Modifier.size(32.dp))
            }
        }
        Box(modifier = Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.55f)))))
        Column(modifier = Modifier.align(Alignment.BottomStart).padding(7.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                Icon(Icons.Default.Visibility, null, tint = Color.White, modifier = Modifier.size(11.dp))
                Text("${reel.viewsCount}", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
            }
        }
        if (showLike && onToggleLike != null) {
            IconButton(onClick = onToggleLike, modifier = Modifier.align(Alignment.TopEnd).size(48.dp)) {
                Icon(
                    if (isLiked) Icons.Filled.Favorite else Icons.Default.FavoriteBorder,
                    "Like", tint = if (isLiked) Color.Red else Color.White
                )
            }
        }
    }
}

@Composable
fun EmptyTabPlaceholder(
    text: String,
    icon: ImageVector,
    actionText: String? = null,
    onAction: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            modifier = Modifier
                .size(84.dp)
                .background(com.example.ui.theme.BrandLight.copy(alpha = 0.10f), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, null, tint = com.example.ui.theme.BrandLight, modifier = Modifier.size(38.dp))
        }
        Spacer(Modifier.height(12.dp))
        Text(text, color = LocalAppColors.current.onSurfaceMuted, fontSize = 14.sp, fontWeight = FontWeight.Medium)
        if (actionText != null && onAction != null) {
            Spacer(Modifier.height(16.dp))
            Button(
                onClick = onAction,
                shape = RoundedCornerShape(AppRadius.md),
                colors = ButtonDefaults.buttonColors(containerColor = com.example.ui.theme.Brand),
                modifier = Modifier.height(48.dp)
            ) {
                Text(actionText, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
fun SkeletonProfileScreen(modifier: Modifier = Modifier) {
    ShimmerEffectHost {
    Column(
        modifier = modifier.fillMaxSize().background(LocalAppColors.current.background).padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        ShimmerPlaceholder(modifier = Modifier.fillMaxWidth().height(110.dp).clip(RoundedCornerShape(12.dp)))
        ShimmerPlaceholder(modifier = Modifier.size(80.dp).clip(CircleShape), shape = RoundedCornerShape(40.dp))
        ShimmerPlaceholder(modifier = Modifier.size(width = 150.dp, height = 20.dp), shape = RoundedCornerShape(4.dp))
        ShimmerPlaceholder(modifier = Modifier.size(width = 240.dp, height = 14.dp), shape = RoundedCornerShape(4.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
            ShimmerPlaceholder(modifier = Modifier.weight(1f).height(40.dp), shape = RoundedCornerShape(8.dp))
            ShimmerPlaceholder(modifier = Modifier.weight(1f).height(40.dp), shape = RoundedCornerShape(8.dp))
        }
        Row(horizontalArrangement = Arrangement.SpaceAround, modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
            repeat(3) { ShimmerPlaceholder(modifier = Modifier.size(width = 60.dp, height = 30.dp), shape = RoundedCornerShape(4.dp)) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            repeat(3) { ShimmerPlaceholder(modifier = Modifier.weight(1f).height(100.dp), shape = RoundedCornerShape(8.dp)) }
        }
    }
    }
}
