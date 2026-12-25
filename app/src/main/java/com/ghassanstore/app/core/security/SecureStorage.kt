@file:Suppress("DEPRECATION")
package com.ghassanstore.app.core.security
import android.content.Context
import android.content.SharedPreferences
import android.annotation.SuppressLint
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.ghassanstore.app.core.common.ApplicationScope
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import androidx.core.content.edit
class SecureStorageUnavailableException(message: String, cause: Throwable? = null) :
    RuntimeException(message, cause)
private const val MAX_INIT_RETRIES = 3
private const val RETRY_BACKOFF_MS = 250L
private const val BROKEN_BACKOFF_MS = 30_000L
@Singleton
class SecureStorage @Inject constructor(
    @ApplicationContext private val context: Context,
    @ApplicationScope private val appScope: CoroutineScope
) {
    private val masterKeyAlias = "ghassanstore_master_key"
    private val prefsName = "ghassanstore_secure_prefs"
    private val uiPrefsName = "ghassanstore_ui_prefs"
    val uiPrefs: SharedPreferences by lazy {
        context.getSharedPreferences(uiPrefsName, Context.MODE_PRIVATE)
    }
    val readyDeferred = CompletableDeferred<Unit>()
    @Volatile private var secureReady = false
    @Volatile private var secureBrokenUntilMs: Long = 0L
    @Volatile private var encryptedPrefsInstance: SharedPreferences? = null
    private val initLock = Any()
    private val warmupStarted = AtomicBoolean(false)
    private val memCache = ConcurrentHashMap<String, Any>()
    private val migrationAttempted = ConcurrentHashMap.newKeySet<String>()
    fun warmUpAsync() {
        if (!warmupStarted.compareAndSet(false, true)) return
        appScope.launch(Dispatchers.IO) {
            try {
                securePrefsOrInit()
            } catch (_: Exception) {
            } finally {
                readyDeferred.complete(Unit)
                if (!secureReady) warmupStarted.set(false)
            }
        }
    }
    private fun onMainThread(): Boolean =
        android.os.Looper.myLooper() == android.os.Looper.getMainLooper()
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
    private fun preloadMemCache(prefs: SharedPreferences) {
        try {
            prefs.all.forEach { (k, v) ->
                if (v != null) memCache[k] = if (v is Set<*>) HashSet(v) else v
            }
        } catch (_: Exception) {  }
    }
    private fun securePrefsOrInit(): SharedPreferences {
        encryptedPrefsInstance?.let { return it }
        if (System.currentTimeMillis() < secureBrokenUntilMs) {
            throw SecureStorageUnavailableException("Secure store backing off")
        }
        synchronized(initLock) {
            encryptedPrefsInstance?.let { return it }
            if (System.currentTimeMillis() < secureBrokenUntilMs) {
                throw SecureStorageUnavailableException("Secure store backing off")
            }
            var last: Throwable? = null
            for (attempt in 1..MAX_INIT_RETRIES) {
                try {
                    val prefs = createEncryptedPrefs()
                    encryptedPrefsInstance = prefs
                    secureBrokenUntilMs = 0L
                    secureReady = true
                    preloadMemCache(prefs)
                    return prefs
                } catch (e: Exception) {
                    last = e
                    if (attempt < MAX_INIT_RETRIES && !onMainThread()) Thread.sleep(RETRY_BACKOFF_MS)
                }
            }
            secureBrokenUntilMs = System.currentTimeMillis() + BROKEN_BACKOFF_MS
            android.util.Log.e("SecureStorage", "Encrypted prefs unavailable; backing off ${BROKEN_BACKOFF_MS}ms", last)
            throw SecureStorageUnavailableException("Secure storage unavailable", last)
        }
    }
    private fun removePlaintextCopy(key: String) {
        try { uiPrefs.edit(commit = true) { remove(key) } } catch (_: Exception) {}
    }
    @SuppressLint("ApplySharedPref", "UseKtx")
    private fun storeValue(key: String, value: Any, put: (SharedPreferences.Editor) -> Unit) {
        memCache[key] = value
        val critical = isCriticalKey(key)
        val doPut: () -> Boolean = {
            val prefs = securePrefsOrInit()
            if (critical) {
                val editor = prefs.edit()
                put(editor)
                editor.commit()
            } else {
                prefs.edit { put(this) }
                true
            }
        }
        if (onMainThread()) {
            warmUpAsync()
            appScope.launch(Dispatchers.IO) {
                runCatching { doPut() }.onFailure {
                    android.util.Log.w("SecureStorage", "async persist failed for key=$key", it)
                }
            }
            removePlaintextCopy(key)
            return
        }
        try {
            val ok = doPut()
            if (critical && !ok) throw SecureStorageUnavailableException("Secure commit failed")
            removePlaintextCopy(key)
        } catch (e: Exception) {
            android.util.Log.w("SecureStorage", "secure put failed for key=$key", e)
            if (critical) {
                throw SecureStorageUnavailableException("Secure storage unavailable", e)
            }
        }
    }
    fun putString(key: String, value: String) {
        if (isUiOnlyKey(key)) {
            uiPrefs.edit { putString(key, value) }
            return
        }
        storeValue(key, value) { it.putString(key, value) }
    }
    fun getString(key: String, defaultValue: String? = null): String? =
        getStringSafe(key, defaultValue)
    @SuppressLint("ApplySharedPref", "UseKtx")
    fun getStringSafe(key: String, defaultValue: String? = null): String? {
        if (isUiOnlyKey(key)) {
            return try { uiPrefs.getString(key, defaultValue) } catch (_: Exception) { defaultValue }
        }
        (memCache[key] as? String)?.let { return it }
        if (onMainThread()) {
            warmUpAsync()
            return defaultValue
        }
        val secure = try {
            securePrefsOrInit()
        } catch (_: Exception) {
            return defaultValue
        }
        try {
            secure.getString(key, null)?.let {
                memCache[key] = it
                return it
            }
        } catch (_: Exception) {
            return defaultValue
        }
        if (!migrationAttempted.add(key)) return defaultValue
        val legacy = try { uiPrefs.getString(key, null) } catch (_: Exception) { null } ?: return defaultValue
        val migrated = try { secure.edit().putString(key, legacy).commit() } catch (_: Exception) { false }
        removePlaintextCopy(key)
        if (!migrated) return defaultValue
        memCache[key] = legacy
        return legacy
    }
    fun putBoolean(key: String, value: Boolean) {
        if (isUiOnlyKey(key)) {
            uiPrefs.edit { putBoolean(key, value) }
            return
        }
        storeValue(key, value) { it.putBoolean(key, value) }
    }
    fun getBoolean(key: String, defaultValue: Boolean = false): Boolean {
        if (isUiOnlyKey(key)) {
            return try { uiPrefs.getBoolean(key, defaultValue) } catch (_: Exception) { defaultValue }
        }
        (memCache[key] as? Boolean)?.let { return it }
        if (onMainThread()) {
            warmUpAsync()
            return defaultValue
        }
        return try {
            val secure = securePrefsOrInit()
            if (secure.contains(key)) {
                secure.getBoolean(key, defaultValue).also { memCache[key] = it }
            } else defaultValue
        } catch (_: Exception) {
            defaultValue
        }
    }
    fun putLong(key: String, value: Long) {
        if (isUiOnlyKey(key)) {
            uiPrefs.edit { putLong(key, value) }
            return
        }
        storeValue(key, value) { it.putLong(key, value) }
    }
    fun putInt(key: String, value: Int) {
        if (isUiOnlyKey(key)) {
            uiPrefs.edit { putInt(key, value) }
            return
        }
        storeValue(key, value) { it.putInt(key, value) }
    }
    fun getInt(key: String, defaultValue: Int = 0): Int {
        if (isUiOnlyKey(key)) {
            return try { uiPrefs.getInt(key, defaultValue) } catch (_: Exception) { defaultValue }
        }
        (memCache[key] as? Int)?.let { return it }
        if (onMainThread()) {
            warmUpAsync()
            return defaultValue
        }
        return try {
            val secure = securePrefsOrInit()
            if (secure.contains(key)) {
                secure.getInt(key, defaultValue).also { memCache[key] = it }
            } else defaultValue
        } catch (_: Exception) {
            defaultValue
        }
    }
    fun putStringSet(key: String, values: Set<String>) {
        if (isUiOnlyKey(key)) {
            uiPrefs.edit { putStringSet(key, values) }
            return
        }
        storeValue(key, HashSet(values)) { it.putStringSet(key, values) }
    }
    fun getStringSet(key: String, defaultValue: Set<String> = emptySet()): Set<String> {
        if (isUiOnlyKey(key)) {
            return try {
                if (uiPrefs.contains(key)) {
                    uiPrefs.getStringSet(key, defaultValue) ?: defaultValue
                } else if (onMainThread()) {
                    warmUpAsync()
                    defaultValue
                } else {
                    val legacy = try { securePrefsOrInit().getStringSet(key, null) } catch (_: Exception) { null }
                    if (legacy != null) {
                        try {
                            uiPrefs.edit { putStringSet(key, legacy) }
                            securePrefsOrInit().edit(commit = true) { remove(key) }
                        } catch (_: Exception) {  }
                        legacy
                    } else defaultValue
                }
            } catch (_: Exception) { defaultValue }
        }
        (memCache[key] as? Set<*>)?.let { return it.filterIsInstance<String>().toHashSet() }
        if (onMainThread()) {
            warmUpAsync()
            return defaultValue
        }
        return try {
            val secure = securePrefsOrInit()
            if (secure.contains(key)) {
                val v = secure.getStringSet(key, defaultValue) ?: defaultValue
                memCache[key] = HashSet(v)
                v
            } else defaultValue
        } catch (_: Exception) {
            defaultValue
        }
    }
    fun remove(key: String) {
        memCache.remove(key)
        migrationAttempted.remove(key)
        removePlaintextCopy(key)
        if (isUiOnlyKey(key)) return
        if (onMainThread() && !secureReady) {
            warmUpAsync()
            appScope.launch(Dispatchers.IO) {
                try { securePrefsOrInit().edit(commit = true) { remove(key) } } catch (_: Exception) {}
            }
        } else {
            try { securePrefsOrInit().edit(commit = true) { remove(key) } } catch (_: Exception) {}
        }
    }
    fun clearSession() {
        val keys = StorageKeys.SESSION_KEYS
        keys.forEach { memCache.remove(it) }
        val removeFromSecure: () -> Unit = {
            try {
                securePrefsOrInit().edit(commit = true) {
                    keys.forEach { remove(it) }
                }
            } catch (_: Exception) {}
        }
        if (onMainThread() && !secureReady) {
            warmUpAsync()
            appScope.launch(Dispatchers.IO) { removeFromSecure() }
        } else {
            removeFromSecure()
        }
        try {
            uiPrefs.edit(commit = true) {
                keys.forEach { remove(it) }
            }
        } catch (_: Exception) {}
        try { com.ghassanstore.app.core.security.TokenStore.clearToken() } catch (_: Exception) {}
    }
    private fun isUiOnlyKey(key: String): Boolean = key in UI_ONLY_KEYS
    companion object {
        const val KEY_AUTH_TOKEN = StorageKeys.AUTH_TOKEN
        const val KEY_REFRESH_TOKEN = StorageKeys.REFRESH_TOKEN
        const val KEY_USER_ID = StorageKeys.USER_ID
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
            StorageKeys.DRAFT_CATEGORY_INDEX,
            "active_conversation_id"
        )
        private val CRITICAL_KEYS: Set<String> = setOf(
            StorageKeys.AUTH_TOKEN,
            StorageKeys.REFRESH_TOKEN,
            StorageKeys.USER_ID,
            StorageKeys.PENDING_FCM_TOKEN
        )
        private fun isCriticalKey(key: String): Boolean = key in CRITICAL_KEYS
    }
}
