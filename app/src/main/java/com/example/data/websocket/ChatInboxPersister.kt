package com.example.data.websocket

import com.example.core.common.ApplicationScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton
@Singleton
class ChatInboxPersister @Inject constructor(
    private val client: ChatWebSocketClient,
    private val shopRepositoryProvider: javax.inject.Provider<com.example.data.repository.ShopRepository>,
    @ApplicationScope private val scope: CoroutineScope
) {
    @Volatile
    private var messagesJob: Job? = null
    @Volatile
    private var authJob: Job? = null
    // Separate guards per job: one shared flag would let a dead job's finally
    // reset the guard while the other job is still collecting, allowing a
    // duplicate collector to be launched by a later start().
    private val messagesStarted = java.util.concurrent.atomic.AtomicBoolean(false)
    private val authStarted = java.util.concurrent.atomic.AtomicBoolean(false)

    fun start() {
        if (messagesStarted.compareAndSet(false, true)) {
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
                    messagesStarted.set(false)
                }
            }
        }
        if (authStarted.compareAndSet(false, true)) {
            authJob = scope.launch(Dispatchers.IO) {
                try {
                    client.events.collect { event ->
                        if (event is ChatWsEvent.AuthExpired) {
                            try {
                                val failedToken = com.example.core.security.TokenStore.getToken()
                                val refreshed = shopRepositoryProvider.get().tryRefreshTokenSilently(failedToken)
                                if (refreshed) {
                                    client.connectDefault()
                                } else {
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
                    authStarted.set(false)
                }
            }
        }
    }
}
