package com.example.core.security
object StorageKeys {
    const val AUTH_TOKEN = "auth_token"
    const val REFRESH_TOKEN = "refresh_token"
    const val USER_ID = "user_id"
    const val USER_EMAIL = "user_email"
    const val LOGGED_IN_EMAIL = "logged_in_email"
    const val LOGGED_IN_NAME = "logged_in_name"
    const val LOGGED_IN_PHONE = "logged_in_phone"
    const val LOGGED_IN_AVATAR = "logged_in_avatar"
    const val LOGGED_IN_COVER = "logged_in_cover"
    const val LOGGED_IN_RESPONSE_TIME = "logged_in_response_time"
    const val LOGGED_IN_PAYMENT_INFO = "logged_in_payment_info"
    const val IS_DARK_THEME = "is_dark_theme"
    const val LANG_CODE = "lang_code"
    const val FAVORITE_PRODUCTS = "favorite_products"
    const val LIKED_REELS = "liked_reels"
    const val SAVED_REELS = "saved_reels"
    const val REEL_REACTIONS = "reel_reactions_list"
    const val SEARCH_HISTORY = "search_history"
    const val SEARCH_HISTORY_ORDERED = "search_history_ordered_v1"
    const val LIKED_CATEGORIES = "liked_categories"
    const val DRAFT_TITLE = "draft_title"
    const val DRAFT_PRICE = "draft_price"
    const val DRAFT_VIDEO_URL = "draft_video_url"
    const val DRAFT_DESCRIPTION = "draft_description"
    const val DRAFT_CATEGORY_INDEX = "draft_category_index"
    const val IS_PREMIUM = "is_premium"
    const val SUBSCRIPTION_PLAN = "subscription_plan"
    const val PREMIUM_SINCE = "premium_since"
    const val PENDING_FCM_TOKEN = "pending_fcm_token"
    const val ACTIVE_FCM_TOKEN = "active_fcm_token"
    const val PENDING_PAYPAL_ORDER_ID = "pending_paypal_order_id"
    const val PENDING_PAYPAL_PLAN_ID = "pending_paypal_plan_id"
    // F-20: single authoritative session-key list. SecureStorage.clearSession
    // consumes this; SessionState.clearSessionLocal (data layer) must consume
    // the same list instead of maintaining a divergent copy.
    val SESSION_KEYS: List<String> = listOf(
        AUTH_TOKEN, REFRESH_TOKEN, USER_ID, USER_EMAIL,
        LOGGED_IN_EMAIL, LOGGED_IN_NAME, LOGGED_IN_PHONE, LOGGED_IN_AVATAR,
        LOGGED_IN_COVER, LOGGED_IN_RESPONSE_TIME, LOGGED_IN_PAYMENT_INFO,
        IS_PREMIUM, SUBSCRIPTION_PLAN, PREMIUM_SINCE,
        PENDING_FCM_TOKEN, ACTIVE_FCM_TOKEN,
        PENDING_PAYPAL_ORDER_ID, PENDING_PAYPAL_PLAN_ID
    )
}
