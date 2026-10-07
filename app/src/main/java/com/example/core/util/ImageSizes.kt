package com.example.core.util

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.request.ImageRequest
import coil3.size.Size

object ImageSizes {
    const val AVATAR = 256
    const val ROW_THUMB = 192
    const val GRID = 480
    const val DETAIL = 800

    fun avatar(req: ImageRequest.Builder): ImageRequest.Builder = req.size(AVATAR, AVATAR)
    fun rowThumb(req: ImageRequest.Builder): ImageRequest.Builder = req.size(ROW_THUMB, ROW_THUMB)
    fun grid(req: ImageRequest.Builder): ImageRequest.Builder = req.size(GRID, GRID)
    fun detail(req: ImageRequest.Builder): ImageRequest.Builder = req.size(DETAIL, DETAIL)
}

@Composable
fun Dp.toPxCapped(): Int {
    val px = with(LocalDensity.current) { this@toPxCapped.toPx() }.toInt()
    return px.coerceIn(64, 1080)
}

fun dpToPxSize(dp: Dp, densityDpi: Int): Int {
    val px = (dp.value * densityDpi / 160f).toInt()
    return px.coerceIn(64, 800)
}
