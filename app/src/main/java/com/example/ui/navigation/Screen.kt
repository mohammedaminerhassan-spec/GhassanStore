package com.example.ui.navigation

import android.net.Uri
sealed class Screen(val route: String) {
    object Splash : Screen("splash")
    object Login : Screen("login")
    object ForgotPassword : Screen("forgot_password?email={email}") {
        fun createRoute(email: String = "") =
            "forgot_password?email=${Uri.encode(email)}"
    }
    object Home : Screen("home")
    object Explore : Screen("explore")
    object Dashboard : Screen("dashboard")
    object Settings : Screen("settings")
    object Profile : Screen("profile")
    object ReelView : Screen("reel_view/{reelId}") {
        fun createRoute(reelId: String) = "reel_view/${Uri.encode(reelId)}"
    }
    object ReelEditor : Screen("reel_editor")
    object Notifications : Screen("notifications")
    object Messages : Screen("messages")
    object Chat : Screen("chat/{conversationId}?otherUserId={otherUserId}&otherUserName={otherUserName}&otherUserAvatar={otherUserAvatar}") {
        fun createRoute(conversationId: String, otherUserId: String = "", otherUserName: String = "", otherUserAvatar: String = ""): String {
            val encodedName = Uri.encode(otherUserName)
            val encodedAvatar = Uri.encode(otherUserAvatar)
            return "chat/${Uri.encode(conversationId)}?otherUserId=${Uri.encode(otherUserId)}&otherUserName=$encodedName&otherUserAvatar=$encodedAvatar"
        }
    }
    object Call : Screen("call/{peerName}/{peerInitial}?userId={userId}&video={video}&callId={callId}&channel={channel}&incoming={incoming}") {
        fun createRoute(peerName: String, peerInitial: String, userId: String, isVideo: Boolean, callId: String, channel: String, incoming: Boolean) =
            "call/${Uri.encode(peerName)}/${Uri.encode(peerInitial)}?userId=${Uri.encode(userId)}&video=$isVideo&callId=${Uri.encode(callId)}&channel=${Uri.encode(channel)}&incoming=$incoming"
    }
    object EmailVerification : Screen("email_verification/{email}") {
        fun createRoute(email: String) = "email_verification/${Uri.encode(email)}"
    }
    object ProductDetails : Screen("product/{productId}") {
        fun createRoute(productId: String) = "product/${Uri.encode(productId)}"
    }
    object PrivacyPolicy : Screen("privacy_policy")
    object AccountSettings : Screen("account_settings")
    object Subscription : Screen("subscription")
    object AiChat : Screen("ai_chat")
    object Favorites : Screen("favorites")
    object Merchants : Screen("merchants")
    object MerchantProfile : Screen("merchant_profile/{merchantId}") {
        fun createRoute(merchantId: String) = "merchant_profile/${Uri.encode(merchantId)}"
    }
    object ContentManagement : Screen("content_management")
    object AddProduct : Screen("add_product")
    object BarcodeDetail : Screen("barcode_detail/{productId}") {
        fun createRoute(productId: String) = "barcode_detail/${Uri.encode(productId)}"
    }
    object Orders : Screen("orders")
    object CategoriesBrowser : Screen("categories_browser")
    object ProfessionalMode : Screen("professional_mode")
    object ReelTracking : Screen("reel_tracking/{reelId}") {
        fun createRoute(reelId: String) = "reel_tracking/${Uri.encode(reelId)}"
    }
}
