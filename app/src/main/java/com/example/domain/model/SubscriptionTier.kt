package com.example.domain.model

// ══════════════════════════════════════════════════════════
// SUBSCRIPTION TIERS & BENEFITS — GhassanStore
// ══════════════════════════════════════════════════════════

enum class SubscriptionTier(
    val displayName: String,
    val displayNameAr: String,
    val planIds: List<String>,
    val maxProducts: Int,
    val maxReels: Int,
    val hasAds: Boolean,
    val hasAdvancedAnalytics: Boolean,
    val hasAiAssistant: Boolean,
    val hasAiProductAnalysis: Boolean,
    val hasPrioritySupport: Boolean,
    val hasGoldBadge: Boolean,
    val hasVerifiedBadge: Boolean,
    val reelBoostMultiplier: Float,
    val hasUnlimitedSearch: Boolean,
    val hasCloudBackup: Boolean,
    val hasPromoDiscounts: Boolean,
    val has24x7Support: Boolean
) {
    FREE(
        displayName = "Free",
        displayNameAr = "مجاني",
        planIds = emptyList(),
        maxProducts = 10,
        maxReels = 5,
        hasAds = true,
        hasAdvancedAnalytics = false,
        hasAiAssistant = false,
        hasAiProductAnalysis = false,
        hasPrioritySupport = false,
        hasGoldBadge = false,
        hasVerifiedBadge = false,
        reelBoostMultiplier = 1f,
        hasUnlimitedSearch = false,
        hasCloudBackup = false,
        hasPromoDiscounts = false,
        has24x7Support = false
    ),
    PREMIUM_MONTHLY(
        displayName = "Premium",
        displayNameAr = "بريميوم",
        planIds = listOf("premium_monthly"),
        maxProducts = -1, // unlimited
        maxReels = -1,
        hasAds = false,
        hasAdvancedAnalytics = true,
        hasAiAssistant = true,
        hasAiProductAnalysis = true,
        hasPrioritySupport = true,
        hasGoldBadge = false,
        hasVerifiedBadge = true,
        reelBoostMultiplier = 3f,
        hasUnlimitedSearch = true,
        hasCloudBackup = false,
        hasPromoDiscounts = true,
        has24x7Support = false
    ),
    GOLD_YEARLY(
        displayName = "Gold",
        displayNameAr = "ذهبي",
        planIds = listOf("premium_yearly", "gold_yearly"),
        maxProducts = -1,
        maxReels = -1,
        hasAds = false,
        hasAdvancedAnalytics = true,
        hasAiAssistant = true,
        hasAiProductAnalysis = true,
        hasPrioritySupport = true,
        hasGoldBadge = true,
        hasVerifiedBadge = true,
        reelBoostMultiplier = 5f,
        hasUnlimitedSearch = true,
        hasCloudBackup = true,
        hasPromoDiscounts = true,
        has24x7Support = true
    );

    val isPremium get() = this != FREE
    val isGold get() = this == GOLD_YEARLY
    val isUnlimited get() = maxProducts == -1
}

object SubscriptionManager {

    fun fromPlanId(planId: String): SubscriptionTier {
        return when (planId) {
            "premium_monthly" -> SubscriptionTier.PREMIUM_MONTHLY
            "premium_yearly", "gold_yearly" -> SubscriptionTier.GOLD_YEARLY
            else -> SubscriptionTier.FREE
        }
    }

    fun getTier(isPremium: Boolean, planId: String): SubscriptionTier {
        if (!isPremium) return SubscriptionTier.FREE
        return fromPlanId(planId)
    }

    // Check if a specific feature is unlocked
    fun isFeatureUnlocked(tier: SubscriptionTier, feature: SubscriptionFeature): Boolean {
        return when (feature) {
            SubscriptionFeature.NO_ADS -> !tier.hasAds
            SubscriptionFeature.ADVANCED_ANALYTICS -> tier.hasAdvancedAnalytics
            SubscriptionFeature.AI_ASSISTANT -> tier.hasAiAssistant
            SubscriptionFeature.AI_PRODUCT_ANALYSIS -> tier.hasAiProductAnalysis
            SubscriptionFeature.PRIORITY_SUPPORT -> tier.hasPrioritySupport
            SubscriptionFeature.GOLD_BADGE -> tier.hasGoldBadge
            SubscriptionFeature.VERIFIED_BADGE -> tier.hasVerifiedBadge
            SubscriptionFeature.REEL_BOOST -> tier.reelBoostMultiplier > 1f
            SubscriptionFeature.UNLIMITED_SEARCH -> tier.hasUnlimitedSearch
            SubscriptionFeature.CLOUD_BACKUP -> tier.hasCloudBackup
            SubscriptionFeature.PROMO_DISCOUNTS -> tier.hasPromoDiscounts
            SubscriptionFeature.SUPPORT_24_7 -> tier.has24x7Support
            SubscriptionFeature.UNLIMITED_PRODUCTS -> tier.isUnlimited
            SubscriptionFeature.UNLIMITED_REELS -> tier.maxReels == -1
        }
    }

    // Get badge color for the tier
    fun getBadgeColor(tier: SubscriptionTier): Long {
        return when (tier) {
            SubscriptionTier.FREE -> 0xFF666666
            SubscriptionTier.PREMIUM_MONTHLY -> 0xFF7C3AED
            SubscriptionTier.GOLD_YEARLY -> 0xFFF59E0B
        }
    }

    // Get badge icon name
    fun getBadgeIcon(tier: SubscriptionTier): String {
        return when (tier) {
            SubscriptionTier.FREE -> "person"
            SubscriptionTier.PREMIUM_MONTHLY -> "verified"
            SubscriptionTier.GOLD_YEARLY -> "emoji_events"
        }
    }
}

enum class SubscriptionFeature {
    NO_ADS,
    ADVANCED_ANALYTICS,
    AI_ASSISTANT,
    AI_PRODUCT_ANALYSIS,
    PRIORITY_SUPPORT,
    GOLD_BADGE,
    VERIFIED_BADGE,
    REEL_BOOST,
    UNLIMITED_SEARCH,
    CLOUD_BACKUP,
    PROMO_DISCOUNTS,
    SUPPORT_24_7,
    UNLIMITED_PRODUCTS,
    UNLIMITED_REELS
}
