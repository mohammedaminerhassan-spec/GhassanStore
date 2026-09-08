package com.example.core.security

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SecureStorage @Inject constructor(@dagger.hilt.android.qualifiers.ApplicationContext private val context: Context) {

    private val masterKeyAlias = "ghassanstore_master_key"
    private val prefsName = "ghassanstore_secure_prefs"

    private val encryptedPrefs: SharedPreferences by lazy {
        try {
            createEncryptedPrefs()
        } catch (e: Exception) {
            // Delete the corrupted preferences file
            context.getSharedPreferences(prefsName, Context.MODE_PRIVATE).edit().clear().apply()
            val prefsFile = java.io.File("${context.applicationInfo.dataDir}/shared_prefs/$prefsName.xml")
            if (prefsFile.exists()) {
                prefsFile.delete()
            }
            try {
                // Try again after deleting the corrupted file
                createEncryptedPrefs()
            } catch (e2: Exception) {
                // If it still fails, log error and throw - NEVER fallback to plain SharedPreferences
                // This is a security requirement - encrypted storage must work
                android.util.Log.e("SecureStorage", "Failed to create encrypted preferences after retry", e2)
                throw SecurityException("Cannot initialize encrypted storage. App cannot securely store data.", e2)
            }
        }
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

    fun putString(key: String, value: String) {
        try { encryptedPrefs.edit().putString(key, value).apply() }
        catch (e: Exception) { android.util.Log.e("SecureStorage", "putString failed", e) }
    }

    fun getString(key: String, defaultValue: String? = null): String? {
        return getStringSafe(key, defaultValue)
    }

    /**
     * P0 FIX: never throw from read path — NetworkModule interceptor calls this on
     * EVERY request. A Keystore failure previously crashed the app with an uncaught
     * SecurityException. Now returns default and lets the auth layer logout safely.
     */
    fun getStringSafe(key: String, defaultValue: String? = null): String? {
        return try { encryptedPrefs.getString(key, defaultValue) }
        catch (e: Exception) {
            android.util.Log.e("SecureStorage", "getString failed for $key", e)
            defaultValue
        }
    }

    fun putBoolean(key: String, value: Boolean) {
        try { encryptedPrefs.edit().putBoolean(key, value).apply() }
        catch (e: Exception) { android.util.Log.e("SecureStorage", "putBoolean failed for $key", e) }
    }

    fun getBoolean(key: String, defaultValue: Boolean = false): Boolean {
        return try { encryptedPrefs.getBoolean(key, defaultValue) }
        catch (e: Exception) {
            android.util.Log.e("SecureStorage", "getBoolean failed for $key", e)
            defaultValue
        }
    }

    fun putLong(key: String, value: Long) {
        try { encryptedPrefs.edit().putLong(key, value).apply() }
        catch (e: Exception) { android.util.Log.e("SecureStorage", "putLong failed for $key", e) }
    }

    fun getLong(key: String, defaultValue: Long = 0L): Long {
        return try { encryptedPrefs.getLong(key, defaultValue) }
        catch (e: Exception) {
            android.util.Log.e("SecureStorage", "getLong failed for $key", e)
            defaultValue
        }
    }

    fun putInt(key: String, value: Int) {
        try { encryptedPrefs.edit().putInt(key, value).apply() }
        catch (e: Exception) { android.util.Log.e("SecureStorage", "putInt failed for $key", e) }
    }

    fun getInt(key: String, defaultValue: Int = 0): Int {
        return try { encryptedPrefs.getInt(key, defaultValue) }
        catch (e: Exception) {
            android.util.Log.e("SecureStorage", "getInt failed for $key", e)
            defaultValue
        }
    }

    fun putStringSet(key: String, values: Set<String>) {
        try { encryptedPrefs.edit().putStringSet(key, values).apply() }
        catch (e: Exception) { android.util.Log.e("SecureStorage", "putStringSet failed for $key", e) }
    }

    fun getStringSet(key: String, defaultValue: Set<String> = emptySet()): Set<String> {
        return try { encryptedPrefs.getStringSet(key, defaultValue) ?: defaultValue }
        catch (e: Exception) {
            android.util.Log.e("SecureStorage", "getStringSet failed for $key", e)
            defaultValue
        }
    }

    fun remove(key: String) {
        try { encryptedPrefs.edit().remove(key).apply() }
        catch (e: Exception) { android.util.Log.e("SecureStorage", "remove failed for $key", e) }
    }

    fun clear() {
        try { encryptedPrefs.edit().clear().apply() }
        catch (e: Exception) { android.util.Log.e("SecureStorage", "clear failed", e) }
    }

    fun contains(key: String): Boolean {
        return try { encryptedPrefs.contains(key) }
        catch (e: Exception) {
            android.util.Log.e("SecureStorage", "contains failed for $key", e)
            false
        }
    }

    companion object {
        const val KEY_AUTH_TOKEN = StorageKeys.AUTH_TOKEN
        const val KEY_REFRESH_TOKEN = StorageKeys.REFRESH_TOKEN
        const val KEY_USER_ID = StorageKeys.USER_ID
        const val KEY_USER_EMAIL = StorageKeys.USER_EMAIL
        const val KEY_BIOMETRIC_ENABLED = StorageKeys.BIOMETRIC_ENABLED
        const val KEY_PIN_HASH = StorageKeys.PIN_HASH
        const val KEY_ENCRYPTION_KEY = StorageKeys.ENCRYPTION_KEY

        // Legacy aliases — keep for binary compat; new code should use StorageKeys
        const val KEY_IS_DARK_THEME = StorageKeys.IS_DARK_THEME
        const val KEY_LANG_CODE = StorageKeys.LANG_CODE
        const val KEY_FAVORITE_PRODUCTS = StorageKeys.FAVORITE_PRODUCTS
    }
}