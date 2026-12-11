package com.example.core.util
import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import androidx.core.content.ContextCompat
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
object GeoUtils {
    data class CommercialZone(val name: String, val region: String, val lat: Double, val lng: Double)
    val commercialZones: List<CommercialZone> = listOf(
        CommercialZone("عين الذئاب", "الدار البيضاء", 33.5904, -7.6183),
        CommercialZone("المعاريف", "الدار البيضاء", 33.5891, -7.6191),
        CommercialZone("الحي الحسني", "الدار البيضاء", 33.5725, -7.6369),
        CommercialZone("الدار البيضاء — المدينة", "الدار البيضاء", 33.5957, -7.6193),
        CommercialZone("أكدال", "الرباط", 33.9800, -6.8594),
        CommercialZone("حسان", "الرباط", 34.0193, -6.8365),
        CommercialZone("سلا — المدينة", "سلا", 34.0373, -6.8233),
        CommercialZone("تمارة", "تمارة", 33.9262, -6.9060),
        CommercialZone("جيليز", "مراكش", 31.6217, -7.9890),
        CommercialZone("مراكش — المدينة", "مراكش", 31.6322, -7.9899),
        CommercialZone("طنجة — المدينة", "طنجة", 35.7845, -5.8102),
        CommercialZone("طنجة — مالاباطا", "طنجة", 35.7713, -5.8200),
        CommercialZone("فاس — المدينة القديمة", "فاس", 34.0612, -4.9756),
        CommercialZone("فاس — أطلس", "فاس", 34.0394, -4.9981),
        CommercialZone("تاليوين", "أكادير", 30.4163, -9.5855),
        CommercialZone("أكادير — المدينة", "أكادير", 30.4048, -9.6062),
        CommercialZone("حي السلام", "وجدة", 34.6795, -1.9030),
        CommercialZone("مكناس — المدينة", "مكناس", 33.8950, -5.5505),
        CommercialZone("المحمدية", "المحمدية", 33.6835, -7.3923),
        CommercialZone("الجديدة", "الجديدة", 33.2318, -8.5019),
        CommercialZone("آسفي", "آسفي", 32.2940, -9.2330),
        CommercialZone("العيون", "العيون", 27.1537, -13.2033)
    )
    fun findZoneNear(lat: Double, lng: Double): CommercialZone? {
        val maxDistance = 0.30
        return commercialZones
            .map { zone ->
                // F-56: scale longitude degrees by cos(latitude) — a degree
                // of lng is far shorter than a degree of lat at Moroccan
                // latitudes' northern edge and the raw Euclidean distance
                // systematically skewed zone matching east/west.
                val dLat = zone.lat - lat
                val dLng = (zone.lng - lng) * kotlin.math.cos(Math.toRadians((zone.lat + lat) / 2.0))
                val dist = Math.sqrt(dLat * dLat + dLng * dLng)
                zone to dist
            }
            .filter { it.second <= maxDistance }
            .minByOrNull { it.second }
            ?.first
    }
    private val httpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .build()
    }
    // ~0.001° (≈100m) grid cache: location shares/picks repeat the same
    // coordinates across screens; uncached, each was a Nominatim HTTP call
    // (also their 1 req/s usage policy). Nulls are cached too (sentinel
    // key presence distinguishes "looked up, failed" from "not looked up").
    // F-56: entries expire after CACHE_TTL_MS instead of flush-all at 256,
    // which caused a thundering herd of repeat lookups after every clear.
    private data class GeocodeCacheEntry(val value: String?, val createdAtMs: Long)
    private val geocodeCache = java.util.concurrent.ConcurrentHashMap<String, GeocodeCacheEntry>()
    private const val GEOCACHE_TTL_MS = 24L * 60L * 60L * 1000L
    private fun geocodeKey(lat: Double, lng: Double): String =
        "${kotlin.math.round(lat * 1000.0).toLong()}:${kotlin.math.round(lng * 1000.0).toLong()}"
    suspend fun reverseGeocode(lat: Double, lng: Double): String? {
        val key = geocodeKey(lat, lng)
        val now = System.currentTimeMillis()
        geocodeCache[key]?.let { entry ->
            if (now - entry.createdAtMs < GEOCACHE_TTL_MS) return entry.value
        }
        val result = reverseGeocodeUncached(lat, lng)
        geocodeCache.entries.removeIf { now - it.value.createdAtMs >= GEOCACHE_TTL_MS }
        if (geocodeCache.size > 512) geocodeCache.clear()
        geocodeCache[key] = GeocodeCacheEntry(result, now)
        return result
    }
    private suspend fun reverseGeocodeUncached(lat: Double, lng: Double): String? = suspendCancellableCoroutine { cont ->
        fun resumeUnlessCancelled(value: String?) {
            if (cont.isActive) cont.resume(value)
        }
        try {
            val url = "https://nominatim.openstreetmap.org/reverse?format=jsonv2&lat=$lat&lon=$lng&accept-language=ar,fr&zoom=18"
            // F-56: identifiable UA with contact (Nominatim usage policy
            // requires a valid identifier, not a bare app/version string).
            val request = Request.Builder().url(url).header("User-Agent", "GhassanStoreApp/1.0 (support@ghassanstore.ma)").build()
            val call = httpClient.newCall(request)
            // Cancellation wiring: abandoning the coroutine cancels the HTTP
            // call instead of letting it run (and resume into a dead
            // continuation, which throws) up to the 8s timeout.
            cont.invokeOnCancellation { try { call.cancel() } catch (_: Exception) {} }
            call.enqueue(object : okhttp3.Callback {
                override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {
                    resumeUnlessCancelled(null)
                }
                override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                    response.use {
                        if (!response.isSuccessful) {
                            resumeUnlessCancelled(null)
                            return
                        }
                        try {
                            val body = response.body?.string() ?: ""
                            val json = JSONObject(body)
                            val displayName = json.optString("display_name", "")
                            val address = json.optJSONObject("address")
                            val city = address?.optString("city")
                                ?: address?.optString("town")
                                ?: address?.optString("village")
                                ?: address?.optString("county")
                            val street = address?.optString("road") ?: address?.optString("pedestrian")
                                ?: address?.optString("neighbourhood")
                            val result = buildList {
                                if (!street.isNullOrBlank()) add(street)
                                if (!city.isNullOrBlank()) add(city)
                                if (!displayName.isNullOrBlank()) add(displayName)
                            }.distinct().joinToString("، ")
                            resumeUnlessCancelled(result.ifBlank { null })
                        } catch (e: Exception) {
                            resumeUnlessCancelled(null)
                        }
                    }
                }
            })
        } catch (e: Exception) {
            resumeUnlessCancelled(null)
        }
    }
    fun hasLocationPermission(context: Context): Boolean {
        val fine = ContextCompat.checkSelfPermission(
            context, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(
            context, Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        return fine || coarse
    }
    suspend fun getCurrentLocation(context: Context): Location? {
        if (!hasLocationPermission(context)) return null
        // F-56: lastLocation alone is null/stale on fresh devices and cold
        // starts. Fall back to a fresh balanced-power fix, bounded by a
        // timeout so callers never hang on a silent provider.
        return withTimeoutOrNull(4_000L) {
            val client: FusedLocationProviderClient =
                LocationServices.getFusedLocationProviderClient(context)
            val last: Location? = try {
                suspendCancellableCoroutine { cont ->
                    fun resumeUnlessCancelled(value: Location?) {
                        if (cont.isActive) cont.resume(value)
                    }
                    try {
                        client.lastLocation
                            .addOnSuccessListener { location: Location? -> resumeUnlessCancelled(location) }
                            .addOnFailureListener { resumeUnlessCancelled(null) }
                    } catch (_: Exception) {
                        resumeUnlessCancelled(null)
                    }
                }
            } catch (_: Exception) {
                null
            }
            if (last != null) return@withTimeoutOrNull last
            val tokenSource = CancellationTokenSource()
            try {
                suspendCancellableCoroutine { cont ->
                    fun resumeUnlessCancelled(value: Location?) {
                        if (cont.isActive) cont.resume(value)
                    }
                    cont.invokeOnCancellation {
                        try { tokenSource.cancel() } catch (_: Exception) {}
                    }
                    try {
                        client.getCurrentLocation(
                            Priority.PRIORITY_BALANCED_POWER_ACCURACY,
                            tokenSource.token
                        )
                            .addOnSuccessListener { location: Location? -> resumeUnlessCancelled(location) }
                            .addOnFailureListener { resumeUnlessCancelled(null) }
                    } catch (_: Exception) {
                        resumeUnlessCancelled(null)
                    }
                }
            } catch (_: Exception) {
                null
            }
        }
    }
    fun formatCoordinates(lat: Double, lng: Double): String =
        // F-56: fixed locale so digits/separators are stable in share text.
        String.format(Locale.US, "%.5f, %.5f", lat, lng)
}
