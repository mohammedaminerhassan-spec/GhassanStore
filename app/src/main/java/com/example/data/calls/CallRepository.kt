package com.example.data.calls

import com.example.data.ai.remote.AgoraTokenRequestDto
import com.example.data.ai.remote.AgoraTokenResponseDto
import com.example.data.ai.remote.AiApiClient
import com.example.data.ai.remote.CallCreateRequestDto
import com.example.data.ai.remote.CallDto
import com.example.data.ai.remote.CallRespondRequestDto
import com.example.data.ai.remote.PushRegisterRequestDto

// ─────────────────────────────────────────────────────────────────────────
// Thin wrapper over the backend call REST endpoints.
// Auth (Bearer JWT) is added automatically by the OkHttp interceptor.
// ─────────────────────────────────────────────────────────────────────────
object CallRepository {

    suspend fun registerPushToken(fcmToken: String) {
        try {
            AiApiClient.authService.registerPush(PushRegisterRequestDto(fcmToken, "android"))
        } catch (_: Exception) {}
    }

    suspend fun createCall(calleeId: Long, callType: String): CallDto? {
        return try {
            val response = AiApiClient.authService.createCall(CallCreateRequestDto(calleeId, callType))
            if (response.isSuccessful) response.body()?.call else null
        } catch (e: Exception) {
            null
        }
    }

    suspend fun respond(callId: Long, accept: Boolean): Boolean {
        return try {
            val response = AiApiClient.authService.respondCall(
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
            AiApiClient.authService.endCall(callId)
        } catch (_: Exception) {}
    }

    suspend fun fetchAgoraToken(channel: String): AgoraTokenResponseDto? {
        return try {
            val response = AiApiClient.authService.agoraToken(AgoraTokenRequestDto(channel, 0))
            if (response.isSuccessful) response.body() else null
        } catch (e: Exception) {
            null
        }
    }
}
