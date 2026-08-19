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

// ─────────────────────────────────────────────────────────────────────────
// Handles the "رفض / Decline" action button on the incoming-call
// notification. Tells the backend the call was declined and clears the
// local call state + notification, so the ringing stops.
// ─────────────────────────────────────────────────────────────────────────
class CallActionReceiver : BroadcastReceiver() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != MyFirebaseMessagingService.ACTION_DECLINE) return
        val callId = intent.getLongExtra(MyFirebaseMessagingService.EXTRA_CALL_ID, 0L)
        if (callId <= 0) return

        scope.launch {
            CallRepository.respond(callId, accept = false)
            CallSessionManager.clear()
            try {
                androidx.core.app.NotificationManagerCompat.from(context).cancel(callId.toInt())
            } catch (_: Exception) {}
        }
    }
}