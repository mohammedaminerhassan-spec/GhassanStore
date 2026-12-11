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
        private val receiverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != MyFirebaseMessagingService.ACTION_DECLINE) return
        val callId = intent.getLongExtra(MyFirebaseMessagingService.EXTRA_CALL_ID, 0L)
        if (callId <= 0) return
        val pending = goAsync()
        receiverScope.launch {
            try {
                // M-24: only tear down local ringing state when the server
                // confirmed the decline; on failure keep the call visible so
                // the user can still answer / the ring timeout governs it.
                val declined = try {
                    CallRepository.respond(callId, accept = false)
                } catch (_: Exception) { false }
                if (declined) {
                    if (CallSessionManager.session.value?.callId == callId) {
                        CallSessionManager.clear()
                    }
                    try {
                        androidx.core.app.NotificationManagerCompat.from(context).cancel(MyFirebaseMessagingService.callTag(callId), 0)
                    } catch (_: Exception) {}
                }
            } finally {
                try { pending.finish() } catch (_: Exception) {}
            }
        }
    }
}
