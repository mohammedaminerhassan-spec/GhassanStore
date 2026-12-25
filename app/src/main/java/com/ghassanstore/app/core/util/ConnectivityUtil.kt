package com.ghassanstore.app.core.util
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
object ConnectivityUtil {
    fun isOnline(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val activeNetwork = cm.activeNetwork ?: return false
        val capabilities = cm.getNetworkCapabilities(activeNetwork) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }
    fun requireOnline(context: Context): Boolean = isOnline(context)
}
