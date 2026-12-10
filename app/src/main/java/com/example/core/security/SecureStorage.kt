@file:Suppress("DEPRECATION")
package com.example.core.security
import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import javax.inject.Inject
import javax.inject.Singleton
// Unchecked on purpose: this is a runtime condition (keystore unavailable),
// and Kotlin has no checked exceptions anyway. Declaring it as a checked
// Exception made Mockito refuse to stub it in tests.
class SecureStorageUnavailableException(message: String, cause: Throwable? = null) :
    RuntimeException(message, cause)
private const val MAX_INIT_RETRIES = 3
private const val RETRY_BACKOFF_MS = 250L
@Singleton
class SecureStorage @Inject constructor(@dagger.hilt.android.qualifiers.ApplicationContext private val context: Context) {
    private val masterKeyAlias = "ghassanstore_master_key"
    private val prefsName = "ghassanstore_secure_prefs"
    private val uiPrefsName = "ghassanstore_ui_prefs"
    val uiPrefs: SharedPreferences by lazy {
        context.getSharedPreferences(uiPrefsName, Context.MODE_PRIVATE)
    }
    fun warmUpAsync() {
        if (secureInitAttempted) return
        secureInitAttempted = true
        Thread {
            try {
                encryptedPrefs
            } catch (_: Exception) {
            }
        }.apply { isDaemon = true; priority = Thread.MIN_PRIORITY; start() }
    }
    @Volatile private var secureBroken = false
    @Volatile private var secureInitAttempted = false
    private val memFallback = java.util.concurrent.ConcurrentHashMap<String, Any>()
    private val encryptedPrefs: SharedPreferences by lazy {
        secureInitAttempted = true
        val onMain = android.os.Looper.myLooper() == android.os.Looper.getMainLooper()
        val retries = if (onMain) 0 else MAX_INIT_RETRIES
        try {
            createEncryptedPrefs()
        } catch (first: Exception) {
            var last: Throwable = first
            var recovered: SharedPreferences? = null
            for (attempt in 1..retries) {
                try {
                    Thread.sleep(RETRY_BACKOFF_MS)
                    recovered = createEncryptedPrefs()
                    break
                } catch (e: Exception) {
                    last = e
                }
            }
            if (recovered == null) {
                secureBroken = true
                android.util.Log.e("SecureStorage", "Encrypted prefs unavailable after $retries retries; secure store disabled", last)
                throw SecureStorageUnavailableException("Secure storage unavailable", last)
            }
            android.util.Log.w("SecureStorage", "Encrypted prefs recovered after retry; existing session data preserved")
            recovered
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
            // Critical keys commit() synchronously: apply() can lose a token
            // written by a successful login if the process dies before flush.
            val editor = securePrefsOrThrow(key).edit().putString(key, value)
            if (isCriticalKey(key)) editor.commit() else editor.apply()
            memFallback.remove(key)
            try { uiPrefs.edit().remove(key).apply() } catch (_: Exception) {}
        } catch (e: Exception) {
            android.util.Log.w("SecureStorage", "secure putString failed for key=$key", e)
            if (isCriticalKey(key)) {
                secureBroken = true
                android.util.Log.e("SecureStorage", "ABORT: refusing to keep critical key in memory only: $key", e)
                throw SecureStorageUnavailableException("Secure storage unavailable", e)
            }
            memFallback[key] = value
        }
    }
    fun getString(key: String, defaultValue: String? = null): String? =
        getStringSafe(key, defaultValue)
    fun getStringSafe(key: String, defaultValue: String? = null): String? {
        if (isUiOnlyKey(key)) {
            return try { uiPrefs.getString(key, defaultValue) } catch (_: Exception) { defaultValue }
        }
        val fromSecure = try {
            securePrefsOrThrow(key).getString(key, null)
        } catch (e: Exception) {
            null
        }
        if (fromSecure != null) return fromSecure
        (memFallback[key] as? String)?.let { return it }
        if (isCriticalKey(key)) {
            return try {
                val legacy = uiPrefs.getString(key, null) ?: return defaultValue
                val secure = securePrefsOrThrow(key)
                if (!secure.edit().putString(key, legacy).commit()) return defaultValue
                uiPrefs.edit().remove(key).commit()
                legacy
            } catch (_: Exception) {
                // A failed secure store must not cause a plaintext token fallback.
                defaultValue
            }
        }
        // Non-critical PII (email/phone/name): migrate any legacy plaintext
        // copy into the secure store on first read so it does not sit in
        // uiPrefs forever. On migration failure keep serving the legacy value
        // (availability) and retry on the next launch.
        return try {
            val legacy = uiPrefs.getString(key, null) ?: return defaultValue
            try {
                val secure = securePrefsOrThrow(key)
                if (secure.edit().putString(key, legacy).commit()) {
                    uiPrefs.edit().remove(key).commit()
                }
            } catch (_: Exception) { /* retry migration next launch */ }
            legacy
        } catch (_: Exception) { defaultValue }
    }
    fun putBoolean(key: String, value: Boolean) {
        if (isUiOnlyKey(key)) {
            uiPrefs.edit().putBoolean(key, value).apply()
            return
        }
        try {
            val editor = securePrefsOrThrow(key).edit().putBoolean(key, value)
            if (isCriticalKey(key)) editor.commit() else editor.apply()
            memFallback.remove(key)
            try { uiPrefs.edit().remove(key).apply() } catch (_: Exception) {}
        } catch (e: Exception) {
            android.util.Log.w("SecureStorage", "secure putBoolean failed for key=$key", e)
            if (isCriticalKey(key)) {
                secureBroken = true
                throw SecureStorageUnavailableException("Secure storage unavailable", e)
            }
            memFallback[key] = value
        }
    }
    fun getBoolean(key: String, defaultValue: Boolean = false): Boolean {
        if (isUiOnlyKey(key)) {
            return try { uiPrefs.getBoolean(key, defaultValue) } catch (_: Exception) { defaultValue }
        }
        return try {
            if (securePrefsOrThrow(key).contains(key)) {
                securePrefsOrThrow(key).getBoolean(key, defaultValue)
            } else {
                (memFallback[key] as? Boolean) ?: try { uiPrefs.getBoolean(key, defaultValue) } catch (_: Exception) { defaultValue }
            }
        } catch (e: Exception) {
            (memFallback[key] as? Boolean) ?: try { uiPrefs.getBoolean(key, defaultValue) } catch (_: Exception) { defaultValue }
        }
    }
    fun putLong(key: String, value: Long) {
        if (isUiOnlyKey(key)) {
            uiPrefs.edit().putLong(key, value).apply()
            return
        }
        try {
            securePrefsOrThrow(key).edit().putLong(key, value).apply()
            memFallback.remove(key)
            try { uiPrefs.edit().remove(key).apply() } catch (_: Exception) {}
        } catch (e: Exception) {
            memFallback[key] = value
        }
    }
    fun getLong(key: String, defaultValue: Long = 0L): Long {
        if (isUiOnlyKey(key)) {
            return try { uiPrefs.getLong(key, defaultValue) } catch (_: Exception) { defaultValue }
        }
        return try {
            if (securePrefsOrThrow(key).contains(key)) securePrefsOrThrow(key).getLong(key, defaultValue)
            else (memFallback[key] as? Long) ?: try { uiPrefs.getLong(key, defaultValue) } catch (_: Exception) { defaultValue }
        } catch (e: Exception) {
            (memFallback[key] as? Long) ?: try { uiPrefs.getLong(key, defaultValue) } catch (_: Exception) { defaultValue }
        }
    }
    fun putInt(key: String, value: Int) {
        if (isUiOnlyKey(key)) {
            uiPrefs.edit().putInt(key, value).apply()
            return
        }
        try {
            securePrefsOrThrow(key).edit().putInt(key, value).apply()
            memFallback.remove(key)
            try { uiPrefs.edit().remove(key).apply() } catch (_: Exception) {}
        } catch (e: Exception) {
            memFallback[key] = value
        }
    }
    fun getInt(key: String, defaultValue: Int = 0): Int {
        if (isUiOnlyKey(key)) {
            return try { uiPrefs.getInt(key, defaultValue) } catch (_: Exception) { defaultValue }
        }
        return try {
            if (securePrefsOrThrow(key).contains(key)) securePrefsOrThrow(key).getInt(key, defaultValue)
            else (memFallback[key] as? Int) ?: try { uiPrefs.getInt(key, defaultValue) } catch (_: Exception) { defaultValue }
        } catch (e: Exception) {
            (memFallback[key] as? Int) ?: try { uiPrefs.getInt(key, defaultValue) } catch (_: Exception) { defaultValue }
        }
    }
    fun putStringSet(key: String, values: Set<String>) {
        if (isUiOnlyKey(key)) {
            uiPrefs.edit().putStringSet(key, values).apply()
            return
        }
        try {
            securePrefsOrThrow(key).edit().putStringSet(key, values).apply()
            memFallback.remove(key)
            try { uiPrefs.edit().remove(key).apply() } catch (_: Exception) {}
        } catch (e: Exception) {
            memFallback[key] = values
        }
    }
    fun getStringSet(key: String, defaultValue: Set<String> = emptySet()): Set<String> {
        if (isUiOnlyKey(key)) {
            // One-time migration for keys promoted to UI-only (SAVED_REELS):
            // values written by older builds live in encrypted prefs. Move
            // them to uiPrefs on first read so upgrading users keep their
            // saved reels instead of silently losing the set.
            return try {
                if (uiPrefs.contains(key)) {
                    uiPrefs.getStringSet(key, defaultValue) ?: defaultValue
                } else {
                    val legacy = try { securePrefsOrThrow(key).getStringSet(key, null) } catch (_: Exception) { null }
                    if (legacy != null) {
                        try {
                            uiPrefs.edit().putStringSet(key, legacy).apply()
                            securePrefsOrThrow(key).edit().remove(key).apply()
                        } catch (_: Exception) { /* retry next launch */ }
                        legacy
                    } else defaultValue
                }
            } catch (_: Exception) { defaultValue }
        }
        fun fromMemory(): Set<String>? {
            @Suppress("UNCHECKED_CAST")
            return memFallback[key] as? Set<String>
        }
        return try {
            if (securePrefsOrThrow(key).contains(key)) securePrefsOrThrow(key).getStringSet(key, defaultValue) ?: defaultValue
            else fromMemory() ?: try { uiPrefs.getStringSet(key, defaultValue) ?: defaultValue } catch (_: Exception) { defaultValue }
        } catch (e: Exception) {
            fromMemory() ?: try { uiPrefs.getStringSet(key, defaultValue) ?: defaultValue } catch (_: Exception) { defaultValue }
        }
    }
    fun remove(key: String) {
        memFallback.remove(key)
        try { uiPrefs.edit().remove(key).apply() } catch (_: Exception) {}
        try {
            // commit(): an apply()ed removal can resurrect a deleted token
            // on the next launch if the process dies before the flush.
            if (!isUiOnlyKey(key)) securePrefsOrThrow(key).edit().remove(key).commit()
        } catch (_: Exception) {}
    }
    fun clear() {
        memFallback.clear()
        try { securePrefsOrThrow("clear").edit().clear().commit() } catch (_: Exception) {}
        try { uiPrefs.edit().clear().apply() } catch (_: Exception) {}
    }
    fun clearSession() {
        val keys = listOf(
            KEY_AUTH_TOKEN, KEY_REFRESH_TOKEN, KEY_USER_ID, KEY_USER_EMAIL,
            StorageKeys.LOGGED_IN_EMAIL, StorageKeys.LOGGED_IN_NAME,
            StorageKeys.LOGGED_IN_PHONE, StorageKeys.LOGGED_IN_AVATAR,
            StorageKeys.LOGGED_IN_COVER, StorageKeys.PENDING_FCM_TOKEN,
            StorageKeys.ACTIVE_FCM_TOKEN
        )
        keys.forEach { memFallback.remove(it) }
        try {
            val ed = securePrefsOrThrow("clearSession").edit()
            keys.forEach { ed.remove(it) }
            ed.commit()
        } catch (_: Exception) {}
        try {
            val ed = uiPrefs.edit()
            keys.forEach { ed.remove(it) }
            ed.commit()
        } catch (_: Exception) {}
        try { com.example.data.ai.remote.TokenStore.clearToken() } catch (_: Exception) {}
    }
    fun contains(key: String): Boolean {
        return try {
            if (isUiOnlyKey(key)) uiPrefs.contains(key)
            else securePrefsOrThrow(key).contains(key) || memFallback.containsKey(key)
        } catch (e: Exception) {
            memFallback.containsKey(key)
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
            StorageKeys.SAVED_REELS,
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
        private val CRITICAL_KEYS: Set<String> = setOf(
            StorageKeys.AUTH_TOKEN,
            StorageKeys.REFRESH_TOKEN,
            StorageKeys.USER_ID,
            StorageKeys.BIOMETRIC_ENABLED,
            StorageKeys.PIN_HASH,
            StorageKeys.ENCRYPTION_KEY
        )
        private fun isCriticalKey(key: String): Boolean = key in CRITICAL_KEYS
    }
}
