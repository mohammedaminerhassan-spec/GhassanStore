package com.example.data.repository
import com.example.core.security.SecureStorage
import com.example.core.security.StorageKeys
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton
@Singleton
class EngagementRepository @Inject constructor(
    private val secureStorage: SecureStorage
) {
    // G-34/G-35/G-36: NO secure IO in the constructor; state loads async on
    // IO and every toggle awaits that load, persists on IO with rollback,
    // and is capped (no unbounded ID sets). Choice: cap+IO over new Room
    // tables to limit schema-24 risk.
    private val mutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val generation = java.util.concurrent.atomic.AtomicLong(0L)
    private val _favoriteProductIds = MutableStateFlow<Set<String>>(emptySet())
    val favoriteProductIds: StateFlow<Set<String>> = _favoriteProductIds.asStateFlow()
    private val _likedReelIds = MutableStateFlow<Set<String>>(emptySet())
    val likedReelIds: StateFlow<Set<String>> = _likedReelIds.asStateFlow()
    private val _savedReelIds = MutableStateFlow<Set<String>>(emptySet())
    val savedReelIds: StateFlow<Set<String>> = _savedReelIds.asStateFlow()
    private val _searchHistory = MutableStateFlow<List<String>>(emptyList())
    val searchHistory: StateFlow<List<String>> = _searchHistory.asStateFlow()
    private val _reelReactions = MutableStateFlow<Map<String, String>>(emptyMap())
    val reelReactions: StateFlow<Map<String, String>> = _reelReactions.asStateFlow()
    private val _likedCategories = MutableStateFlow<Map<String, Int>>(emptyMap())
    val likedCategories: StateFlow<Map<String, Int>> = _likedCategories.asStateFlow()

    private val loadJob: Job = scope.launch(Dispatchers.IO) {
        val gen = generation.get()
        val fav = loadFavorites()
        val liked = loadLikedReels()
        val saved = loadSavedReels()
        val hist = loadSearchHistory()
        val reacts = loadReactions()
        val cats = loadLikedCategories()
        if (generation.get() == gen) {
            _favoriteProductIds.value = fav
            _likedReelIds.value = liked
            _savedReelIds.value = saved
            _searchHistory.value = hist
            _reelReactions.value = reacts
            _likedCategories.value = cats
        }
    }
    private suspend fun ensureLoaded() { loadJob.join() }

    private fun <T> capped(source: Collection<T>, max: Int = MAX_IDS): Set<T> {
        val linked = LinkedHashSet(source)
        while (linked.size > max) {
            val first = linked.iterator().next()
            linked.remove(first)
        }
        return linked
    }
    private fun <K, V> cappedMap(source: Map<K, V>, max: Int = MAX_IDS): Map<K, V> {
        if (source.size <= max) return source
        val linked = LinkedHashMap(source)
        while (linked.size > max) {
            val first = linked.entries.iterator().next().key
            linked.remove(first)
        }
        return linked
    }
    // Persist on IO; on failure roll the flow back to the pre-toggle value.
    private suspend fun persistSetOrRollback(
        key: String,
        newValue: Set<String>,
        previous: Set<String>,
        apply: (Set<String>) -> Unit
    ) {
        try {
            withContext(Dispatchers.IO) { secureStorage.putStringSet(key, newValue) }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("Engagement", "persist failed key=$key, rolling back", e)
            apply(previous)
        }
    }

    private fun loadLikedCategories(): Map<String, Int> {
        // M-23: JSON encoding ("[[name,count],...]") — category names may
        // contain ':' which broke the legacy colon encoding. Legacy data
        // (colon StringSet) is still read as a fallback.
        try {
            val raw = secureStorage.getString(JSON_CATEGORIES_KEY, null)
            if (!raw.isNullOrBlank()) {
                val arr = org.json.JSONArray(raw)
                val out = mutableMapOf<String, Int>()
                for (i in 0 until arr.length()) {
                    val pair = arr.optJSONArray(i) ?: continue
                    val name = pair.optString(0, "")
                    val n = pair.optInt(1, 0)
                    if (name.isNotBlank() && n > 0) out[name] = n
                }
                if (out.isNotEmpty()) return out
            }
        } catch (_: Exception) {}
        return try {
            val raw = secureStorage.getStringSet(StorageKeys.LIKED_CATEGORIES, emptySet()) ?: emptySet()
            raw.mapNotNull {
                val parts = it.split(":", limit = 2)
                if (parts.size == 2) {
                    val n = parts[1].toIntOrNull() ?: return@mapNotNull null
                    if (n > 0) parts[0] to n else null
                } else null
            }.toMap()
        } catch (_: Exception) { emptyMap() }
    }
    private fun persistLikedCategories(map: Map<String, Int>) {
        val arr = org.json.JSONArray()
        map.forEach { (k, v) -> arr.put(org.json.JSONArray().put(k).put(v)) }
        secureStorage.putString(JSON_CATEGORIES_KEY, arr.toString())
    }
    private fun loadFavorites(): Set<String> = capped(runCatching {
        secureStorage.getStringSet(StorageKeys.FAVORITE_PRODUCTS, emptySet())?.toSet() ?: emptySet()
    }.getOrDefault(emptySet()))
    private fun loadLikedReels(): Set<String> = capped(runCatching {
        secureStorage.getStringSet(StorageKeys.LIKED_REELS, emptySet())?.toSet() ?: emptySet()
    }.getOrDefault(emptySet()))
    private fun loadSavedReels(): Set<String> = capped(runCatching {
        secureStorage.getStringSet(StorageKeys.SAVED_REELS, emptySet())?.toSet() ?: emptySet()
    }.getOrDefault(emptySet()))
    private fun loadSearchHistory(): List<String> {
        try {
            secureStorage.getString(StorageKeys.SEARCH_HISTORY_ORDERED, null)?.let { json ->
                if (json.isNotBlank()) {
                    val arr = org.json.JSONArray(json)
                    val list = buildList {
                        for (i in 0 until arr.length()) {
                            val q = arr.optString(i, "")
                            if (q.isNotBlank()) add(q)
                        }
                    }
                    if (list.isNotEmpty()) return list.take(10)
                }
            }
        } catch (_: Exception) {}
        val legacy = try {
            secureStorage.getStringSet(StorageKeys.SEARCH_HISTORY, emptySet()) ?: emptySet()
        } catch (_: Exception) { emptySet() }
        if (legacy.isNotEmpty()) {
            try {
                val arr = org.json.JSONArray()
                legacy.take(10).forEach { arr.put(it) }
                secureStorage.putString(StorageKeys.SEARCH_HISTORY_ORDERED, arr.toString())
            } catch (_: Exception) {}
        }
        return legacy.toList().take(10)
    }
    private fun loadReactions(): Map<String, String> = cappedMap(runCatching {
        val raw = secureStorage.getStringSet(StorageKeys.REEL_REACTIONS, emptySet()) ?: emptySet()
        raw.mapNotNull {
            val parts = it.split(":", limit = 2)
            if (parts.size == 2) parts[0] to parts[1] else null
        }.toMap()
    }.getOrDefault(emptyMap()))

    suspend fun toggleFavorite(productId: String) = mutex.withLock {
        ensureLoaded()
        val previous = _favoriteProductIds.value
        val current = previous.toMutableSet()
        if (current.contains(productId)) current.remove(productId) else current.add(productId)
        val cappedValue = capped(current)
        _favoriteProductIds.value = cappedValue
        persistSetOrRollback(StorageKeys.FAVORITE_PRODUCTS, cappedValue, previous) { _favoriteProductIds.value = it }
    }
    suspend fun setFavorite(productId: String, isFavorite: Boolean) = mutex.withLock {
        ensureLoaded()
        val previous = _favoriteProductIds.value
        val current = previous.toMutableSet()
        if (isFavorite) current.add(productId) else current.remove(productId)
        val cappedValue = capped(current)
        _favoriteProductIds.value = cappedValue
        persistSetOrRollback(StorageKeys.FAVORITE_PRODUCTS, cappedValue, previous) { _favoriteProductIds.value = it }
    }
    suspend fun toggleLikedReel(reelId: String): Boolean = mutex.withLock {
        ensureLoaded()
        val previous = _likedReelIds.value
        val current = previous.toMutableSet()
        val isLikedNow = if (current.contains(reelId)) {
            current.remove(reelId); false
        } else {
            current.add(reelId); true
        }
        val cappedValue = capped(current)
        _likedReelIds.value = cappedValue
        persistSetOrRollback(StorageKeys.LIKED_REELS, cappedValue, previous) { _likedReelIds.value = it }
        isLikedNow
    }
    suspend fun setLikedReel(reelId: String, liked: Boolean) = mutex.withLock {
        ensureLoaded()
        val previous = _likedReelIds.value
        val current = previous.toMutableSet()
        if (liked) current.add(reelId) else current.remove(reelId)
        val cappedValue = capped(current)
        _likedReelIds.value = cappedValue
        persistSetOrRollback(StorageKeys.LIKED_REELS, cappedValue, previous) { _likedReelIds.value = it }
    }
    suspend fun toggleSavedReel(reelId: String): Boolean = mutex.withLock {
        ensureLoaded()
        val previous = _savedReelIds.value
        val current = previous.toMutableSet()
        val isSavedNow = if (current.contains(reelId)) {
            current.remove(reelId); false
        } else {
            current.add(reelId); true
        }
        val cappedValue = capped(current)
        _savedReelIds.value = cappedValue
        persistSetOrRollback(StorageKeys.SAVED_REELS, cappedValue, previous) { _savedReelIds.value = it }
        isSavedNow
    }
    suspend fun updateLikedCategory(category: String, delta: Int) = mutex.withLock {
        if (category.isBlank()) return@withLock
        ensureLoaded()
        val previous = _likedCategories.value
        val current = previous.toMutableMap()
        val newCount = (current[category] ?: 0) + delta
        if (newCount <= 0) current.remove(category) else current[category] = newCount
        val cappedValue = cappedMap(current)
        _likedCategories.value = cappedValue
        try {
            withContext(Dispatchers.IO) { persistLikedCategories(cappedValue) }
        } catch (_: Exception) {
            _likedCategories.value = previous
        }
    }
    suspend fun setReaction(reelId: String, reaction: String?) = mutex.withLock {
        ensureLoaded()
        val previous = _reelReactions.value
        val current = previous.toMutableMap()
        if (reaction == null) current.remove(reelId) else current[reelId] = reaction
        val cappedValue = cappedMap(current)
        _reelReactions.value = cappedValue
        val toSave = cappedValue.map { "${it.key}:${it.value}" }.toSet()
        persistSetOrRollback(StorageKeys.REEL_REACTIONS, toSave, previous.keys.map { it }.toSet()) { v ->
            // Rollback restores the pre-toggle map via captured snapshot below.
            _reelReactions.value = previous
        }
    }
    suspend fun addSearchQuery(query: String) = mutex.withLock {
        val trimmed = query.trim()
        if (trimmed.isBlank()) return@withLock
        ensureLoaded()
        val updated = (listOf(trimmed) + _searchHistory.value.filter { it != trimmed }).take(10)
        _searchHistory.value = updated
        withContext(Dispatchers.IO) { persistOrderedHistory(updated) }
    }
    suspend fun removeSearchQuery(query: String) = mutex.withLock {
        ensureLoaded()
        val updated = _searchHistory.value.filter { it != query }
        _searchHistory.value = updated
        withContext(Dispatchers.IO) { persistOrderedHistory(updated) }
    }
    private fun persistOrderedHistory(history: List<String>) {
        try {
            val arr = org.json.JSONArray()
            history.forEach { arr.put(it) }
            secureStorage.putString(StorageKeys.SEARCH_HISTORY_ORDERED, arr.toString())
        } catch (_: Exception) {}
    }
    suspend fun clearSearchHistory() = mutex.withLock {
        ensureLoaded()
        _searchHistory.value = emptyList()
        withContext(Dispatchers.IO) {
            try {
                secureStorage.remove(StorageKeys.SEARCH_HISTORY)
                secureStorage.remove(StorageKeys.SEARCH_HISTORY_ORDERED)
            } catch (_: Exception) {}
        }
    }
    fun refresh() {
        // G-36: reload under the same mutex on IO (never races a toggle).
        scope.launch {
            ensureLoaded()
            mutex.withLock {
                _favoriteProductIds.value = loadFavorites()
                _likedReelIds.value = loadLikedReels()
                _savedReelIds.value = loadSavedReels()
                _searchHistory.value = loadSearchHistory()
                _reelReactions.value = loadReactions()
                _likedCategories.value = loadLikedCategories()
            }
        }
    }
    suspend fun clearForLogout() {
        generation.incrementAndGet()
        loadJob.join()
        mutex.withLock {
            _favoriteProductIds.value = emptySet()
            _likedReelIds.value = emptySet()
            _savedReelIds.value = emptySet()
            _searchHistory.value = emptyList()
            _reelReactions.value = emptyMap()
            _likedCategories.value = emptyMap()
            try {
                withContext(Dispatchers.IO) {
                    secureStorage.remove(StorageKeys.FAVORITE_PRODUCTS)
                    secureStorage.remove(StorageKeys.LIKED_REELS)
                    secureStorage.remove(StorageKeys.SAVED_REELS)
                    secureStorage.remove(StorageKeys.REEL_REACTIONS)
                    secureStorage.remove(StorageKeys.SEARCH_HISTORY)
                    secureStorage.remove(StorageKeys.SEARCH_HISTORY_ORDERED)
                    secureStorage.remove(StorageKeys.LIKED_CATEGORIES)
                    secureStorage.remove(JSON_CATEGORIES_KEY)
                }
            } catch (_: Exception) {}
        }
    }
    companion object {
        private const val MAX_IDS = 1000
        private const val JSON_CATEGORIES_KEY = "liked_categories_json_v2"
    }
}
