package com.example.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.pow

/** A geographic point for [LightMapView] (replaces osmdroid's GeoPoint). */
data class LatLng(val latitude: Double, val longitude: Double)

/**
 * Dependency-free illustrated map used for chat/product location display and
 * picking. This replaces the osmdroid MapView: that library fetched tiles
 * from tile.openstreetmap.org, which answered 403 "Access blocked" for this
 * app (tile-usage policy), so location bubbles rendered the 403 HTML page
 * as a tile image. It also pulled a whole map SDK (tile cache, filesystem
 * config, lifecycle plumbing) into the APK for three simple surfaces.
 *
 * Instead this draws a deterministic street grid that pans with the center
 * (world-space grid, so moving the center moves the streets like a real
 * map), projects markers/my-location with a simple equirectangular
 * projection, and reports taps back as coordinates. No network, no tiles,
 * no cache: it cannot be blocked and works offline. For turn-by-turn
 * navigation users tap through to their external maps app from the
 * surrounding UI (address text / product actions), as before.
 */
@Composable
fun LightMapView(
    center: LatLng,
    markers: List<LatLng> = emptyList(),
    onTap: ((LatLng) -> Unit)? = null,
    enabled: Boolean = true,
    myLocation: LatLng? = null,
    zoom: Double = 15.0,
    recenterKey: Any? = null,
    modifier: Modifier = Modifier
) {
    val scheme = MaterialTheme.colorScheme
    // Hoisted palette: derived colors are remembered per scheme instead of
    // being recomputed on every recomposition.
    val (bg, blockColor, roadMinor, roadMajor) = remember(scheme) {
        listOf(
            scheme.surfaceVariant,
            scheme.surface.copy(alpha = 0.6f),
            scheme.outline.copy(alpha = 0.35f),
            scheme.outline.copy(alpha = 0.7f)
        )
    }
    val updatedOnTap by rememberUpdatedState(onTap)
    val updatedCenter by rememberUpdatedState(center)
    val updatedZoom by rememberUpdatedState(zoom)
    val interactive = enabled && onTap != null
    val seed = remember(recenterKey) { recenterKey?.hashCode() ?: 0 }
    Box(
        // Gesture key is `interactive` ONLY: center/zoom changes no longer
        // restart the gesture detector (they are read via updated states).
        modifier = modifier.pointerInput(interactive) {
            if (interactive) {
                detectTapGestures { offset ->
                    val c = updatedCenter
                    val pxPerDeg = 256.0 * 2.0.pow(updatedZoom) / 360.0
                    val cosLat = cos(Math.toRadians(c.latitude)).coerceAtLeast(0.2)
                    val lat = c.latitude - (offset.y - size.height / 2f) / pxPerDeg
                    val lng = c.longitude + (offset.x - size.width / 2f) / (pxPerDeg * cosLat)
                    updatedOnTap?.invoke(LatLng(lat, lng))
                }
            }
        }
    ) {
        Canvas(Modifier.matchParentSize()) {
            val pxPerDeg = 256.0 * 2.0.pow(zoom) / 360.0
            val cosLat = cos(Math.toRadians(center.latitude)).coerceAtLeast(0.2)
            val cx = size.width / 2f
            val cy = size.height / 2f
            drawRect(bg)
            val spacing = 56.dp.toPx()
            val inset = 3.dp.toPx()
            // World-space grid origin: streets stay glued to the earth while
            // the center moves, exactly like a tiled map.
            val worldX = center.longitude * pxPerDeg * cosLat
            val worldY = -center.latitude * pxPerDeg
            fun mod(v: Double, m: Double): Double {
                var r = v % m
                if (r < 0) r += m
                return r
            }
            val offX = mod(-worldX, spacing.toDouble()).toFloat()
            val offY = mod(-worldY, spacing.toDouble()).toFloat()
            val baseCol = floor(worldX / spacing).toInt()
            val baseRow = floor(worldY / spacing).toInt()
            val cols = (size.width / spacing).toInt() + 2
            val rows = (size.height / spacing).toInt() + 2
            for (i in -1 until cols) {
                for (j in -1 until rows) {
                    val h = (baseCol + i) * 73856093 xor (baseRow + j) * 19349663 xor seed
                    if (h % 3 == 0) {
                        drawRect(
                            blockColor,
                            Offset(offX + i * spacing + inset, offY + j * spacing + inset),
                            Size(spacing - inset * 2, spacing - inset * 2)
                        )
                    }
                }
            }
            var col = -1
            var x = offX - spacing
            while (x <= size.width + spacing) {
                val major = (baseCol + col) % 4 == 0
                drawLine(
                    if (major) roadMajor else roadMinor,
                    Offset(x, 0f), Offset(x, size.height),
                    strokeWidth = if (major) 3.dp.toPx() else 1.dp.toPx()
                )
                x += spacing
                col++
            }
            var row = -1
            var y = offY - spacing
            while (y <= size.height + spacing) {
                val major = (baseRow + row) % 4 == 0
                drawLine(
                    if (major) roadMajor else roadMinor,
                    Offset(0f, y), Offset(size.width, y),
                    strokeWidth = if (major) 3.dp.toPx() else 1.dp.toPx()
                )
                y += spacing
                row++
            }
            fun project(p: LatLng): Offset = Offset(
                cx + ((p.longitude - center.longitude) * pxPerDeg * cosLat).toFloat(),
                cy - ((p.latitude - center.latitude) * pxPerDeg).toFloat()
            )
            if (interactive) {
                val arm = 10.dp.toPx()
                drawLine(
                    scheme.onSurfaceVariant.copy(alpha = 0.55f),
                    Offset(cx - arm, cy), Offset(cx + arm, cy), strokeWidth = 1.5.dp.toPx()
                )
                drawLine(
                    scheme.onSurfaceVariant.copy(alpha = 0.55f),
                    Offset(cx, cy - arm), Offset(cx, cy + arm), strokeWidth = 1.5.dp.toPx()
                )
            }
            markers.forEach { drawPin(project(it)) }
            myLocation?.let { drawMyLocation(project(it)) }
        }
    }
}

private fun DrawScope.drawPin(at: Offset) {
    val purple = Color(0xFF7C3AED)
    // ground shadow
    drawOval(
        color = Color.Black.copy(alpha = 0.18f),
        topLeft = Offset(at.x - 8.dp.toPx(), at.y - 1.dp.toPx()),
        size = Size(16.dp.toPx(), 4.dp.toPx())
    )
    val headCy = at.y - 18.dp.toPx()
    val headR = 9.dp.toPx()
    val tip = Path().apply {
        moveTo(at.x - 7.dp.toPx(), headCy + 5.dp.toPx())
        lineTo(at.x + 7.dp.toPx(), headCy + 5.dp.toPx())
        lineTo(at.x, at.y)
        close()
    }
    drawPath(tip, purple)
    drawCircle(purple, radius = headR, center = Offset(at.x, headCy))
    drawCircle(Color.White, radius = 3.5.dp.toPx(), center = Offset(at.x, headCy))
}

private fun DrawScope.drawMyLocation(at: Offset) {
    val blue = Color(0xFF2196F3)
    drawCircle(blue.copy(alpha = 0.18f), radius = 14.dp.toPx(), center = at)
    drawCircle(blue, radius = 6.dp.toPx(), center = at)
    drawCircle(
        Color.White, radius = 6.dp.toPx(), center = at,
        style = Stroke(width = 2.dp.toPx())
    )
}
