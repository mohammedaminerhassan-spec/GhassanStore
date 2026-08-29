package com.example.core.security

import android.util.Base64
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class PasswordHasher @Inject constructor() {
    companion object {
        private const val ITERATIONS = 600_000
        private const val SALT_BYTES = 16
        private const val KEY_BITS = 256
    }

    suspend fun hashAsync(password: String): String = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
        hash(password)
    }
    suspend fun verifyAsync(password: String, encoded: String): Boolean = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
        verify(password, encoded)
    }

    fun hash(password: String): String {
        require(password.isNotEmpty()) { "Password must not be empty" }
        val salt = ByteArray(SALT_BYTES).also(SecureRandom()::nextBytes)
        val key = derive(password, salt)
        val payload = ByteArray(salt.size + key.size)
        System.arraycopy(salt, 0, payload, 0, salt.size)
        System.arraycopy(key, 0, payload, salt.size, key.size)
        return Base64.encodeToString(payload, Base64.NO_WRAP)
    }

    fun verify(password: String, encoded: String): Boolean {
        return try {
            val payload = Base64.decode(encoded, Base64.NO_WRAP)
            if (payload.size <= SALT_BYTES) return false
            val salt = payload.copyOfRange(0, SALT_BYTES)
            val expected = payload.copyOfRange(SALT_BYTES, payload.size)
            MessageDigest.isEqual(expected, derive(password, salt))
        } catch (_: IllegalArgumentException) {
            false
        } catch (_: Exception) { false }
    }

    private fun derive(password: String, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(password.toCharArray(), salt, ITERATIONS, KEY_BITS)
        return try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                .generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }
}
