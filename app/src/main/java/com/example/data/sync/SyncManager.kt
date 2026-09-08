package com.example.data.sync

import android.content.Context
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.PeriodicWorkRequest
import androidx.work.WorkManager
import com.example.data.sync.SyncWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit

class SyncManager(private val context: Context) {

    private val workManager = WorkManager.getInstance(context)

    init {
        schedulePeriodicSync()
        // Senior fix: register runtime NetworkCallback (replaces deprecated manifest CONNECTIVITY_ACTION)
        try { SyncBroadcastReceiver.registerNetworkCallback(context.applicationContext) } catch (_: Exception) {}
    }

    fun schedulePeriodicSync() {
        val syncRequest = PeriodicWorkRequest.Builder(SyncWorker::class.java, 15, TimeUnit.MINUTES)
            .setInitialDelay(1, TimeUnit.MINUTES)
            .setConstraints(
                androidx.work.Constraints.Builder()
                    .setRequiredNetworkType(androidx.work.NetworkType.CONNECTED)
                    .build()
            )
            // P1: exponential backoff so transport failures retry with back-off.
            .setBackoffCriteria(
                androidx.work.BackoffPolicy.EXPONENTIAL,
                30, TimeUnit.SECONDS
            )
            .addTag("periodic_sync")
            .build()

        workManager.enqueueUniquePeriodicWork(
            "periodic_sync",
            ExistingPeriodicWorkPolicy.KEEP,
            syncRequest
        )
    }

    fun triggerImmediateSync(syncType: String = "full") {
        // Root-cause fix: unique name per tap accumulated unbounded rows in the
        // WorkManager DB. Use one stable name with REPLACE + network constraint.
        val syncRequest = androidx.work.OneTimeWorkRequest.Builder(SyncWorker::class.java)
            .setInputData(androidx.work.Data.Builder().putString("sync_type", syncType).build())
            .setConstraints(
                androidx.work.Constraints.Builder()
                    .setRequiredNetworkType(androidx.work.NetworkType.CONNECTED)
                    .build()
            )
            .setBackoffCriteria(
                androidx.work.BackoffPolicy.EXPONENTIAL,
                30, TimeUnit.SECONDS
            )
            .addTag("manual_sync")
            .build()

        workManager.enqueueUniqueWork(
            "manual_sync",
            ExistingWorkPolicy.REPLACE,
            syncRequest
        )
    }

    fun cancelAllSyncs() {
        workManager.cancelAllWorkByTag("periodic_sync")
        workManager.cancelAllWorkByTag("manual_sync")
    }

    fun getWorkStatus() = workManager.getWorkInfosByTagLiveData("periodic_sync")
}