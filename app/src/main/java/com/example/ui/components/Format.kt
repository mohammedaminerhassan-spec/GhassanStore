package com.example.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import coil3.request.ImageRequest
import coil3.request.crossfade
import java.util.Locale

/**
 * Single price format for the whole app (was raw Double, %.2f and toInt()
 * truncation in different screens). Trailing zeros are trimmed
 * ("10.00" -> "10", "10.50" -> "10.5") so card prices stop wasting width;
 * pure function, safe for all existing call sites.
 */
fun formatPrice(price: Double, currency: String): String {
    val cur = currency.ifBlank { "MAD" }
    val label = if (cur.uppercase() == "MAD") "د.م." else cur
    val amount = String.format(Locale.US, "%.2f", price)
        .trimEnd('0')
        .trimEnd('.')
        .ifEmpty { "0" }
    return "$amount $label"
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

/**
 * Non-square variant for posters/covers (full-screen reel poster, merchant
 * cover): decodes at [widthPx]×[heightPx] instead of the square thumb crop
 * (which upscales bars of a portrait image). Remembered per (url, w, h).
 */
@Composable
fun rememberPosterRequest(url: String?, widthPx: Int, heightPx: Int): ImageRequest {
    val context = LocalContext.current
    return remember(url, widthPx, heightPx) {
        ImageRequest.Builder(context)
            .data(url)
            .crossfade(true)
            .size(widthPx, heightPx)
            .build()
    }
}
