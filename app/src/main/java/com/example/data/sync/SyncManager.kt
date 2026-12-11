package com.example.data.sync
import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequest
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.example.data.sync.SyncWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit
class SyncManager(private val context: Context) {
    private val workManager = WorkManager.getInstance(context)
    init {
        schedulePeriodicSync()
        try { SyncBroadcastReceiver.registerNetworkCallback(context.applicationContext) } catch (_: Exception) {}
    }
    fun schedulePeriodicSync() {
        val syncRequest = PeriodicWorkRequest.Builder(SyncWorker::class.java, 15, TimeUnit.MINUTES)
            .setInitialDelay(1, TimeUnit.MINUTES)
            .setConstraints(
                androidx.work.Constraints.Builder()
                    .setRequiredNetworkType(androidx.work.NetworkType.CONNECTED)
                    .setRequiresBatteryNotLow(true)
                    .build()
            )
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
        val syncRequest = androidx.work.OneTimeWorkRequest.Builder(SyncWorker::class.java)
            .setInputData(androidx.work.Data.Builder().putString("sync_type", syncType).build())
            .setConstraints(
                androidx.work.Constraints.Builder()
                    .setRequiredNetworkType(androidx.work.NetworkType.CONNECTED)
                    .setRequiresBatteryNotLow(true)
                    .build()
            )
            .setBackoffCriteria(
                androidx.work.BackoffPolicy.EXPONENTIAL,
                30, TimeUnit.SECONDS
            )
            .addTag("manual_sync")
            .build()
        // G-25: ONE unique name for every immediate flush; KEEP never
        // restarts a running flush (SyncStore also mutex-guards internally).
        workManager.enqueueUniqueWork(
            UNIQUE_SYNC_FLUSH,
            ExistingWorkPolicy.KEEP,
            syncRequest
        )
    }
    fun cancelAllSyncs() {
        workManager.cancelAllWorkByTag("periodic_sync")
        workManager.cancelAllWorkByTag("manual_sync")
    }
    fun enqueueReelUpload(reelId: String, replace: Boolean = false) {
        if (reelId.isBlank()) return
        val request = OneTimeWorkRequestBuilder<ReelUploadWorker>()
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .setRequiresBatteryNotLow(true)
                    .build()
            )
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .setInputData(workDataOf(ReelUploadWorker.KEY_REEL_ID to reelId))
            .addTag(TAG_REEL_UPLOAD)
            .build()
        workManager.enqueueUniqueWork(
            "reel_upload_$reelId",
            if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,
            request
        )
    }
    fun cancelReelUpload(reelId: String) {
        workManager.cancelUniqueWork("reel_upload_$reelId")
    }
    fun getWorkStatus() = workManager.getWorkInfosByTagLiveData("periodic_sync")
    companion object {
        const val TAG_REEL_UPLOAD = "reel_upload"
        const val UNIQUE_SYNC_FLUSH = "sync_flush"
    }
}
