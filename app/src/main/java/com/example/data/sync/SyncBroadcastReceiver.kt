package com.example.data.sync
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.util.Log
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequest
import androidx.work.WorkManager
class SyncBroadcastReceiver : BroadcastReceiver() {
    private val TAG = "SyncBroadcastReceiver"
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED -> {
                Log.d(TAG, "Boot completed — rescheduling periodic sync")
                SyncManager(context).schedulePeriodicSync()
                if (isNetworkAvailable(context)) triggerSync(context)
            }
        }
    }
    private fun isNetworkAvailable(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val activeNetwork = cm.activeNetwork ?: return false
        val capabilities = cm.getNetworkCapabilities(activeNetwork) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }
    private fun triggerSync(context: Context) {
        try {
            val workRequest = OneTimeWorkRequest.Builder(SyncWorker::class.java)
                .setInputData(androidx.work.Data.Builder().putString("sync_type", "full").build())
                .setConstraints(
                    androidx.work.Constraints.Builder()
                        .setRequiredNetworkType(androidx.work.NetworkType.CONNECTED)
                        .setRequiresBatteryNotLow(true)
                        .build()
                )
                .build()
            // G-25: single unique flush work, KEEP (never restart a live flush).
            WorkManager.getInstance(context)
                .enqueueUniqueWork(SyncManager.UNIQUE_SYNC_FLUSH, ExistingWorkPolicy.KEEP, workRequest)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to enqueue sync", e)
        }
    }
    companion object {
        private var networkCallback: ConnectivityManager.NetworkCallback? = null
        fun registerNetworkCallback(context: Context) {
            if (networkCallback != null) return
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val request = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                .build()
            networkCallback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    Log.d("SyncNetworkCallback", "Network available — triggering sync")
                    triggerSyncStatic(context)
                }
                override fun onLost(network: Network) {
                    Log.d("SyncNetworkCallback", "Network lost")
                }
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
                        Log.d("SyncNetworkCallback", "Network capabilities changed")
                    }
                }
            }
            val callback = networkCallback ?: return
            try { cm.registerNetworkCallback(request, callback) } catch (e: Exception) {
                // Do not keep a callback that was never registered: it could
                // never be unregistered and would block every retry.
                networkCallback = null
                Log.e("SyncNetworkCallback", "Failed to register callback", e)
            }
        }
        fun unregisterNetworkCallback(context: Context) {
            networkCallback?.let {
                try {
                    val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
                    cm.unregisterNetworkCallback(it)
                } catch (_: Exception) {}
                networkCallback = null
            }
        }
        private fun triggerSyncStatic(context: Context) {
            try {
                val workRequest = OneTimeWorkRequest.Builder(SyncWorker::class.java)
                    .setInputData(androidx.work.Data.Builder().putString("sync_type", "full").build())
                    .setConstraints(
                        androidx.work.Constraints.Builder()
                            .setRequiredNetworkType(androidx.work.NetworkType.CONNECTED)
                            .setRequiresBatteryNotLow(true)
                            .build()
                    )
                    .build()
                WorkManager.getInstance(context.applicationContext)
                    .enqueueUniqueWork(SyncManager.UNIQUE_SYNC_FLUSH, ExistingWorkPolicy.KEEP, workRequest)
            } catch (_: Exception) {}
        }
    }
}
