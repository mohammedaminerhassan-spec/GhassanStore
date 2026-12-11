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
