package com.ghassanstore.app.domain.model
enum class SubscriptionTier(
    val displayNameAr: String,
    val planIds: List<String>,
    val hasAds: Boolean,
    val hasAdvancedAnalytics: Boolean,
    val hasAiAssistant: Boolean,
    val hasAiProductAnalysis: Boolean,
    val reelBoostMultiplier: Float,
    val hasUnlimitedSearch: Boolean,
    val hasCloudBackup: Boolean,
    val has24x7Support: Boolean
) {
    FREE(
        displayNameAr = "مجاني",
        planIds = emptyList(),
        hasAds = true,
        hasAdvancedAnalytics = false,
        hasAiAssistant = false,
        hasAiProductAnalysis = false,
        reelBoostMultiplier = 1f,
        hasUnlimitedSearch = false,
        hasCloudBackup = false,
        has24x7Support = false
    ),
    PREMIUM_MONTHLY(
        displayNameAr = "بريميوم",
        planIds = listOf("premium_monthly", "monthly"),
        hasAds = false,
        hasAdvancedAnalytics = true,
        hasAiAssistant = true,
        hasAiProductAnalysis = true,
        reelBoostMultiplier = 3f,
        hasUnlimitedSearch = true,
        hasCloudBackup = false,
        has24x7Support = false
    ),
    GOLD_YEARLY(
        displayNameAr = "ذهبي",
        planIds = listOf("premium_yearly", "gold_yearly", "yearly"),
        hasAds = false,
        hasAdvancedAnalytics = true,
        hasAiAssistant = true,
        hasAiProductAnalysis = true,
        reelBoostMultiplier = 5f,
        hasUnlimitedSearch = true,
        hasCloudBackup = true,
        has24x7Support = true
    );
    val isGold get() = this == GOLD_YEARLY
}
object SubscriptionManager {
    fun fromPlanId(planId: String): SubscriptionTier {
        if (planId.isBlank()) return SubscriptionTier.FREE
        return SubscriptionTier.entries.firstOrNull { planId in it.planIds }
            ?: SubscriptionTier.FREE
    }
    fun getTier(isPremium: Boolean, planId: String): SubscriptionTier {
        if (!isPremium) return SubscriptionTier.FREE
        val byPlan = fromPlanId(planId)
        return if (byPlan == SubscriptionTier.FREE) SubscriptionTier.PREMIUM_MONTHLY else byPlan
    }
}
