package com.example.ui.ai.state

import com.example.domain.model.ai.*

sealed class ProductAnalysisState {
    object Idle : ProductAnalysisState()
    object Loading : ProductAnalysisState()
    data class Success(val result: ProductAnalysisResult) : ProductAnalysisState()
    data class Error(val message: String) : ProductAnalysisState()
}

sealed class AnalyticsState {
    object Idle : AnalyticsState()
    object Loading : AnalyticsState()
    data class Success(val report: MarketplaceAnalyticsReport) : AnalyticsState()
    data class Error(val message: String) : AnalyticsState()
}

sealed class SearchRankingState {
    object Idle : SearchRankingState()
    object Loading : SearchRankingState()
    data class Success(
        val rankedProducts: List<RankedProduct>,
        val isFromCache: Boolean = false
    ) : SearchRankingState()
    data class Error(val message: String) : SearchRankingState()
}

sealed class RecommendationState {
    object Idle : RecommendationState()
    object Loading : RecommendationState()
    data class Success(val feed: RecommendationFeed) : RecommendationState()
    data class Error(val message: String) : RecommendationState()
}

sealed class SemanticSearchState {
    object Idle : SemanticSearchState()
    object Loading : SemanticSearchState()
    data class Success(val result: SearchResult) : SemanticSearchState()
    data class Error(val message: String) : SemanticSearchState()
    data class Suggestions(val suggestions: List<SearchSuggestion>) : SemanticSearchState()
}

sealed class NotificationState {
    object Idle : NotificationState()
    object Loading : NotificationState()
    data class Success(
        val notifications: List<SmartNotification>,
        val unreadCount: Int
    ) : NotificationState()
    data class Error(val message: String) : NotificationState()
}
