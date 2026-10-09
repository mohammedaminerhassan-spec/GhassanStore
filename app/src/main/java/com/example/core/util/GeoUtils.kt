package com.example.core.util

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import androidx.core.content.ContextCompat
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationServices
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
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
                val dist = Math.sqrt(
                    (zone.lat - lat) * (zone.lat - lat) + (zone.lng - lng) * (zone.lng - lng)
                )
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

    suspend fun reverseGeocode(lat: Double, lng: Double): String? = suspendCancellableCoroutine { cont ->
        try {
            val url = "https://nominatim.openstreetmap.org/reverse?format=jsonv2&lat=$lat&lon=$lng&accept-language=ar,fr&zoom=18"
            val request = Request.Builder().url(url).header("User-Agent", "GhassanStoreApp/1.0").build()
            httpClient.newCall(request).enqueue(object : okhttp3.Callback {
                override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {
                    cont.resume(null)
                }

                override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                    response.use {
                        if (!response.isSuccessful) {
                            cont.resume(null)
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
                            cont.resume(result.ifBlank { null })
                        } catch (e: Exception) {
                            cont.resume(null)
                        }
                    }
                }
            })
        } catch (e: Exception) {
            cont.resume(null)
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
        return suspendCancellableCoroutine { cont ->
            try {
                val client: FusedLocationProviderClient =
                    LocationServices.getFusedLocationProviderClient(context)
                client.lastLocation
                    .addOnSuccessListener { location: Location? -> cont.resume(location) }
                    .addOnFailureListener { cont.resume(null) }
            } catch (_: SecurityException) {
                cont.resume(null)
            } catch (_: Exception) {
                cont.resume(null)
            }
        }
    }

    fun formatCoordinates(lat: Double, lng: Double): String =
        String.format("%.5f, %.5f", lat, lng)
}
