@file:Suppress("DEPRECATION")

package com.example.core.security

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import javax.inject.Inject
import javax.inject.Singleton

class SecureStorageUnavailableException(message: String, cause: Throwable? = null) :
    Exception(message, cause)

@Singleton
class SecureStorage @Inject constructor(@dagger.hilt.android.qualifiers.ApplicationContext private val context: Context) {

    private val masterKeyAlias = "ghassanstore_master_key"
    private val prefsName = "ghassanstore_secure_prefs"
    private val uiPrefsName = "ghassanstore_ui_prefs"

    val uiPrefs: SharedPreferences by lazy {
        context.getSharedPreferences(uiPrefsName, Context.MODE_PRIVATE)
    }

    @Volatile private var secureBroken = false
    @Volatile private var secureInitAttempted = false

    private val encryptedPrefs: SharedPreferences by lazy {
        secureInitAttempted = true
        try {
            createEncryptedPrefs()
        } catch (e: Exception) {
            try {
                context.getSharedPreferences(prefsName, Context.MODE_PRIVATE).edit().clear().apply()
                val prefsFile = java.io.File("${context.applicationInfo.dataDir}/shared_prefs/$prefsName.xml")
                if (prefsFile.exists()) {
                    try { prefsFile.delete() } catch (_: Exception) {}
                }
                createEncryptedPrefs()
            } catch (e2: Exception) {
                secureBroken = true
                android.util.Log.e("SecureStorage", "Encrypted prefs unavailable; secure store disabled", e2)
                throw SecureStorageUnavailableException("Secure storage unavailable", e2)
            }
        }
    }

    fun isSecureAvailable(): Boolean = !secureBroken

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

    private fun securePrefsOrThrow(key: String): SharedPreferences {
        if (secureBroken) throw SecureStorageUnavailableException("Secure store disabled; refusing key access")
        return try {
            encryptedPrefs
        } catch (e: SecureStorageUnavailableException) {
            throw e
        } catch (e: Exception) {
            secureBroken = true
            throw SecureStorageUnavailableException("Secure store init failed", e)
        }
    }


    fun putString(key: String, value: String) {
        if (isUiOnlyKey(key)) {
            uiPrefs.edit().putString(key, value).apply()
            return
        }
        try {
            securePrefsOrThrow(key).edit().putString(key, value).apply()
        } catch (e: SecureStorageUnavailableException) {
            android.util.Log.e("SecureStorage", "putString refused (secure unavailable)")
            throw e
        } catch (e: Exception) {
            android.util.Log.e("SecureStorage", "putString failed", e)
            throw SecureStorageUnavailableException("putString failed", e)
        }
    }

    fun getString(key: String, defaultValue: String? = null): String? =
        getStringSafe(key, defaultValue)

    fun getStringSafe(key: String, defaultValue: String? = null): String? {
        if (isUiOnlyKey(key)) {
            return try { uiPrefs.getString(key, defaultValue) } catch (_: Exception) { defaultValue }
        }
        return try {
            securePrefsOrThrow(key).getString(key, defaultValue)
        } catch (e: SecureStorageUnavailableException) {
            android.util.Log.e("SecureStorage", "getString refused (secure unavailable)")
            defaultValue
        } catch (e: Exception) {
            android.util.Log.e("SecureStorage", "getString failed")
            defaultValue
        }
    }

    fun putBoolean(key: String, value: Boolean) {
        if (isUiOnlyKey(key)) {
            uiPrefs.edit().putBoolean(key, value).apply()
            return
        }
        try { securePrefsOrThrow(key).edit().putBoolean(key, value).apply() }
        catch (e: SecureStorageUnavailableException) {
            android.util.Log.e("SecureStorage", "putBoolean refused (secure unavailable)")
            throw e
        }
        catch (e: Exception) { android.util.Log.e("SecureStorage", "putBoolean failed", e) }
    }

    fun getBoolean(key: String, defaultValue: Boolean = false): Boolean {
        if (isUiOnlyKey(key)) {
            return try { uiPrefs.getBoolean(key, defaultValue) } catch (_: Exception) { defaultValue }
        }
        return try { securePrefsOrThrow(key).getBoolean(key, defaultValue) }
        catch (e: Exception) {
            android.util.Log.e("SecureStorage", "getBoolean failed")
            defaultValue
        }
    }

    fun putLong(key: String, value: Long) {
        if (isUiOnlyKey(key)) {
            uiPrefs.edit().putLong(key, value).apply()
            return
        }
        try { securePrefsOrThrow(key).edit().putLong(key, value).apply() }
        catch (e: SecureStorageUnavailableException) {
            android.util.Log.e("SecureStorage", "putLong refused (secure unavailable)")
            throw e
        }
        catch (e: Exception) { android.util.Log.e("SecureStorage", "putLong failed", e) }
    }

    fun getLong(key: String, defaultValue: Long = 0L): Long {
        if (isUiOnlyKey(key)) {
            return try { uiPrefs.getLong(key, defaultValue) } catch (_: Exception) { defaultValue }
        }
        return try { securePrefsOrThrow(key).getLong(key, defaultValue) }
        catch (e: Exception) {
            android.util.Log.e("SecureStorage", "getLong failed")
            defaultValue
        }
    }

    fun putInt(key: String, value: Int) {
        if (isUiOnlyKey(key)) {
            uiPrefs.edit().putInt(key, value).apply()
            return
        }
        try { securePrefsOrThrow(key).edit().putInt(key, value).apply() }
        catch (e: SecureStorageUnavailableException) {
            android.util.Log.e("SecureStorage", "putInt refused (secure unavailable)")
            throw e
        }
        catch (e: Exception) { android.util.Log.e("SecureStorage", "putInt failed", e) }
    }

    fun getInt(key: String, defaultValue: Int = 0): Int {
        if (isUiOnlyKey(key)) {
            return try { uiPrefs.getInt(key, defaultValue) } catch (_: Exception) { defaultValue }
        }
        return try { securePrefsOrThrow(key).getInt(key, defaultValue) }
        catch (e: Exception) {
            android.util.Log.e("SecureStorage", "getInt failed")
            defaultValue
        }
    }

    fun putStringSet(key: String, values: Set<String>) {
        if (isUiOnlyKey(key)) {
            uiPrefs.edit().putStringSet(key, values).apply()
            return
        }
        try { securePrefsOrThrow(key).edit().putStringSet(key, values).apply() }
        catch (e: SecureStorageUnavailableException) {
            android.util.Log.e("SecureStorage", "putStringSet refused (secure unavailable)")
            throw e
        }
        catch (e: Exception) { android.util.Log.e("SecureStorage", "putStringSet failed", e) }
    }

    fun getStringSet(key: String, defaultValue: Set<String> = emptySet()): Set<String> {
        if (isUiOnlyKey(key)) {
            return try { uiPrefs.getStringSet(key, defaultValue) ?: defaultValue } catch (_: Exception) { defaultValue }
        }
        return try { securePrefsOrThrow(key).getStringSet(key, defaultValue) ?: defaultValue }
        catch (e: Exception) {
            android.util.Log.e("SecureStorage", "getStringSet failed")
            defaultValue
        }
    }

    fun remove(key: String) {
        try {
            if (isUiOnlyKey(key)) uiPrefs.edit().remove(key).apply()
            else securePrefsOrThrow(key).edit().remove(key).apply()
        } catch (e: Exception) { android.util.Log.e("SecureStorage", "remove failed", e) }
    }

    fun clear() {
        try { securePrefsOrThrow("clear").edit().clear().apply() } catch (_: Exception) {}
        try { uiPrefs.edit().clear().apply() } catch (_: Exception) {}
    }

    fun clearSession() {
        val keys = listOf(
            KEY_AUTH_TOKEN, KEY_REFRESH_TOKEN, KEY_USER_ID, KEY_USER_EMAIL,
            StorageKeys.LOGGED_IN_EMAIL, StorageKeys.LOGGED_IN_NAME,
            StorageKeys.LOGGED_IN_PHONE, StorageKeys.LOGGED_IN_AVATAR,
            StorageKeys.LOGGED_IN_COVER, StorageKeys.PENDING_FCM_TOKEN
        )
        try {
            val ed = securePrefsOrThrow("clearSession").edit()
            keys.forEach { ed.remove(it) }
            ed.apply()
        } catch (_: Exception) {}
    }

    fun contains(key: String): Boolean {
        return try {
            if (isUiOnlyKey(key)) uiPrefs.contains(key)
            else securePrefsOrThrow(key).contains(key)
        } catch (e: Exception) {
            android.util.Log.e("SecureStorage", "contains failed")
            false
        }
    }

    private fun isUiOnlyKey(key: String): Boolean = key in UI_ONLY_KEYS

    companion object {
        const val KEY_AUTH_TOKEN = StorageKeys.AUTH_TOKEN
        const val KEY_REFRESH_TOKEN = StorageKeys.REFRESH_TOKEN
        const val KEY_USER_ID = StorageKeys.USER_ID
        const val KEY_USER_EMAIL = StorageKeys.USER_EMAIL
        const val KEY_BIOMETRIC_ENABLED = StorageKeys.BIOMETRIC_ENABLED
        const val KEY_PIN_HASH = StorageKeys.PIN_HASH
        const val KEY_ENCRYPTION_KEY = StorageKeys.ENCRYPTION_KEY

        const val KEY_IS_DARK_THEME = StorageKeys.IS_DARK_THEME
        const val KEY_LANG_CODE = StorageKeys.LANG_CODE
        const val KEY_FAVORITE_PRODUCTS = StorageKeys.FAVORITE_PRODUCTS

        private val UI_ONLY_KEYS: Set<String> = setOf(
            StorageKeys.IS_DARK_THEME,
            StorageKeys.LANG_CODE,
            StorageKeys.FAVORITE_PRODUCTS,
            StorageKeys.LIKED_REELS,
            StorageKeys.REEL_REACTIONS,
            StorageKeys.SEARCH_HISTORY,
            StorageKeys.SEARCH_HISTORY_ORDERED,
            StorageKeys.LIKED_CATEGORIES,
            StorageKeys.DRAFT_TITLE,
            StorageKeys.DRAFT_PRICE,
            StorageKeys.DRAFT_VIDEO_URL,
            StorageKeys.DRAFT_DESCRIPTION,
            StorageKeys.DRAFT_CATEGORY_INDEX
        )
    }
}
