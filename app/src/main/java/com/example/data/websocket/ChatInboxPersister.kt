package com.example.data.websocket

import com.example.core.common.ApplicationScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Persists incoming chat messages even when no chat screen is open.
 *
 * G-19: messages are collected from the deep-buffer `messageEvents` flow;
 * AuthExpired runs on a SEPARATE collector so a slow refresh can never
 * back-pressure message persistence. G-10: this persister is the single
 * owner of AuthExpired handling (ChatViewModel must not refresh tokens).
 */
@Singleton
class ChatInboxPersister @Inject constructor(
    private val client: ChatWebSocketClient,
    // F deleted the domain message-repository abstraction: persist via
    // ShopRepository.saveIncomingMessage(conversationId, ChatMessageDto).
    private val shopRepositoryProvider: javax.inject.Provider<com.example.data.repository.ShopRepository>,
    @ApplicationScope private val scope: CoroutineScope
) {
    @Volatile
    private var messagesJob: Job? = null
    @Volatile
    private var authJob: Job? = null
    private val started = java.util.concurrent.atomic.AtomicBoolean(false)

    fun start() {
        // M-18: CAS guard — concurrent starts can no longer double-collect.
        if (!started.compareAndSet(false, true)) return
        messagesJob = scope.launch(Dispatchers.IO) {
            try {
                client.messageEvents.collect { event ->
                    try {
                        shopRepositoryProvider.get().saveIncomingMessage(event.conversationId, event.message)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        android.util.Log.w("ChatInboxPersister", "could not persist incoming message", e)
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } finally {
                messagesJob = null
            }
        }
        authJob = scope.launch(Dispatchers.IO) {
            try {
                client.events.collect { event ->
                    if (event is ChatWsEvent.AuthExpired) {
                        try {
                            // Snapshot the token that just failed: if storage
                            // already rotated past it, refresh is a no-op win.
                            val failedToken = com.example.core.security.TokenStore.getToken()
                            val refreshed = shopRepositoryProvider.get().tryRefreshTokenSilently(failedToken)
                            if (refreshed) {
                                client.connectDefault()
                            } else {
                                // G-10: delayed reconnect (fail-fast window
                                // passes / another path rotates), never a
                                // hard disconnect that kills the retry loop.
                                client.reconnectDelayed()
                            }
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            client.reconnectDelayed()
                        }
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } finally {
                authJob = null
                started.set(false)
            }
        }
    }
}
