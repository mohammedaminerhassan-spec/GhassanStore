package com.example.data.calls
import com.example.data.ai.remote.AgoraTokenRequestDto
import com.example.data.ai.remote.AgoraTokenResponseDto
import com.example.data.ai.remote.AuthApiService
import com.example.data.ai.remote.CallCreateRequestDto
import com.example.data.ai.remote.CallDto
import com.example.data.ai.remote.CallRespondRequestDto
import com.example.data.ai.remote.PushRegisterRequestDto
import javax.inject.Inject
import javax.inject.Singleton
@Singleton
class CallRepository @Inject constructor(
    private val authApiService: AuthApiService,
    private val secureStorage: com.example.core.security.SecureStorage
) {
    init {
        bind(this)
    }
    suspend fun registerPushToken(fcmToken: String): Boolean {
        // M-8: network FIRST, persist only on success. The old order stored
        // ACTIVE_FCM_TOKEN before the request, so a failed registration
        // still left a token logout believed was registered with the
        // backend (and would "unregister" a token never registered).
        // Remembering the *successfully registered* token lets logout
        // unregister this device instead of leaving it subscribed to push
        // notifications for the next user of the device.
        // Decision (stated in report): Boolean/null signatures kept so J
        // screens compile unchanged; HTTP codes are logged here instead.
        return try {
            val response = authApiService.registerPush(PushRegisterRequestDto(fcmToken, "android"))
            if (response.isSuccessful) {
                try {
                    secureStorage.putString(com.example.core.security.StorageKeys.ACTIVE_FCM_TOKEN, fcmToken)
                } catch (_: Exception) {}
                true
            } else {
                android.util.Log.w("CallRepository", "registerPushToken http=${response.code()}")
                false
            }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
          catch (e: Exception) {
              android.util.Log.w("CallRepository", "registerPushToken failed: ${e.message}")
              false
          }
    }
    suspend fun createCall(calleeId: String, callType: String): CallDto? {
        return try {
            val response = authApiService.createCall(CallCreateRequestDto(calleeId, callType))
            if (response.isSuccessful) {
                response.body()?.call
            } else {
                // M-8: log the HTTP code (409=callee busy is B's backend
                // concern; 401/429/5xx are distinguishable in logcat even
                // though the Boolean/null API cannot surface them to J).
                android.util.Log.w("CallRepository", "createCall http=${response.code()} type=$callType")
                null
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("CallRepository", "createCall failed: ${e.message}")
            null
        }
    }
    suspend fun respond(callId: Long, accept: Boolean): Boolean {
        return try {
            val response = authApiService.respondCall(
                callId,
                CallRespondRequestDto(if (accept) "accept" else "decline")
            )
            if (!response.isSuccessful) {
                android.util.Log.w("CallRepository", "respond http=${response.code()} callId=$callId accept=$accept")
            }
            response.isSuccessful
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("CallRepository", "respond failed: ${e.message}")
            false
        }
    }
    suspend fun endCall(callId: Long) {
        try {
            val response = authApiService.endCall(callId)
            if (!response.isSuccessful) {
                android.util.Log.w("CallRepository", "endCall http=${response.code()} callId=$callId")
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("CallRepository", "endCall failed: ${e.message}")
        }
    }
    suspend fun fetchAgoraToken(channel: String): AgoraTokenResponseDto? {
        return try {
            // M-8: uid=0 is a legacy wire field. The backend derives the
            // RTC uid from the authenticated user and ignores this value
            // (kept in AgoraTokenRequestDto for wire compat; do not rely
            // on it, and the engine joins with uid=0/auto-assign too).
            val response = authApiService.agoraToken(AgoraTokenRequestDto(channel, 0))
            if (response.isSuccessful) {
                response.body()
            } else {
                android.util.Log.w("CallRepository", "fetchAgoraToken http=${response.code()} channel=$channel")
                null
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("CallRepository", "fetchAgoraToken failed: ${e.message}")
            null
        }
    }
    companion object {
        @Volatile
        var instance: CallRepository? = null
            private set
        fun bind(repo: CallRepository) {
            instance = repo
        }
        private fun orWarn(op: String): CallRepository? {
            val repo = instance
            if (repo == null) {
                android.util.Log.w(
                    "CallRepository",
                    "$op dropped: instance is null. GhassanStoreApplication must inject CallRepository first."
                )
            }
            return repo
        }
        suspend fun registerPushToken(fcmToken: String): Boolean = orWarn("registerPushToken")?.registerPushToken(fcmToken) ?: false
        suspend fun createCall(calleeId: String, callType: String) = orWarn("createCall")?.createCall(calleeId, callType)
        suspend fun respond(callId: Long, accept: Boolean): Boolean = orWarn("respond")?.respond(callId, accept) ?: false
        suspend fun endCall(callId: Long) { orWarn("endCall")?.endCall(callId) }
        suspend fun fetchAgoraToken(channel: String) = orWarn("fetchAgoraToken")?.fetchAgoraToken(channel)
    }
}
