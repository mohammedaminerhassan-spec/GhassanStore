package com.example.core.security

/**
 * Single source of truth for all EncryptedSharedPreferences keys.
 * Senior fix: replaces scattered raw strings like "favorite_products" across 6 ViewModels.
 * All ViewModels/Repositories MUST use these constants.
 */
object StorageKeys {
    // Auth / session
    const val AUTH_TOKEN = "auth_token"
    const val REFRESH_TOKEN = "refresh_token"
    const val USER_ID = "user_id"
    const val USER_EMAIL = "user_email"
    const val LOGGED_IN_EMAIL = "logged_in_email"
    const val LOGGED_IN_NAME = "logged_in_name"
    const val LOGGED_IN_PHONE = "logged_in_phone"
    const val LOGGED_IN_AVATAR = "logged_in_avatar"
    const val LOGGED_IN_COVER = "logged_in_cover"

    // Biometric / security
    const val BIOMETRIC_ENABLED = "biometric_enabled"
    const val PIN_HASH = "pin_hash"
    const val ENCRYPTION_KEY = "encryption_key"

    // Theme / language
    const val IS_DARK_THEME = "is_dark_theme"
    const val LANG_CODE = "lang_code"

    // Favorites / engagement — SINGLE source; previously duplicated in ProductVM & ShopVM
    const val FAVORITE_PRODUCTS = "favorite_products"
    const val LIKED_REELS = "liked_reels"
    const val REEL_REACTIONS = "reel_reactions_list"
    const val SEARCH_HISTORY = "search_history"
    // Ordered search history (JSON array, most-recent-first). Replaces the
    // unordered Set format which shuffled recents after every restart.
    const val SEARCH_HISTORY_ORDERED = "search_history_ordered_v1"
    // Persisted category affinity counters for on-device recommendations.
    const val LIKED_CATEGORIES = "liked_categories"

    // Draft — previously split: ShopVM used draft_* keys, ProductVM kept in-memory only
    const val DRAFT_TITLE = "draft_title"
    const val DRAFT_PRICE = "draft_price"
    const val DRAFT_VIDEO_URL = "draft_video_url"
    const val DRAFT_DESCRIPTION = "draft_description"
    const val DRAFT_CATEGORY_INDEX = "draft_category_index"

    // Subscription / premium
    const val IS_PREMIUM = "is_premium"
    const val SUBSCRIPTION_PLAN = "subscription_plan"
    const val PREMIUM_SINCE = "premium_since"

    // AI / generic
    const val GEMINI_API_KEY = "gemini_api_key"
    const val GROQ_API_SECRET = "groq_api_secret"

    // FCM push retry (P0 FIX)
    const val PENDING_FCM_TOKEN = "pending_fcm_token"

    // PayPal pending order (P0: survives process death)
    const val PENDING_PAYPAL_ORDER_ID = "pending_paypal_order_id"
    const val PENDING_PAYPAL_PLAN_ID = "pending_paypal_plan_id"
}
