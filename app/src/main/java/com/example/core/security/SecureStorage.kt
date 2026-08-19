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
        encryptedPrefs.edit().putString(key, value).apply()
    }

    fun getString(key: String, defaultValue: String? = null): String? {
        return encryptedPrefs.getString(key, defaultValue)
    }

    fun putBoolean(key: String, value: Boolean) {
        encryptedPrefs.edit().putBoolean(key, value).apply()
    }

    fun getBoolean(key: String, defaultValue: Boolean = false): Boolean {
        return encryptedPrefs.getBoolean(key, defaultValue)
    }

    fun putLong(key: String, value: Long) {
        encryptedPrefs.edit().putLong(key, value).apply()
    }

    fun getLong(key: String, defaultValue: Long = 0L): Long {
        return encryptedPrefs.getLong(key, defaultValue)
    }

    fun putInt(key: String, value: Int) {
        encryptedPrefs.edit().putInt(key, value).apply()
    }

    fun getInt(key: String, defaultValue: Int = 0): Int {
        return encryptedPrefs.getInt(key, defaultValue)
    }

    fun putStringSet(key: String, values: Set<String>) {
        encryptedPrefs.edit().putStringSet(key, values).apply()
    }

    fun getStringSet(key: String, defaultValue: Set<String> = emptySet()): Set<String> {
        return encryptedPrefs.getStringSet(key, defaultValue) ?: defaultValue
    }

    fun remove(key: String) {
        encryptedPrefs.edit().remove(key).apply()
    }

    fun clear() {
        encryptedPrefs.edit().clear().apply()
    }

    fun contains(key: String): Boolean {
        return encryptedPrefs.contains(key)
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