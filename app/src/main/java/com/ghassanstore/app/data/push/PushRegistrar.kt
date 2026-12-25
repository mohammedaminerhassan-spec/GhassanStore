package com.ghassanstore.app.data.push

import com.ghassanstore.app.data.ai.remote.AuthApiService
import com.ghassanstore.app.data.ai.remote.PushRegisterRequestDto
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class PushRegistrar @Inject constructor(
    private val authApiService: AuthApiService,
    private val secureStorage: com.ghassanstore.app.core.security.SecureStorage
) {
    init {
        bind(this)
    }

    suspend fun registerPushToken(fcmToken: String): Boolean {
        return try {
            val response = authApiService.registerPush(PushRegisterRequestDto(fcmToken, "android"))
            if (response.isSuccessful) {
                try {
                    secureStorage.putString(com.ghassanstore.app.core.security.StorageKeys.ACTIVE_FCM_TOKEN, fcmToken)
                } catch (_: Exception) {}
                true
            } else {
                android.util.Log.w("PushRegistrar", "registerPushToken http=${response.code()}")
                false
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("PushRegistrar", "registerPushToken failed: ${e.message}")
            false
        }
    }

    companion object {
        @Volatile
        private var instance: PushRegistrar? = null

        fun bind(repo: PushRegistrar) {
            instance = repo
        }

        suspend fun registerPushToken(fcmToken: String): Boolean {
            val repo = instance
            if (repo == null) {
                android.util.Log.w(
                    "PushRegistrar",
                    "registerPushToken dropped: instance is null. GhassanStoreApplication must inject PushRegistrar first."
                )
                return false
            }
            return repo.registerPushToken(fcmToken)
        }
    }
}
