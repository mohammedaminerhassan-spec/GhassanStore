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

/**
 * Senior fix: CONNECTIVITY_ACTION is deprecated and never delivered to manifest receivers on API 24+.
 * This receiver now only handles BOOT_COMPLETED to reschedule periodic sync.
 * Runtime connectivity changes are observed via NetworkCallback registered by SyncManager / Application.
 */
class SyncBroadcastReceiver : BroadcastReceiver() {

    private val TAG = "SyncBroadcastReceiver"

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED -> {
                Log.d(TAG, "Boot completed — rescheduling periodic sync")
                SyncManager(context).schedulePeriodicSync()
                // Also trigger immediate sync if online
                if (isNetworkAvailable(context)) triggerSync(context)
            }
            // Keep legacy action for < N devices, but will rarely fire on modern OS
            ConnectivityManager.CONNECTIVITY_ACTION -> {
                if (isNetworkAvailable(context)) {
                    Log.d(TAG, "Network connected (legacy broadcast) - triggering sync")
                    triggerSync(context)
                }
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
        // Root-cause fix: must NOT reuse "periodic_sync" (that name belongs to
        // the periodic schedule — REPLACE here destroyed it). Use a dedicated
        // one-time name like the static path below.
        try {
            val workRequest = OneTimeWorkRequest.Builder(SyncWorker::class.java)
                .setInputData(androidx.work.Data.Builder().putString("sync_type", "full").build())
                .setConstraints(
                    androidx.work.Constraints.Builder()
                        .setRequiredNetworkType(androidx.work.NetworkType.CONNECTED)
                        .build()
                )
                .build()
            WorkManager.getInstance(context)
                .enqueueUniqueWork("sync_on_boot", ExistingWorkPolicy.REPLACE, workRequest)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to enqueue sync", e)
        }
    }

    companion object {
        private var networkCallback: ConnectivityManager.NetworkCallback? = null

        /**
         * Register a NetworkCallback for runtime connectivity monitoring.
         * Call from Application.onCreate and unregister in onTerminate.
         * This replaces the deprecated manifest CONNECTIVITY_ACTION.
         */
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
                        // Don't spam sync on every capability change; WorkManager periodic handles it
                    }
                }
            }
            val callback = networkCallback ?: return
            try { cm.registerNetworkCallback(request, callback) } catch (e: Exception) {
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
                // P3 FIX: قيد CONNECTED — المسار كان يستيقظ بلا إنترنت فيفشل ثم
                // backoff مهدور. (يُستدعى أصلاً عند توفر الشبكة؛ القيد يمنع
                // التنفيذ قبل تحقق WorkManager من الاتصال فعلياً.)
                val workRequest = OneTimeWorkRequest.Builder(SyncWorker::class.java)
                    .setInputData(androidx.work.Data.Builder().putString("sync_type", "full").build())
                    .setConstraints(
                        androidx.work.Constraints.Builder()
                            .setRequiredNetworkType(androidx.work.NetworkType.CONNECTED)
                            .build()
                    )
                    .build()
                WorkManager.getInstance(context.applicationContext)
                    .enqueueUniqueWork("sync_on_connectivity", ExistingWorkPolicy.REPLACE, workRequest)
            } catch (_: Exception) {}
        }
    }
}