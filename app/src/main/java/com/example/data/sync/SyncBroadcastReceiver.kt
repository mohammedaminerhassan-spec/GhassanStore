package com.example.data.sync

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Log
import androidx.work.OneTimeWorkRequest
import androidx.work.WorkManager
import androidx.work.ExistingWorkPolicy

class SyncBroadcastReceiver : BroadcastReceiver() {

    private val TAG = "SyncBroadcastReceiver"

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == ConnectivityManager.CONNECTIVITY_ACTION) {
            
            if (isNetworkAvailable(context)) {
                Log.d(TAG, "Network connected - triggering sync")
                triggerSync(context)
            } else {
                Log.d(TAG, "Network disconnected")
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
        val workRequest = OneTimeWorkRequest.Builder(SyncWorker::class.java)
            .setInputData(androidx.work.Data.Builder()
                .putString("sync_type", "full")
                .build())
            .build()

        WorkManager.getInstance(context)
            .enqueueUniqueWork(
                "periodic_sync",
                ExistingWorkPolicy.REPLACE,
                workRequest
            )
    }
}