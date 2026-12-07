package com.example.ui.components
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LocalLifecycleOwner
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

/**
 * User-Agent used for every OpenStreetMap tile request.
 *
 * The OSM tile usage policy requires an identifying User-Agent: the
 * application name and a contact address. The previous value was only the
 * package name, which the tile server answered with
 * "403 Access blocked - App is not following the tile usage policy of
 * OpenStreetMap's volunteer-run servers".
 */
private const val OSM_USER_AGENT = "Ghassanstore/1.0 (Android; contact: support@ghassanstore.ma)"

private val osmdroidLock = Any()
private var osmdroidConfigured = false

// osmdroid's Configuration.load() reads SharedPreferences from disk and
// mkdirs() touches the filesystem. Doing that inside composition blocked the
// main thread on every first map; it now runs once, on IO.
private fun configureOsmdroidOnce(context: Context) {
    synchronized(osmdroidLock) {
        if (osmdroidConfigured) return
        val cfg = Configuration.getInstance()
        // The User-Agent must be set BEFORE load(): load() restores the
        // persisted value and overwrites whatever was assigned first.
        cfg.userAgentValue = OSM_USER_AGENT
        cfg.load(context, context.getSharedPreferences("osmdroid", Context.MODE_PRIVATE))
        cfg.userAgentValue = OSM_USER_AGENT
        cfg.osmdroidBasePath = java.io.File(context.filesDir, "osmdroid")
        cfg.osmdroidTileCache = java.io.File(context.filesDir, "osmdroid/tiles")
        try {
            cfg.osmdroidBasePath.mkdirs()
            cfg.osmdroidTileCache.mkdirs()
        } catch (_: Exception) { }
        cfg.tileFileSystemCacheMaxBytes = 64L * 1024 * 1024
        cfg.tileFileSystemCacheTrimBytes = 32L * 1024 * 1024
        cfg.isDebugMapView = false
        osmdroidConfigured = true
    }
}

fun buildPinIcon(context: Context): android.graphics.drawable.Drawable {
    val size = context.resources.displayMetrics.density * 42f
    val bitmap = android.graphics.Bitmap.createBitmap(size.toInt(), size.toInt(), android.graphics.Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF7C3AED.toInt()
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
fun buildMyLocationDot(context: Context): android.graphics.drawable.Drawable {
    val size = context.resources.displayMetrics.density * 18f
    val bitmap = android.graphics.Bitmap.createBitmap(size.toInt(), size.toInt(), android.graphics.Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val cx = size / 2f
    val halo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x332196F3
        style = Paint.Style.FILL
    }
    canvas.drawCircle(cx, cx, size * 0.5f, halo)
    val core = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF2196F3.toInt()
        style = Paint.Style.FILL
    }
    canvas.drawCircle(cx, cx, size * 0.22f, core)
    val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        style = Paint.Style.STROKE
        strokeWidth = size * 0.07f
    }
    canvas.drawCircle(cx, cx, size * 0.22f, ring)
    return android.graphics.drawable.BitmapDrawable(context.resources, bitmap)
}
@Composable
fun OsmMapView(
    center: GeoPoint,
    markers: List<GeoPoint> = emptyList(),
    onTap: ((GeoPoint) -> Unit)? = null,
    enabled: Boolean = true,
    myLocation: GeoPoint? = null,
    zoom: Double = 15.0,
    onMapReady: ((MapView) -> Unit)? = null,
    recenterKey: Any? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val appContext = remember(context) { context.applicationContext }
    val updatedOnTap by rememberUpdatedState(onTap)
    val updatedOnReady by rememberUpdatedState(onMapReady)
    val lifecycleOwner = LocalLifecycleOwner.current
    var osmdroidReady by remember(appContext) { mutableStateOf(false) }
    LaunchedEffect(appContext) {
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            configureOsmdroidOnce(appContext)
        }
        osmdroidReady = true
    }
    if (!osmdroidReady) {
        Box(modifier)
        return
    }
    val mapView = remember(appContext) {
        MapView(appContext).apply {
            setTileSource(TileSourceFactory.MAPNIK)
            controller.setZoom(15.0)
            setMinZoomLevel(3.0)
            setMaxZoomLevel(19.0)
            setTilesScaledToDpi(true)
            isEnabled = enabled
            setMultiTouchControls(true)
            isTilesScaledToDpi = true
            setUseDataConnection(true)
            // The attribution the tile policy requires. Without it the map
            // is not a valid OSM client.
            overlays.add(org.osmdroid.views.overlay.CopyrightOverlay(appContext))
        }
    }
    val pinIcon = remember(appContext) { buildPinIcon(appContext) }
    val myLocationIcon = remember(appContext) { buildMyLocationDot(appContext) }
    var centered by remember(mapView, recenterKey) { mutableStateOf(false) }
    DisposableEffect(lifecycleOwner, mapView) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> mapView.onResume()
                Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            mapView.onPause()
            mapView.overlays.clear()
            // The tile source is NOT set to null here: a pending osmdroid
            // draw pass would dereference it and throw a NullPointerException
            // on the osmdroid worker thread. onDetach() releases everything.
            mapView.onDetach()
        }
    }
    AndroidView(
        factory = { mapView },
        update = { view ->
            val mv = view as? MapView ?: return@AndroidView
            if (mv.overlays.size <= 1) updatedOnReady?.invoke(mv)
            mv.setMultiTouchControls(true)
            if (!centered) {
                mv.controller.setZoom(zoom)
                mv.controller.setCenter(center)
                centered = true
            }
            mv.overlays.removeAll { it is org.osmdroid.views.overlay.Marker || it is MapEventsOverlay }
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
                    icon = pinIcon
                    setInfoWindow(null)
                })
            }
            myLocation?.let { gp ->
                mv.overlays.add(Marker(mv).apply {
                    position = gp
                    setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                    icon = myLocationIcon
                    setInfoWindow(null)
                })
            }
            mv.invalidate()
        },
        onRelease = { mv ->
            // The map view is torn down exactly once, in the DisposableEffect
            // above. Detaching it a second time here made osmdroid crash on
            // the worker thread when the sheet was dismissed.
            runCatching { mv.onPause() }
        },
        modifier = modifier
    )
}
