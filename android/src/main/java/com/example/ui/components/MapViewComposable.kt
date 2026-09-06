package com.example.ui.components

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import org.osmdroid.config.Configuration
import org.osmdroid.events.MapEventsReceiver
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.MapEventsOverlay
import org.osmdroid.views.overlay.Marker

/** Purple location pin drawable for the map. */
fun buildPinIcon(context: Context): android.graphics.drawable.Drawable {
    val size = context.resources.displayMetrics.density * 42f
    val bitmap = android.graphics.Bitmap.createBitmap(size.toInt(), size.toInt(), android.graphics.Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF7C3AED.toInt() // BrandLight purple
        style = Paint.Style.FILL
    }
    val cx = size / 2f
    canvas.drawCircle(cx, size * 0.32f, size * 0.22f, paint)
    canvas.drawPath(android.graphics.Path().apply {
        moveTo(cx - size * 0.17f, size * 0.42f)
        lineTo(cx, size * 0.92f)
        lineTo(cx + size * 0.17f, size * 0.42f)
        close()
    }, paint)
    val white = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        style = Paint.Style.FILL
    }
    canvas.drawCircle(cx, size * 0.32f, size * 0.09f, white)
    return android.graphics.drawable.BitmapDrawable(context.resources, bitmap)
}

/**
 * Ready-to-use OSM map (no API key required).
 * @param center initial map center geolocation
 * @param markers list of pins to show
 * @param onTap optional callback when the user taps the map (returns geo point)
 * @param enabled if false the map is display-only (no gestures, no taps)
 */
@Composable
fun OsmMapView(
    center: GeoPoint,
    markers: List<GeoPoint> = emptyList(),
    onTap: ((GeoPoint) -> Unit)? = null,
    enabled: Boolean = true
) {
    val context = LocalContext.current
    val updatedOnTap by rememberUpdatedState(onTap)

    val lifecycleOwner = LocalLifecycleOwner.current

    val mapView = remember(context) {
        // OSM config must have userAgent, else tiles return 403 and map stays blank (kharita ma katbanch)
        Configuration.getInstance().userAgentValue = context.packageName
        Configuration.getInstance().load(context, android.preference.PreferenceManager.getDefaultSharedPreferences(context))
        Configuration.getInstance().osmdroidBasePath = java.io.File(context.filesDir, "osmdroid")
        Configuration.getInstance().osmdroidTileCache = java.io.File(context.filesDir, "osmdroid/tiles")
        try { Configuration.getInstance().osmdroidBasePath.mkdirs(); Configuration.getInstance().osmdroidTileCache.mkdirs() } catch(_:Exception){}
        // Cap the tile cache so the map never eats the whole disk.
        Configuration.getInstance().tileFileSystemCacheMaxBytes = 64L * 1024 * 1024
        Configuration.getInstance().tileFileSystemCacheTrimBytes = 32L * 1024 * 1024
        Configuration.getInstance().isDebugMapView = false
        MapView(context).apply {
            setTileSource(TileSourceFactory.MAPNIK)
            controller.setZoom(15.0)
            // Zoom limits + lower-DPI tiles save memory on high-res screens.
            setMinZoomLevel(3.0)
            setMaxZoomLevel(19.0)
            setTilesScaledToDpi(true)
            isEnabled = enabled
            setMultiTouchControls(true)
            isTilesScaledToDpi = true
            setUseDataConnection(true)
        }
    }

    // Senior fix: lifecycle-aware — prevents tile loader thread leaks on config change
    DisposableEffect(lifecycleOwner, mapView) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    try { mapView.onResume() } catch (_: Exception) {}
                }
                Lifecycle.Event.ON_PAUSE -> {
                    try { mapView.onPause() } catch (_: Exception) {}
                }
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        // Ensure map is resumed if lifecycle already resumed
        if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            try { mapView.onResume() } catch (_: Exception) {}
        }
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            try { mapView.onPause() } catch (_: Exception) {}
            try { mapView.onDetach() } catch (_: Exception) {}
        }
    }

    AndroidView(
        factory = { mapView },
        update = { view ->
            val mv = view as? MapView ?: return@AndroidView
            mv.controller.setCenter(center)
            mv.overlays.clear()
            if (enabled && onTap != null) {
                mv.overlays.add(MapEventsOverlay(object : MapEventsReceiver {
                    override fun singleTapConfirmedHelper(p: GeoPoint): Boolean {
                        updatedOnTap?.invoke(p)
                        return true
                    }

                    override fun longPressHelper(p: GeoPoint): Boolean = false
                }))
            }
            markers.forEach { gp ->
                mv.overlays.add(Marker(mv).apply {
                    position = gp
                    setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
                    icon = buildPinIcon(mv.context)
                })
            }
            mv.invalidate()
        },
        modifier = Modifier
    )
}