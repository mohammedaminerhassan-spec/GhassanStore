@file:Suppress("DEPRECATION")
package com.example.core.security
import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.example.core.common.ApplicationScope
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
// Unchecked on purpose: this is a runtime condition (keystore unavailable),
// and Kotlin has no checked exceptions anyway. Declaring it as a checked
// Exception made Mockito refuse to stub it in tests.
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
    // F-02: warm-up runs on the application scope (IO), never on a raw thread
    // and never on the caller's thread. readyDeferred completes when the
    // first preload attempt finishes (successfully or not).
    val readyDeferred = CompletableDeferred<Unit>()
    @Volatile private var secureReady = false
    @Volatile private var secureBrokenUntilMs: Long = 0L
    @Volatile private var encryptedPrefsInstance: SharedPreferences? = null
    private val initLock = Any()
    private val warmupStarted = AtomicBoolean(false)
    // Volatile in-memory mirror of the secure store. Populated by warm-up
    // preload and by every successful put; consulted first on every read so
    // main-thread callers never touch Keystore/EncryptedSharedPreferences.
    private val memCache = ConcurrentHashMap<String, Any>()
    private val migrationAttempted = ConcurrentHashMap.newKeySet<String>()
    fun warmUpAsync() {
        if (!warmupStarted.compareAndSet(false, true)) return
        appScope.launch(Dispatchers.IO) {
            try {
                securePrefsOrInit()
            } catch (_: Exception) {
                // Backoff is recorded inside securePrefsOrInit; next off-main
                // access after the cooldown retries initialization (F-14).
            } finally {
                readyDeferred.complete(Unit)
                // Allow a later warmUpAsync() to retry once the backoff clears.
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
        } catch (_: Exception) { /* cache stays partial; reads fall through */ }
    }
    // F-14: failures are NOT sticky for the process lifetime. A failed init
    // backs off for BROKEN_BACKOFF_MS and the next caller after the cooldown
    // retries from scratch; any success clears the backoff immediately.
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
                    if (attempt < MAX_INIT_RETRIES) Thread.sleep(RETRY_BACKOFF_MS)
                }
            }
            secureBrokenUntilMs = System.currentTimeMillis() + BROKEN_BACKOFF_MS
            android.util.Log.e("SecureStorage", "Encrypted prefs unavailable; backing off ${BROKEN_BACKOFF_MS}ms", last)
            throw SecureStorageUnavailableException("Secure storage unavailable", last)
        }
    }
    private fun removePlaintextCopy(key: String) {
        // F-15: commit(), not apply() — an apply()ed removal can be lost if
        // the process dies before the flush, resurrecting a deleted token
        // through the legacy-migration path below.
        try { uiPrefs.edit().remove(key).commit() } catch (_: Exception) {}
    }
    private fun storeValue(key: String, value: Any, put: (SharedPreferences.Editor) -> Unit) {
        memCache[key] = value
        val critical = isCriticalKey(key)
        val doPut: () -> Boolean = {
            val editor = securePrefsOrInit().edit()
            put(editor)
            if (critical) editor.commit() else { editor.apply(); true }
        }
        if (onMainThread()) {
            // F-02: never block the main thread on Keystore init or disk.
            // The memory cache already holds the value; persist off-main.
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
                // F-14: a single put failure must NOT poison the whole store;
                // callers that catch (TokenStore, refresh) keep the session
                // alive from their own memory cache.
                throw SecureStorageUnavailableException("Secure storage unavailable", e)
            }
            // Non-critical: memory cache (set above) serves this process.
        }
    }
    fun putString(key: String, value: String) {
        if (isUiOnlyKey(key)) {
            uiPrefs.edit().putString(key, value).apply()
            return
        }
        storeValue(key, value) { it.putString(key, value) }
    }
    fun getString(key: String, defaultValue: String? = null): String? =
        getStringSafe(key, defaultValue)
    fun getStringSafe(key: String, defaultValue: String? = null): String? {
        if (isUiOnlyKey(key)) {
            return try { uiPrefs.getString(key, defaultValue) } catch (_: Exception) { defaultValue }
        }
        // F-02 fast path: memory mirror first, on every thread.
        (memCache[key] as? String)?.let { return it }
        if (onMainThread()) {
            // Never init/decrypt on main; serve warm cache or default and
            // kick off warm-up so the next read hits.
            warmUpAsync()
            return defaultValue
        }
        val secure = try {
            securePrefsOrInit()
        } catch (_: Exception) {
            // F-16 fail-closed: no plaintext fallback when secure store is down.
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
        // Legacy plaintext migration, attempted once per key per process:
        // move the value into secure storage, then ALWAYS delete the
        // plaintext copy (F-16). Only a successfully migrated value is served.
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
            uiPrefs.edit().putBoolean(key, value).apply()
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
            uiPrefs.edit().putLong(key, value).apply()
            return
        }
        storeValue(key, value) { it.putLong(key, value) }
    }
    fun putInt(key: String, value: Int) {
        if (isUiOnlyKey(key)) {
            uiPrefs.edit().putInt(key, value).apply()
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
            uiPrefs.edit().putStringSet(key, values).apply()
            return
        }
        storeValue(key, HashSet(values)) { it.putStringSet(key, values) }
    }
    fun getStringSet(key: String, defaultValue: Set<String> = emptySet()): Set<String> {
        if (isUiOnlyKey(key)) {
            // One-time migration for keys promoted to UI-only (SAVED_REELS):
            // values written by older builds live in encrypted prefs. Move
            // them to uiPrefs on first read so upgrading users keep their
            // saved reels instead of silently losing the set. Off-main only:
            // reading secure prefs on main would block (F-02).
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
                            uiPrefs.edit().putStringSet(key, legacy).apply()
                            securePrefsOrInit().edit().remove(key).commit()
                        } catch (_: Exception) { /* retry next launch */ }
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
        // F-15: commit() — apply() can resurrect a deleted token (see
        // removePlaintextCopy). The ui file is tiny; correctness wins.
        removePlaintextCopy(key)
        if (isUiOnlyKey(key)) return
        if (onMainThread() && !secureReady) {
            // Cannot touch Keystore on main; removal lands asynchronously.
            // Real logout paths run on IO (synchronous branch below).
            warmUpAsync()
            appScope.launch(Dispatchers.IO) {
                try { securePrefsOrInit().edit().remove(key).commit() } catch (_: Exception) {}
            }
        } else {
            try { securePrefsOrInit().edit().remove(key).commit() } catch (_: Exception) {}
        }
    }
    fun clearSession() {
        val keys = StorageKeys.SESSION_KEYS
        keys.forEach { memCache.remove(it) }
        val removeFromSecure: () -> Unit = {
            try {
                val ed = securePrefsOrInit().edit()
                keys.forEach { ed.remove(it) }
                ed.commit()
            } catch (_: Exception) {}
        }
        if (onMainThread() && !secureReady) {
            warmUpAsync()
            appScope.launch(Dispatchers.IO) { removeFromSecure() }
        } else {
            removeFromSecure()
        }
        try {
            val ed = uiPrefs.edit()
            keys.forEach { ed.remove(it) }
            ed.commit()
        } catch (_: Exception) {}
        try { com.example.core.security.TokenStore.clearToken() } catch (_: Exception) {}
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
            StorageKeys.DRAFT_CATEGORY_INDEX
        )
        private val CRITICAL_KEYS: Set<String> = setOf(
            StorageKeys.AUTH_TOKEN,
            StorageKeys.REFRESH_TOKEN,
            StorageKeys.USER_ID
        )
        private fun isCriticalKey(key: String): Boolean = key in CRITICAL_KEYS
    }
}
