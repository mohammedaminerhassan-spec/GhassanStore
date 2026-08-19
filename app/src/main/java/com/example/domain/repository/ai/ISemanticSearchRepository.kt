package com.example.domain.repository.ai

import com.example.domain.model.ai.SearchResult
import com.example.domain.model.ai.SemanticSearchRequest
import com.example.domain.model.ai.SearchSuggestion
import kotlinx.coroutines.flow.Flow

interface ISemanticSearchRepository {
    suspend fun search(request: SemanticSearchRequest): Result<SearchResult>
    suspend fun getAutocompleteSuggestions(query: String, limit: Int = 5): List<SearchSuggestion>
    fun observeSearchHistory(): Flow<List<String>>
    suspend fun saveSearchToHistory(query: String)
    suspend fun clearSearchHistory()
    suspend fun getTrendingSearches(limit: Int = 10): List<String>
}
