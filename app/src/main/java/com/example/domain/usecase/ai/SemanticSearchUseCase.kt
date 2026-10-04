package com.example.domain.usecase.ai

import com.example.domain.model.ai.SearchResult
import com.example.domain.model.ai.SearchSuggestion
import com.example.domain.model.ai.SemanticSearchRequest
import com.example.domain.model.ai.SearchSynonymMap
import com.example.domain.repository.ai.ISemanticSearchRepository
import javax.inject.Inject

class SemanticSearchUseCase @Inject constructor(
    private val repository: ISemanticSearchRepository
) {

    suspend operator fun invoke(request: SemanticSearchRequest): Result<SearchResult> {
        val normalizedRequest = request.copy(
            query = normalizeQuery(request.query)
        )
        val result = repository.search(normalizedRequest)

        result.onSuccess { repository.saveSearchToHistory(request.query) }
        return result
    }

    suspend fun autocomplete(query: String): List<SearchSuggestion> {
        if (query.isBlank() || query.length < 2) return emptyList()
        return repository.getAutocompleteSuggestions(normalizeQuery(query))
    }

    suspend fun getTrending(limit: Int = 10): List<String> =
        repository.getTrendingSearches(limit)

    fun getHistory() = repository.observeSearchHistory()

    suspend fun clearHistory() = repository.clearSearchHistory()

    private fun normalizeQuery(query: String): String {
        return query
            .trim()
            .lowercase()

            .replace("أ", "ا").replace("إ", "ا").replace("آ", "ا")
            .replace("ة", "ه")
            .replace("ى", "ي")

            .replace(Regex("\\s+"), " ")
    }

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

    fun expandWithSynonyms(query: String): List<String> =
        SearchSynonymMap.expand(query)
}
