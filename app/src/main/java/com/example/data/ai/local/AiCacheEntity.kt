package com.example.data.ai.local

import androidx.room.*
import kotlinx.coroutines.flow.Flow

// ══════════════════════════════════════════════════════════
// AI CACHE — Room Entity & DAO
// Stores AI analysis results locally for offline access.
// Cache entries expire after TTL to force re-analysis.
// ══════════════════════════════════════════════════════════

@Entity(
    tableName = "ai_cache",
    indices = [androidx.room.Index("cacheType"), androidx.room.Index("expiresAt")]
)
data class AiCacheEntity(
    @PrimaryKey val cacheKey: String,           // e.g. "analysis_productId" or "ranking_feedHash"
    val cacheType: AiCacheType,
    val jsonPayload: String,                    // serialized result as JSON
    val createdAt: Long = System.currentTimeMillis(),
    val expiresAt: Long,                        // TTL-based expiry
    val version: Int = 1                        // for invalidating old cache formats
) {
    val isExpired: Boolean get() = System.currentTimeMillis() > expiresAt
}

enum class AiCacheType {
    PRODUCT_ANALYSIS,
    RANKING_FEED,
    SEARCH_RESULT,
    RECOMMENDATIONS,
    ANALYTICS_REPORT,
    NOTIFICATIONS,
    AUTOCOMPLETE_SUGGESTIONS,
    VISION_ANALYSIS
}

// ── Cache TTL Constants ───────────────────────────────────
object AiCacheTtl {
    const val PRODUCT_ANALYSIS_MS = 24 * 60 * 60 * 1000L         // 24 hours
    const val RANKING_FEED_MS = 5 * 60 * 1000L                   // 5 minutes (high churn)
    const val SEARCH_RESULT_MS = 2 * 60 * 1000L                  // 2 minutes
    const val RECOMMENDATIONS_MS = 30 * 60 * 1000L               // 30 minutes
    const val ANALYTICS_REPORT_MS = 60 * 60 * 1000L              // 1 hour
    const val NOTIFICATIONS_MS = 15 * 60 * 1000L                 // 15 minutes
    const val AUTOCOMPLETE_MS = 10 * 60 * 1000L                  // 10 minutes
    const val VISION_ANALYSIS_MS = 7 * 24 * 60 * 60 * 1000L     // 7 days (image rarely changes)
}

// ── DAO ───────────────────────────────────────────────────
@Dao
interface AiCacheDao {

    @Query("SELECT * FROM ai_cache WHERE cacheKey = :key AND expiresAt > :now LIMIT 1")
    suspend fun getValidEntry(key: String, now: Long = System.currentTimeMillis()): AiCacheEntity?

    @Query("SELECT * FROM ai_cache WHERE cacheType = :type AND expiresAt > :now")
    fun observeByType(type: AiCacheType, now: Long = System.currentTimeMillis()): Flow<List<AiCacheEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertOrReplace(entry: AiCacheEntity)

    @Query("DELETE FROM ai_cache WHERE cacheKey = :key")
    suspend fun deleteByKey(key: String)

    @Query("DELETE FROM ai_cache WHERE cacheType = :type")
    suspend fun deleteByType(type: AiCacheType)

    @Query("DELETE FROM ai_cache WHERE expiresAt <= :now")
    suspend fun pruneExpired(now: Long = System.currentTimeMillis())

    @Query("DELETE FROM ai_cache")
    suspend fun clearAll()

    @Query("SELECT COUNT(*) FROM ai_cache WHERE expiresAt > :now")
    suspend fun countValid(now: Long = System.currentTimeMillis()): Int

    @Query("SELECT SUM(LENGTH(jsonPayload)) FROM ai_cache")
    suspend fun totalCacheSizeBytes(): Long?
}
