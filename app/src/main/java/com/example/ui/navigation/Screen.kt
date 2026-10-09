package com.example.ui.navigation

sealed class Screen(val route: String) {
    object Splash : Screen("splash")
    object Login : Screen("login")
    object ForgotPassword : Screen("forgot_password?email={email}") {
        fun createRoute(email: String = "") =
            "forgot_password?email=${java.net.URLEncoder.encode(email, "UTF-8")}"
    }
    object Home : Screen("home")
    object Explore : Screen("explore")
    object Dashboard : Screen("dashboard")
    object Settings : Screen("settings")
    object Profile : Screen("profile")
    object ReelView : Screen("reel_view/{reelId}") {
        fun createRoute(reelId: String) = "reel_view/$reelId"
    }
    object ReelEditor : Screen("reel_editor")
    object Notifications : Screen("notifications")
    object Messages : Screen("messages")
    object Chat : Screen("chat/{conversationId}?otherUserId={otherUserId}&otherUserName={otherUserName}&otherUserAvatar={otherUserAvatar}") {
        fun createRoute(conversationId: String, otherUserId: String = "", otherUserName: String = "", otherUserAvatar: String = ""): String {
            val encodedName = try { java.net.URLEncoder.encode(otherUserName, "UTF-8") } catch (e: Exception) { "" }
            val encodedAvatar = try { java.net.URLEncoder.encode(otherUserAvatar, "UTF-8") } catch (e: Exception) { "" }
            return "chat/$conversationId?otherUserId=$otherUserId&otherUserName=$encodedName&otherUserAvatar=$encodedAvatar"
        }
    }
    object VoiceCall : Screen("voice_call/{callerName}/{callerInitial}?userId={userId}") {
        fun createRoute(callerName: String, callerInitial: String, userId: String = "") =
            "voice_call/${java.net.URLEncoder.encode(callerName, "UTF-8")}/$callerInitial?userId=$userId"
    }
    object VideoCall : Screen("video_call/{callerName}/{callerInitial}?userId={userId}") {
        fun createRoute(callerName: String, callerInitial: String, userId: String = "") =
            "video_call/${java.net.URLEncoder.encode(callerName, "UTF-8")}/$callerInitial?userId=$userId"
    }
    object EmailVerification : Screen("email_verification/{email}") {
        fun createRoute(email: String) = "email_verification/${java.net.URLEncoder.encode(email, "UTF-8")}"
    }
    object ProductDetails : Screen("product/{productId}") {
        fun createRoute(productId: String) = "product/$productId"
    }
    object QrScanner : Screen("qr_scanner")
    object PrivacyPolicy : Screen("privacy_policy")
    object AccountSettings : Screen("account_settings")
    object Subscription : Screen("subscription")
    object AiChat : Screen("ai_chat")
    object Favorites : Screen("favorites")
    object Merchants : Screen("merchants")
    object MerchantProfile : Screen("merchant_profile/{merchantId}") {
        fun createRoute(merchantId: String) = "merchant_profile/$merchantId"
    }
    object ContentManagement : Screen("content_management")
    object AddProduct : Screen("add_product")
    object DeliveryCompanies : Screen("delivery_companies")
    object BarcodeDetail : Screen("barcode_detail/{productId}") {
        fun createRoute(productId: String) = "barcode_detail/$productId"
    }
    object Orders : Screen("orders")

    object CategoriesBrowser : Screen("categories_browser")
    object EditProfile : Screen("edit_profile")
    object ReelTracking : Screen("reel_tracking/{reelId}") {
        fun createRoute(reelId: String) = "reel_tracking/$reelId"
    }
}
