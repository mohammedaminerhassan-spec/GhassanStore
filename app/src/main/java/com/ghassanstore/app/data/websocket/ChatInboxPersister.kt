package com.ghassanstore.app.data.websocket

import com.ghassanstore.app.core.common.ApplicationScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton
@Singleton
class ChatInboxPersister @Inject constructor(
    private val client: ChatWebSocketClient,
    private val shopRepositoryProvider: javax.inject.Provider<com.ghassanstore.app.data.repository.ShopRepository>,
    @ApplicationScope private val scope: CoroutineScope
) {
    @Volatile
    private var messagesJob: Job? = null
    @Volatile
    private var authJob: Job? = null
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
                                val failedToken = com.ghassanstore.app.core.security.TokenStore.getToken()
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
