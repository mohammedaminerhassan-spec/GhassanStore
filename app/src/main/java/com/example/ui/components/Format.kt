package com.example.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import coil3.request.ImageRequest
import coil3.request.crossfade
import java.util.Locale

/** Single price format for the whole app (was raw Double, %.2f and toInt() truncation in different screens). */
fun formatPrice(price: Double, currency: String): String {
    val cur = currency.ifBlank { "MAD" }
    val label = if (cur.uppercase() == "MAD") "د.م." else cur
    return "${String.format(Locale.US, "%.2f", price)} $label"
}

/**
 * Bounded Coil request for list thumbnails: decodes at most [sizePx]×[sizePx]
 * instead of the source's original dimensions. Remembered per (url, size)
 * so recompositions don't rebuild the request.
 */
@Composable
fun rememberThumbRequest(url: String?, sizePx: Int): ImageRequest {
    val context = LocalContext.current
    return remember(url, sizePx) {
        ImageRequest.Builder(context)
            .data(url)
            .crossfade(true)
            .size(sizePx, sizePx)
            .build()
    }
}
