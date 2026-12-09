package com.example.data.websocket

import com.example.core.common.ApplicationScope
import com.example.domain.repository.MessageRepositoryInterface
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Persists incoming chat messages even when no chat screen is open.
 *
 * ChatWebSocketClient.events is a hot SharedFlow: an event emitted while
 * nothing is collecting it is gone. ChatViewModel used to be the only
 * collector, so a message that arrived on any other screen was never written
 * to Room (it only reappeared on the next server sync). This singleton collects
 * for the whole process lifetime and upserts every incoming message;
 * saveIncomingMessage() is idempotent, so it cannot duplicate rows.
 */
@Singleton
class ChatInboxPersister @Inject constructor(
    private val client: ChatWebSocketClient,
    private val messages: MessageRepositoryInterface,
    // Provider<> breaks any construction cycle with the repository graph;
    // resolved lazily only on the (rare) AuthExpired path.
    private val shopRepositoryProvider: javax.inject.Provider<com.example.data.repository.ShopRepository>,
    @ApplicationScope private val scope: CoroutineScope
) {
    @Volatile
    private var job: Job? = null

    fun start() {
        if (job != null) return
        job = scope.launch(Dispatchers.IO) {
            try {
                client.events.collect { event ->
                    if (event is ChatWsEvent.NewMessage) {
                        try {
                            messages.saveIncomingMessage(event.conversationId, event.message)
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            android.util.Log.w("ChatInboxPersister", "could not persist incoming message", e)
                        }
                    } else if (event is ChatWsEvent.AuthExpired) {
                        // Process-lifetime AuthExpired handling (previously only
                        // ChatViewModel reacted, so a dead token reconnect-
                        // looped every ~30s forever): try ONE silent refresh
                        // (serialized by TokenRefreshLock in AuthStore); on
                        // failure stop the socket instead of spinning.
                        try {
                            val refreshed = shopRepositoryProvider.get().tryRefreshTokenSilently()
                            if (refreshed) client.connectDefault() else client.disconnect()
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            client.disconnect()
                        }
                    }
                }
            } finally {
                // Allow a later start() to restart the collector if it dies.
                job = null
            }
        }
    }
}
