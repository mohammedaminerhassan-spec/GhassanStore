package com.ghassanstore.app.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import coil3.request.ImageRequest
import coil3.request.crossfade
import java.util.Locale
fun formatPrice(price: Double, currency: String): String {
    val cur = currency.ifBlank { "MAD" }
    val label = if (cur.uppercase() == "MAD") "د.م." else cur
    val amount = String.format(Locale.US, "%.2f", price)
        .trimEnd('0')
        .trimEnd('.')
        .ifEmpty { "0" }
    return "$amount $label"
}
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
