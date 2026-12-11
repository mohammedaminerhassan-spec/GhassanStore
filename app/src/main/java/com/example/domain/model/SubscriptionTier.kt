package com.example.domain.model
// F-53: trimmed to the fields actually read by UI (SettingsScreen premium
// feature list + tier badge). Deleted as unread (grep-proven 0 callers):
// displayName, maxProducts, maxReels, hasPrioritySupport, hasGoldBadge,
// hasVerifiedBadge, hasPromoDiscounts, isPremium, isUnlimited, and
// SubscriptionManager.isFeatureUnlocked/getBadgeColor/getBadgeIcon +
// SubscriptionFeature. Entitlement enforcement, if any, is server-side.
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
        planIds = listOf("premium_monthly"),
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
        planIds = listOf("premium_yearly", "gold_yearly"),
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
        // planIds on each tier is the single source of truth for the mapping.
        return SubscriptionTier.entries.firstOrNull { planId in it.planIds }
            ?: SubscriptionTier.FREE
    }
    fun getTier(isPremium: Boolean, planId: String): SubscriptionTier {
        if (!isPremium) return SubscriptionTier.FREE
        val byPlan = fromPlanId(planId)
        // A paying account with a missing/unknown plan id must not silently
        // lose every premium feature: fall back to the base paid tier.
        return if (byPlan == SubscriptionTier.FREE) SubscriptionTier.PREMIUM_MONTHLY else byPlan
    }
}
