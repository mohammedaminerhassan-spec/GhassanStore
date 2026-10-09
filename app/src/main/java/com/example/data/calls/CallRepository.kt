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
    private val authApiService: AuthApiService
) {
    init {
        bind(this)
    }

    suspend fun registerPushToken(fcmToken: String) {
        try {
            authApiService.registerPush(PushRegisterRequestDto(fcmToken, "android"))
        } catch (_: Exception) {}
    }

    suspend fun createCall(calleeId: String, callType: String): CallDto? {
        return try {
            val response = authApiService.createCall(CallCreateRequestDto(calleeId, callType))
            if (response.isSuccessful) response.body()?.call else null
        } catch (e: Exception) {
            null
        }
    }

    suspend fun respond(callId: Long, accept: Boolean): Boolean {
        return try {
            val response = authApiService.respondCall(
                callId,
                CallRespondRequestDto(if (accept) "accept" else "decline")
            )
            response.isSuccessful
        } catch (e: Exception) {
            false
        }
    }

    suspend fun endCall(callId: Long) {
        try {
            authApiService.endCall(callId)
        } catch (_: Exception) {}
    }

    suspend fun fetchAgoraToken(channel: String): AgoraTokenResponseDto? {
        return try {
            val response = authApiService.agoraToken(AgoraTokenRequestDto(channel, 0))
            if (response.isSuccessful) response.body() else null
        } catch (e: Exception) {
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

        suspend fun registerPushToken(fcmToken: String) = orWarn("registerPushToken")?.registerPushToken(fcmToken)
        suspend fun createCall(calleeId: String, callType: String) = orWarn("createCall")?.createCall(calleeId, callType)
        suspend fun respond(callId: Long, accept: Boolean): Boolean = orWarn("respond")?.respond(callId, accept) ?: false
        suspend fun endCall(callId: Long) { orWarn("endCall")?.endCall(callId) }
        suspend fun fetchAgoraToken(channel: String) = orWarn("fetchAgoraToken")?.fetchAgoraToken(channel)
    }
}
