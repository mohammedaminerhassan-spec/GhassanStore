package com.example.data.repository
import com.example.core.security.SecureStorage
import com.example.core.security.StorageKeys
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton
@Singleton
class EngagementRepository @Inject constructor(
    private val secureStorage: SecureStorage
) {
    private val mutex = Mutex()
    private val _favoriteProductIds = MutableStateFlow(loadFavorites())
    val favoriteProductIds: StateFlow<Set<String>> = _favoriteProductIds.asStateFlow()
    private val _likedReelIds = MutableStateFlow(loadLikedReels())
    val likedReelIds: StateFlow<Set<String>> = _likedReelIds.asStateFlow()
    private val _savedReelIds = MutableStateFlow(loadSavedReels())
    val savedReelIds: StateFlow<Set<String>> = _savedReelIds.asStateFlow()
    private val _searchHistory = MutableStateFlow(loadSearchHistory())
    val searchHistory: StateFlow<List<String>> = _searchHistory.asStateFlow()
    private val _reelReactions = MutableStateFlow(loadReactions())
    val reelReactions: StateFlow<Map<String, String>> = _reelReactions.asStateFlow()
    private val _likedCategories = MutableStateFlow(loadLikedCategories())
    val likedCategories: StateFlow<Map<String, Int>> = _likedCategories.asStateFlow()
    private fun loadLikedCategories(): Map<String, Int> {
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
    private fun loadFavorites(): Set<String> =
        secureStorage.getStringSet(StorageKeys.FAVORITE_PRODUCTS, emptySet())?.toSet() ?: emptySet()
    private fun loadLikedReels(): Set<String> =
        secureStorage.getStringSet(StorageKeys.LIKED_REELS, emptySet())?.toSet() ?: emptySet()
    private fun loadSavedReels(): Set<String> =
        secureStorage.getStringSet(StorageKeys.SAVED_REELS, emptySet())?.toSet() ?: emptySet()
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
    private fun loadReactions(): Map<String, String> {
        val raw = secureStorage.getStringSet(StorageKeys.REEL_REACTIONS, emptySet()) ?: emptySet()
        return raw.mapNotNull {
            val parts = it.split(":", limit = 2)
            if (parts.size == 2) parts[0] to parts[1] else null
        }.toMap()
    }
    suspend fun toggleFavorite(productId: String) = mutex.withLock {
        val current = _favoriteProductIds.value.toMutableSet()
        if (current.contains(productId)) current.remove(productId) else current.add(productId)
        _favoriteProductIds.value = current.toSet()
        secureStorage.putStringSet(StorageKeys.FAVORITE_PRODUCTS, current)
    }
    suspend fun setFavorite(productId: String, isFavorite: Boolean) = mutex.withLock {
        val current = _favoriteProductIds.value.toMutableSet()
        if (isFavorite) current.add(productId) else current.remove(productId)
        _favoriteProductIds.value = current.toSet()
        secureStorage.putStringSet(StorageKeys.FAVORITE_PRODUCTS, current)
    }
    suspend fun toggleLikedReel(reelId: String): Boolean = mutex.withLock {
        val current = _likedReelIds.value.toMutableSet()
        val isLikedNow = if (current.contains(reelId)) {
            current.remove(reelId); false
        } else {
            current.add(reelId); true
        }
        _likedReelIds.value = current.toSet()
        secureStorage.putStringSet(StorageKeys.LIKED_REELS, current)
        isLikedNow
    }
    // H5: absolute setter for optimistic-toggle rollback (single likes truth).
    suspend fun setLikedReel(reelId: String, liked: Boolean) = mutex.withLock {
        val current = _likedReelIds.value.toMutableSet()
        if (liked) current.add(reelId) else current.remove(reelId)
        _likedReelIds.value = current.toSet()
        secureStorage.putStringSet(StorageKeys.LIKED_REELS, current)
    }
    suspend fun toggleSavedReel(reelId: String): Boolean = mutex.withLock {
        val current = _savedReelIds.value.toMutableSet()
        val isSavedNow = if (current.contains(reelId)) {
            current.remove(reelId); false
        } else {
            current.add(reelId); true
        }
        _savedReelIds.value = current.toSet()
        secureStorage.putStringSet(StorageKeys.SAVED_REELS, current)
        isSavedNow
    }
    suspend fun updateLikedCategory(category: String, delta: Int) = mutex.withLock {
        if (category.isBlank()) return@withLock
        val current = _likedCategories.value.toMutableMap()
        val newCount = (current[category] ?: 0) + delta
        if (newCount <= 0) current.remove(category) else current[category] = newCount
        _likedCategories.value = current.toMap()
        try {
            val raw = current.map { "${it.key}:${it.value}" }.toSet()
            secureStorage.putStringSet(StorageKeys.LIKED_CATEGORIES, raw)
        } catch (_: Exception) {}
    }
    suspend fun setReaction(reelId: String, reaction: String?) = mutex.withLock {
        val current = _reelReactions.value.toMutableMap()
        if (reaction == null) current.remove(reelId) else current[reelId] = reaction
        _reelReactions.value = current.toMap()
        val toSave = current.map { "${it.key}:${it.value}" }.toSet()
        secureStorage.putStringSet(StorageKeys.REEL_REACTIONS, toSave)
    }
    suspend fun addSearchQuery(query: String) = mutex.withLock {
        val trimmed = query.trim()
        if (trimmed.isBlank()) return@withLock
        val updated = (listOf(trimmed) + _searchHistory.value.filter { it != trimmed }).take(10)
        _searchHistory.value = updated
        persistOrderedHistory(updated)
    }
    suspend fun removeSearchQuery(query: String) = mutex.withLock {
        val updated = _searchHistory.value.filter { it != query }
        _searchHistory.value = updated
        persistOrderedHistory(updated)
    }
    private fun persistOrderedHistory(history: List<String>) {
        try {
            val arr = org.json.JSONArray()
            history.forEach { arr.put(it) }
            secureStorage.putString(StorageKeys.SEARCH_HISTORY_ORDERED, arr.toString())
        } catch (_: Exception) {}
    }
    suspend fun clearSearchHistory() = mutex.withLock {
        _searchHistory.value = emptyList()
        secureStorage.remove(StorageKeys.SEARCH_HISTORY)
        secureStorage.remove(StorageKeys.SEARCH_HISTORY_ORDERED)
    }
    fun refresh() {
        _favoriteProductIds.value = loadFavorites()
        _likedReelIds.value = loadLikedReels()
        _savedReelIds.value = loadSavedReels()
        _searchHistory.value = loadSearchHistory()
        _reelReactions.value = loadReactions()
        _likedCategories.value = loadLikedCategories()
    }
    fun clearForLogout() {
        _favoriteProductIds.value = emptySet()
        _likedReelIds.value = emptySet()
        _savedReelIds.value = emptySet()
        _searchHistory.value = emptyList()
        _reelReactions.value = emptyMap()
        _likedCategories.value = emptyMap()
        try {
            secureStorage.remove(StorageKeys.FAVORITE_PRODUCTS)
            secureStorage.remove(StorageKeys.LIKED_REELS)
            secureStorage.remove(StorageKeys.SAVED_REELS)
            secureStorage.remove(StorageKeys.REEL_REACTIONS)
            secureStorage.remove(StorageKeys.SEARCH_HISTORY)
            secureStorage.remove(StorageKeys.SEARCH_HISTORY_ORDERED)
            secureStorage.remove(StorageKeys.LIKED_CATEGORIES)
        } catch (_: Exception) {}
    }
}
