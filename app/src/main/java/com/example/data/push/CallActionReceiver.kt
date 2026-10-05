package com.example.data.push

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.example.data.calls.CallRepository
import com.example.data.calls.CallSessionManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class CallActionReceiver : BroadcastReceiver() {

    companion object {
        // Shared bounded scope: decline handling is finite work (respond +
        // clear + cancel notification), tracked by goAsync()/pending.finish().
        // A fresh scope per broadcast was wasteful; this one holds no state.
        private val receiverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != MyFirebaseMessagingService.ACTION_DECLINE) return
        val callId = intent.getLongExtra(MyFirebaseMessagingService.EXTRA_CALL_ID, 0L)
        if (callId <= 0) return

        val pending = goAsync()
        receiverScope.launch {
            try {
                CallRepository.respond(callId, accept = false)
                CallSessionManager.clear()
                try {
                    androidx.core.app.NotificationManagerCompat.from(context).cancel(MyFirebaseMessagingService.callTag(callId), 0)
                } catch (_: Exception) {}
            } finally {
                try { pending.finish() } catch (_: Exception) {}
            }
        }
    }
}
