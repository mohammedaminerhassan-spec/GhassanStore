package com.example.core.security

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SecureStorage @Inject constructor(@dagger.hilt.android.qualifiers.ApplicationContext private val context: Context) {

    private val masterKeyAlias = "ghassanstore_master_key"
    private val prefsName = "ghassanstore_secure_prefs"

    // Degraded mode: if the Keystore is irreparably broken (known OEM bug), keep
    // the app usable for this process instead of crash-looping on every launch.
    @Volatile private var degradedMode = false
    private val memoryFallback = HashMap<String, Any?>()

    private val encryptedPrefs: SharedPreferences by lazy {
        try {
            createEncryptedPrefs()
        } catch (e: Exception) {
            Log.e("SecureStorage", "Encrypted prefs failed, attempting recovery", e)
            recoverFromCorruption()
            try {
                createEncryptedPrefs()
            } catch (e2: Exception) {
                Log.e("SecureStorage", "Recovery failed — entering degraded in-memory mode", e2)
                degradedMode = true
                throw IllegalStateException("SecureStorage unavailable", e2)
            }
        }
    }

    private fun recoverFromCorruption() {
        try {
            // Remove both the corrupted prefs file and the Keystore master key so a
            // fresh key can be generated on the next attempt.
            val keyStore = java.security.KeyStore.getInstance("AndroidKeyStore")
            keyStore.load(null)
            if (keyStore.containsAlias(masterKeyAlias)) keyStore.deleteEntry(masterKeyAlias)
        } catch (_: Exception) { }
        try {
            context.getSharedPreferences(prefsName, Context.MODE_PRIVATE).edit().clear().apply()
        } catch (_: Exception) { }
        try {
            val prefsFile = java.io.File("${context.applicationInfo.dataDir}/shared_prefs/$prefsName.xml")
            if (prefsFile.exists()) prefsFile.delete()
        } catch (_: Exception) { }
    }

    private fun createEncryptedPrefs(): SharedPreferences {
        val masterKey = MasterKey.Builder(context, masterKeyAlias)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()

        return EncryptedSharedPreferences.create(
            context,
            prefsName,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }

    // ── Reads ────────────────────────────────────────────────────────────
    // In degraded mode values come from the process-memory fallback.

    fun getString(key: String, defaultValue: String? = null): String? =
        readValue(key) { it.getString(key, null) } ?: defaultValue

    fun getBoolean(key: String, defaultValue: Boolean = false): Boolean =
        readValue(key) { if (it.contains(key)) it.getBoolean(key, false) else null } ?: defaultValue

    fun getLong(key: String, defaultValue: Long = 0L): Long =
        readValue(key) { if (it.contains(key)) it.getLong(key, 0L) else null } ?: defaultValue

    fun getInt(key: String, defaultValue: Int = 0): Int =
        readValue(key) { if (it.contains(key)) it.getInt(key, 0) else null } ?: defaultValue

    fun getStringSet(key: String, defaultValue: Set<String> = emptySet()): Set<String> =
        readValue(key) { it.getStringSet(key, null) } ?: defaultValue

    fun contains(key: String): Boolean =
        if (degradedMode) memoryFallback.containsKey(key)
        else try { encryptedPrefs.contains(key) } catch (_: Exception) { memoryFallback.containsKey(key) }

    // ── Fast path for the auth token (read once per process) ─────────────
    // Avoids an AES decrypt of EncryptedSharedPreferences on every HTTP request.

    @Volatile private var cachedAuthToken: String? = null
    @Volatile private var authTokenLoaded = false

    fun getAuthToken(): String? {
        if (!authTokenLoaded) {
            cachedAuthToken = getString(KEY_AUTH_TOKEN)
            authTokenLoaded = true
        }
        return cachedAuthToken
    }

    private fun invalidateAuthTokenCache() { authTokenLoaded = false }

    // ── Writes ───────────────────────────────────────────────────────────
    // Always mirrored to memory so a mid-session Keystore failure never loses
    // data written during that session.

    fun putString(key: String, value: String) {
        if (key == KEY_AUTH_TOKEN) invalidateAuthTokenCache()
        writeValue(key, value) { it.edit().putString(key, value).apply() }
    }
    fun putBoolean(key: String, value: Boolean) = writeValue(key, value) { it.edit().putBoolean(key, value).apply() }
    fun putLong(key: String, value: Long) = writeValue(key, value) { it.edit().putLong(key, value).apply() }
    fun putInt(key: String, value: Int) = writeValue(key, value) { it.edit().putInt(key, value).apply() }
    fun putStringSet(key: String, values: Set<String>) = writeValue(key, values) { it.edit().putStringSet(key, values).apply() }

    fun remove(key: String) {
        memoryFallback.remove(key)
        if (key == KEY_AUTH_TOKEN) invalidateAuthTokenCache()
        if (!degradedMode) safePrefs()?.edit()?.remove(key)?.apply()
    }

    fun clear() {
        memoryFallback.clear()
        invalidateAuthTokenCache()
        if (!degradedMode) safePrefs()?.edit()?.clear()?.apply()
    }

    // ── Internals ────────────────────────────────────────────────────────

    private fun safePrefs(): SharedPreferences? = try { encryptedPrefs } catch (_: Exception) { null }

    private inline fun <T> readValue(key: String, block: (SharedPreferences) -> T?): T? {
        if (!degradedMode) {
            try {
                return block(encryptedPrefs)
            } catch (e: Exception) {
                Log.e("SecureStorage", "Read failed ($key) — degrading to in-memory", e)
                degradedMode = true
            }
        }
        @Suppress("UNCHECKED_CAST")
        return memoryFallback[key] as? T
    }

    private fun writeValue(key: String, value: Any?, block: (SharedPreferences) -> Unit) {
        memoryFallback[key] = value
        if (!degradedMode) {
            try {
                block(encryptedPrefs)
            } catch (e: Exception) {
                Log.e("SecureStorage", "Write failed ($key) — degrading to in-memory", e)
                degradedMode = true
            }
        }
    }

    companion object {
        const val KEY_AUTH_TOKEN = "auth_token"
        const val KEY_REFRESH_TOKEN = "refresh_token"
        const val KEY_USER_ID = "user_id"
        const val KEY_USER_EMAIL = "user_email"
        const val KEY_BIOMETRIC_ENABLED = "biometric_enabled"
        const val KEY_PIN_HASH = "pin_hash"
        const val KEY_ENCRYPTION_KEY = "encryption_key"
    }
}
