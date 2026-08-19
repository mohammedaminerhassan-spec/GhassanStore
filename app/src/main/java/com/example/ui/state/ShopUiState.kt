package com.example.ui.state

data class DraftState(
    val title: String = "",
    val price: String = "",
    val videoUrl: String = "",
    val description: String = "",
    val categoryIndex: Int = 0
)

data class ModerationState(
    val isLoading: Boolean = false,
    val violationMessage: String? = null,
    val successDescription: String? = null
)

data class PricingSuggestionState(
    val isLoading: Boolean = false,
    val suggestedPrice: String? = null
)
