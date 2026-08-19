package com.example.domain.usecase.ai

import com.example.domain.model.ai.SearchResult
import com.example.domain.model.ai.SearchSuggestion
import com.example.domain.model.ai.SemanticSearchRequest
import com.example.domain.model.ai.SearchSynonymMap
import com.example.domain.repository.ai.ISemanticSearchRepository
import javax.inject.Inject

// ══════════════════════════════════════════════════════════
// SEMANTIC SEARCH USE CASE
// Handles multilingual search: Arabic, Darija, French, English
// with typo correction, synonym expansion, and autocomplete.
// ══════════════════════════════════════════════════════════

class SemanticSearchUseCase @Inject constructor(
    private val repository: ISemanticSearchRepository
) {

    /**
     * Perform a full semantic search with query normalization,
     * language detection, synonym expansion, and ranking.
     */
    suspend operator fun invoke(request: SemanticSearchRequest): Result<SearchResult> {
        val normalizedRequest = request.copy(
            query = normalizeQuery(request.query)
        )
        val result = repository.search(normalizedRequest)
        // Save to history on success
        result.onSuccess { repository.saveSearchToHistory(request.query) }
        return result
    }

    /**
     * Get fast autocomplete suggestions (typically < 100ms).
     */
    suspend fun autocomplete(query: String): List<SearchSuggestion> {
        if (query.isBlank() || query.length < 2) return emptyList()
        return repository.getAutocompleteSuggestions(normalizeQuery(query))
    }

    /** Get trending search terms on the platform */
    suspend fun getTrending(limit: Int = 10): List<String> =
        repository.getTrendingSearches(limit)

    /** Get user's personal search history */
    fun getHistory() = repository.observeSearchHistory()

    suspend fun clearHistory() = repository.clearSearchHistory()

    // ── Query Normalization ───────────────────────────────

    private fun normalizeQuery(query: String): String {
        return query
            .trim()
            .lowercase()
            // Normalize Arabic forms
            .replace("أ", "ا").replace("إ", "ا").replace("آ", "ا")
            .replace("ة", "ه")
            .replace("ى", "ي")
            // Remove extra spaces
            .replace(Regex("\\s+"), " ")
    }

    /**
     * Detect the likely language of a query.
     * Used to select the correct search index.
     */
    fun detectLanguage(query: String): com.example.domain.model.ai.SearchLanguage {
        val arabicPattern = Regex("[\\u0600-\\u06FF]")
        val frenchPattern = Regex("[àâçéèêëîïôùûüÿœæ]", RegexOption.IGNORE_CASE)
        val hasArabic = arabicPattern.containsMatchIn(query)
        val hasFrench = frenchPattern.containsMatchIn(query)
        val hasLatin = Regex("[a-zA-Z]").containsMatchIn(query)

        return when {
            hasArabic && !hasFrench && !hasLatin -> com.example.domain.model.ai.SearchLanguage.ARABIC
            hasArabic && hasLatin -> com.example.domain.model.ai.SearchLanguage.DARIJA
            hasFrench -> com.example.domain.model.ai.SearchLanguage.FRENCH
            hasLatin -> com.example.domain.model.ai.SearchLanguage.ENGLISH
            else -> com.example.domain.model.ai.SearchLanguage.UNKNOWN
        }
    }

    /** Expand query with synonyms for better coverage */
    fun expandWithSynonyms(query: String): List<String> =
        SearchSynonymMap.expand(query)
}
