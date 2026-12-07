package com.example.domain.model
data class Product(
    val id: String,
    val title: String,
    val description: String,
    val category: String,
    val quantity: Int,
    val price: Double,
    val currency: String,
    val logoUri: String,
    val imagesUris: String = "",
    val reelsUri: String = "",
    val merchantId: String,
    val merchantName: String,
    val merchantPhone: String,
    val likes: Int = 0,
    // 0 = no rating yet. A fabricated 4.8 made every unrated product show
    // 4.8 stars in the UI.
    val rating: Float = 0f,
    val dateAdded: Long = System.currentTimeMillis(),
    val latitude: Double = 0.0,
    val longitude: Double = 0.0,
    val address: String = "",
    val commercialZone: String = "",
    val facebookLink: String = "",
    val instagramLink: String = "",
    val whatsappNumber: String = "",
    val barcodeValue: String = "",
    val barcodeImageUri: String = "",
    val barcodeType: String = ""
) {
    val hasLocation: Boolean get() = latitude != 0.0 || longitude != 0.0
    val allImages: List<String> get() = buildList {
        if (logoUri.isNotBlank() && logoUri != "default_logo") add(logoUri)
        if (imagesUris.isNotBlank()) addAll(imagesUris.split(","))
    }.distinct().filter { it.isNotBlank() }
    val effectiveWhatsapp: String get() = whatsappNumber.ifBlank { merchantPhone }
}
data class Reel(
    val id: String,
    val productId: String,
    val videoUri: String,
    val thumbnailUri: String = "",
    val audioUri: String = "",
    val description: String,
    val viewsCount: Int = 0,
    val likesCount: Int = 0,
    val merchantId: String,
    val merchantName: String,
    val merchantAvatar: String,
    val isDeleted: Boolean = false,
    val isVisible: Boolean = true,
    val dateAdded: Long = System.currentTimeMillis()
)
data class Merchant(
    val id: String,
    val name: String,
    val phone: String,
    val email: String,
    val avatarUri: String,
    val coverUri: String,
    val followersCount: Int = 0,
    val productsCount: Int = 0,
    val reelsCount: Int = 0,
    val isGoogleAccount: Boolean = false,
    val isBanned: Boolean = false,
    val isVerified: Boolean = false,
    val hasSubscription: Boolean = false
)
data class AppConversation(
    val id: String,
    val user1Id: String,
    val user2Id: String,
    val otherUserName: String = "",
    val otherUserAvatar: String = "",
    val lastMessage: String = "",
    val lastMessageAt: Long = System.currentTimeMillis(),
    val unreadCount: Int = 0,
    val isOnline: Boolean = false,
    val lastSeq: Long = 0L
)
data class AppMessage(
    val id: String,
    val conversationId: String,
    val senderId: String,
    val messageText: String = "",
    val messageType: String = "text",
    val mediaUrl: String = "",
    val isRead: Boolean = false,
    val timestamp: Long = System.currentTimeMillis(),
    val durationSeconds: Int = 0,
    val fileName: String = "",
    val fileSize: Long = 0L,
    val mimeType: String = "",
    val thumbnailUrl: String = "",
    val productJson: String = "",
    val conversationSeq: Long = 0L,
    val status: String = "SENT",
    val idempotencyKey: String = ""
)
