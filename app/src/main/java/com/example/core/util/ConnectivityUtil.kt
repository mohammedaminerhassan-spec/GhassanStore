package com.example.core.util
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
object ConnectivityUtil {
    // F-55: INTERNET capability only. Requiring VALIDATED reported
    // "offline" on captive portals / some VPNs while the API was reachable.
    fun isOnline(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val activeNetwork = cm.activeNetwork ?: return false
        val capabilities = cm.getNetworkCapabilities(activeNetwork) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }
    // F-55: no hardcoded (Arabic) message — callers own user-facing strings
    // in their own language handling. NOTE: ExploreScreen's requireOnline
    // call site (lambda form) must be updated by its owner to this form.
    fun requireOnline(context: Context): Boolean = isOnline(context)
}
