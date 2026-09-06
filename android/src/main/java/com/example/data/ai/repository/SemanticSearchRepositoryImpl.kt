package com.example.data.ai.repository

import android.util.Log
import com.example.data.ai.dto.SearchRequestDto
import com.example.data.ai.local.AiCacheDao
import com.example.data.ai.local.AiCacheEntity
import com.example.data.ai.local.AiCacheTtl
import com.example.data.ai.local.AiCacheType
import com.example.data.ai.remote.AiApiService
import com.example.data.database.ProductEntity
import javax.inject.Inject
import com.example.domain.model.ai.*
import com.example.domain.repository.ai.ISemanticSearchRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

// ══════════════════════════════════════════════════════════
// SEMANTIC SEARCH REPOSITORY — Implementation
// Primary: C++ Drogon + PostgreSQL full-text search
// Fallback: Local in-memory search with trigram-like scoring
// ══════════════════════════════════════════════════════════

class SemanticSearchRepositoryImpl(
    private val cacheDao: AiCacheDao,
    private val aiApiService: AiApiService,
    private val localProductsProvider: suspend () -> List<ProductEntity>
) : ISemanticSearchRepository {

    private val TAG = "SemanticSearchRepo"

    // In-memory search history (backed by cache)
    private val _searchHistory = MutableStateFlow<List<String>>(emptyList())

    override suspend fun search(request: SemanticSearchRequest): Result<SearchResult> {
        return try {
            // Try backend search first
            val backendResult = tryBackendSearch(request)
            if (backendResult != null) return Result.success(backendResult)

            // Fallback: local fuzzy search
            Result.success(localFuzzySearch(request))
        } catch (e: Exception) {
            Log.e(TAG, "Search error", e)
            Result.failure(e)
        }
    }

    override suspend fun getAutocompleteSuggestions(query: String, limit: Int): List<SearchSuggestion> {
        return try {
            val response = aiApiService.autocomplete(query, limit)
            if (response.isSuccessful) {
                response.body()?.map { dto ->
                    SearchSuggestion(
                        text = dto.text,
                        type = SuggestionType.values().firstOrNull { it.name == dto.type } ?: SuggestionType.AUTOCOMPLETE,
                        score = dto.score,
                        productCount = dto.product_count
                    )
                } ?: generateLocalSuggestions(query)
            } else generateLocalSuggestions(query)
        } catch (e: Exception) {
            generateLocalSuggestions(query)
        }
    }

    override fun observeSearchHistory(): Flow<List<String>> = _searchHistory.asStateFlow()

    override suspend fun saveSearchToHistory(query: String) {
        val current = _searchHistory.value.toMutableList()
        current.remove(query)
        current.add(0, query)
        _searchHistory.value = current.take(20)  // keep last 20
    }

    override suspend fun clearSearchHistory() { _searchHistory.value = emptyList() }

    override suspend fun getTrendingSearches(limit: Int): List<String> {
        return try {
            val response = aiApiService.getTrending(limit)
            if (response.isSuccessful) response.body() ?: defaultTrending()
            else defaultTrending()
        } catch (e: Exception) {
            defaultTrending()
        }
    }

    // ── Private Helpers ───────────────────────────────────

    private suspend fun tryBackendSearch(request: SemanticSearchRequest): SearchResult? {
        return try {
            val dto = SearchRequestDto(
                query = request.query,
                page = request.page,
                page_size = request.pageSize,
                category = request.categoryFilter,
                min_price = request.minPrice,
                max_price = request.maxPrice,
                sort_by = request.sortBy.name,
                typo_correction = request.enableTypoCorrection,
                synonyms = request.enableSynonyms,
                lang = "auto"
            )
            val response = aiApiService.search(dto)
            if (response.isSuccessful) {
                response.body()?.let { body ->
                    SearchResult(
                        query = body.query,
                        correctedQuery = body.corrected_query,
                        detectedLanguage = SearchLanguage.values().firstOrNull {
                            it.name == body.detected_language
                        } ?: SearchLanguage.UNKNOWN,
                        totalResults = body.total_results,
                        page = body.page,
                        pageSize = body.page_size,
                        hasNextPage = body.has_next_page,
                        results = body.results.map { hit ->
                            ProductSearchHit(
                                productId = hit.product_id,
                                title = hit.title,
                                description = hit.description,
                                category = hit.category,
                                price = hit.price,
                                currency = hit.currency,
                                logoUri = hit.logo_uri,
                                merchantName = hit.merchant_name,
                                relevanceScore = hit.relevance_score,
                                matchedTokens = hit.matched_tokens,
                                highlights = emptyMap(),
                                rankingScore = hit.ranking_score
                            )
                        },
                        suggestions = body.suggestions.map { s ->
                            SearchSuggestion(
                                text = s.text,
                                type = SuggestionType.values().firstOrNull { it.name == s.type } ?: SuggestionType.AUTOCOMPLETE,
                                score = s.score,
                                productCount = s.product_count
                            )
                        },
                        relatedSearches = body.related_searches,
                        searchDurationMs = body.search_duration_ms
                    )
                }
            } else null
        } catch (e: Exception) {
            Log.w(TAG, "Backend search unavailable: ${e.message}")
            null
        }
    }

    /**
     * Local fuzzy search over in-memory product list.
     * Uses token overlap + substring scoring.
     */
    private suspend fun localFuzzySearch(request: SemanticSearchRequest): SearchResult {
        val startMs = System.currentTimeMillis()
        val query = request.query.lowercase().trim()
        val synonymExpanded = SearchSynonymMap.expand(query)

        val products = localProductsProvider()
        val hits = products
            .filter { product ->
                // Apply category filter if set
                request.categoryFilter == null || product.category == request.categoryFilter
            }
            .filter { product ->
                request.minPrice == null || product.price >= request.minPrice
            }
            .filter { product ->
                request.maxPrice == null || product.price <= request.maxPrice
            }
            .map { product ->
                val titleLower = product.title.lowercase()
                val descLower = product.description.lowercase()
                val catLower = product.category.lowercase()

                // Score = weighted token matches
                var score = 0f
                synonymExpanded.forEach { term ->
                    if (titleLower.contains(term)) score += 0.5f
                    if (descLower.contains(term)) score += 0.2f
                    if (catLower.contains(term)) score += 0.3f
                }
                // Exact match bonus
                if (titleLower == query) score += 1.0f
                if (titleLower.startsWith(query)) score += 0.5f

                Pair(product, score.coerceIn(0f, 1f))
            }
            .filter { (_, score) -> score > 0f }
            .let { scored ->
                // Root-cause fix: local fallback ignored sortBy (always
                // relevance). Honor the requested ordering locally too.
                when (request.sortBy) {
                    com.example.domain.model.ai.SearchSortBy.PRICE_ASC ->
                        scored.sortedBy { (p, _) -> p.price }
                    com.example.domain.model.ai.SearchSortBy.PRICE_DESC ->
                        scored.sortedByDescending { (p, _) -> p.price }
                    com.example.domain.model.ai.SearchSortBy.NEWEST ->
                        scored.sortedByDescending { (p, _) -> p.dateAdded }
                    com.example.domain.model.ai.SearchSortBy.HIGHEST_RATED ->
                        scored.sortedByDescending { (p, _) -> p.rating }
                    com.example.domain.model.ai.SearchSortBy.TRENDING ->
                        scored.sortedByDescending { (p, _) -> p.likes }
                    else -> scored.sortedByDescending { (_, s) -> s }
                }
            }

        val paged = hits.drop(request.page * request.pageSize).take(request.pageSize)

        return SearchResult(
            query = request.query,
            correctedQuery = null,
            detectedLanguage = SearchLanguage.MIXED,
            totalResults = hits.size,
            page = request.page,
            pageSize = request.pageSize,
            hasNextPage = hits.size > (request.page + 1) * request.pageSize,
            results = paged.map { (product, score) ->
                ProductSearchHit(
                    productId = product.id,
                    title = product.title,
                    description = product.description,
                    category = product.category,
                    price = product.price,
                    currency = product.currency,
                    logoUri = product.logoUri,
                    merchantName = product.merchantName,
                    relevanceScore = score,
                    matchedTokens = listOf(query),
                    highlights = mapOf("title" to product.title),
                    rankingScore = score
                )
            },
            suggestions = generateLocalSuggestions(query),
            relatedSearches = emptyList(),
            searchDurationMs = System.currentTimeMillis() - startMs
        )
    }

    private fun generateLocalSuggestions(query: String): List<SearchSuggestion> {
        val synonyms = SearchSynonymMap.expand(query)
        return synonyms.drop(1).take(3).map { synonym ->
            SearchSuggestion(text = synonym, type = SuggestionType.SYNONYM, score = 0.7f, productCount = null)
        }
    }

    private fun defaultTrending() = listOf(
        "هاتف", "سيارة", "ملابس", "إلكترونيات", "منزل", "laptop", "phone", "vêtements"
    )
}
