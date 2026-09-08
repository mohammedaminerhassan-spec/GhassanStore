package com.example.domain.model.ai

import com.squareup.moshi.JsonClass

// ══════════════════════════════════════════════════════════
// SEARCH RESULT — Domain Model
// Semantic search result with relevance scoring and highlights.
// ══════════════════════════════════════════════════════════

@JsonClass(generateAdapter = true)
data class SearchResult(
    val query: String,
    val correctedQuery: String?,          // if typo was corrected
    val detectedLanguage: SearchLanguage,
    val totalResults: Int,
    val page: Int,
    val pageSize: Int,
    val hasNextPage: Boolean,
    val results: List<ProductSearchHit>,
    val suggestions: List<SearchSuggestion>,  // autocomplete suggestions
    val relatedSearches: List<String>,
    val searchDurationMs: Long
)

@JsonClass(generateAdapter = true)
data class ProductSearchHit(
    val productId: String,
    val title: String,
    val description: String,
    val category: String,
    val price: Double,
    val currency: String,
    val logoUri: String,
    val merchantName: String,
    val relevanceScore: Float,           // 0.0..1.0
    val matchedTokens: List<String>,     // which words matched
    val highlights: Map<String, String>, // field -> highlighted snippet
    val rankingScore: Float              // combined relevance + AI ranking
)

@JsonClass(generateAdapter = true)
data class SearchSuggestion(
    val text: String,
    val type: SuggestionType,
    val score: Float,                    // confidence of suggestion
    val productCount: Int?               // how many products match
)

enum class SuggestionType {
    AUTOCOMPLETE,        // complete the current query
    CORRECTION,          // typo correction
    SYNONYM,             // alternative term
    RELATED,             // related search term
    TRENDING             // currently trending search
}

enum class SearchLanguage { ARABIC, FRENCH, ENGLISH, DARIJA, MIXED, UNKNOWN }

// ══════════════════════════════════════════════════════════
// SEMANTIC SEARCH CONFIG
// ══════════════════════════════════════════════════════════

data class SemanticSearchRequest(
    val query: String,
    val page: Int = 0,
    val pageSize: Int = 20,
    val categoryFilter: String? = null,
    val minPrice: Double? = null,
    val maxPrice: Double? = null,
    val sortBy: SearchSortBy = SearchSortBy.RELEVANCE,
    val enableTypoCorrection: Boolean = true,
    val enableSynonyms: Boolean = true,
    val enableAutocomplete: Boolean = true
)

enum class SearchSortBy {
    RELEVANCE, PRICE_ASC, PRICE_DESC, NEWEST, HIGHEST_RATED, TRENDING
}

// ── Arabic/Darija synonym map (expandable) ────────────────
object SearchSynonymMap {
    val synonyms: Map<String, List<String>> = mapOf(
        "تلفون" to listOf("هاتف", "موبايل", "جوال", "phone", "smartphone"),
        "هاتف" to listOf("تلفون", "موبايل", "جوال"),
        "سيارة" to listOf("طوموبيل", "voiture", "car", "automobile"),
        "ملابس" to listOf("حوايج", "فرنية", "vêtements", "clothes", "fashion"),
        "بيت" to listOf("دار", "منزل", "maison", "house", "appartement"),
        "رخيص" to listOf("بسهل", "bon marché", "cheap", "affordable"),
        "جديد" to listOf("جديدة", "nouveau", "new"),
        "كومبيوتر" to listOf("حاسوب", "لابتوب", "ordinateur", "laptop", "computer"),
        "تلفزيون" to listOf("télévision", "tv", "شاشة"),
        "phone" to listOf("تلفون", "هاتف", "موبايل", "smartphone"),
        "car" to listOf("سيارة", "طوموبيل", "voiture"),
        "clothes" to listOf("ملابس", "حوايج", "vêtements"),
    )

    fun expand(query: String): List<String> {
        val terms = mutableListOf(query)
        synonyms.forEach { (key, values) ->
            if (query.contains(key, ignoreCase = true)) {
                terms.addAll(values)
            }
            values.forEach { v ->
                if (query.contains(v, ignoreCase = true)) {
                    terms.add(key)
                    terms.addAll(values.filter { it != v })
                }
            }
        }
        return terms.distinct()
    }
}
