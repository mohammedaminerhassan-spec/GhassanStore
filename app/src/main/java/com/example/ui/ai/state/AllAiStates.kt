package com.example.ui.ai.state

import com.example.domain.model.ai.*

// ══════════════════════════════════════════════════════════
// ALL AI UI STATES — Sealed classes for each AI module
// ══════════════════════════════════════════════════════════

// ── Product Analysis State ────────────────────────────────
sealed class ProductAnalysisState {
    object Idle : ProductAnalysisState()
    object Loading : ProductAnalysisState()
    data class Success(val result: ProductAnalysisResult) : ProductAnalysisState()
    data class Error(val message: String) : ProductAnalysisState()
}

// ── Analytics State ───────────────────────────────────────
sealed class AnalyticsState {
    object Idle : AnalyticsState()
    object Loading : AnalyticsState()
    data class Success(val report: MarketplaceAnalyticsReport) : AnalyticsState()
    data class Error(val message: String) : AnalyticsState()
}

// ── Search Ranking State ──────────────────────────────────
sealed class SearchRankingState {
    object Idle : SearchRankingState()
    object Loading : SearchRankingState()
    data class Success(
        val rankedProducts: List<RankedProduct>,
        val isFromCache: Boolean = false
    ) : SearchRankingState()
    data class Error(val message: String) : SearchRankingState()
}

// ── Recommendation State ──────────────────────────────────
sealed class RecommendationState {
    object Idle : RecommendationState()
    object Loading : RecommendationState()
    data class Success(val feed: RecommendationFeed) : RecommendationState()
    data class Error(val message: String) : RecommendationState()
}

// ── Semantic Search State ─────────────────────────────────
sealed class SemanticSearchState {
    object Idle : SemanticSearchState()
    object Loading : SemanticSearchState()
    data class Success(val result: SearchResult) : SemanticSearchState()
    data class Error(val message: String) : SemanticSearchState()
    data class Suggestions(val suggestions: List<SearchSuggestion>) : SemanticSearchState()
}

// ── Notification State ────────────────────────────────────
sealed class NotificationState {
    object Idle : NotificationState()
    object Loading : NotificationState()
    data class Success(
        val notifications: List<SmartNotification>,
        val unreadCount: Int
    ) : NotificationState()
    data class Error(val message: String) : NotificationState()
}
