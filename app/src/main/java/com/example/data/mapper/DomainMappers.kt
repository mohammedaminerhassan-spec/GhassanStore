package com.example.data.mapper

import com.example.core.util.MediaUtils
import com.example.data.database.ProductEntity
import com.example.data.database.ReelEntity
import com.example.data.database.MerchantEntity
import com.example.data.database.ConversationEntity
import com.example.data.database.MessageEntity
import com.example.domain.model.Product
import com.example.domain.model.Reel
import com.example.domain.model.Merchant
import com.example.domain.model.AppConversation
import com.example.domain.model.AppMessage

// ── Product ──────────────────────────────────────────────────────────────
fun ProductEntity.toDomain(): Product = Product(
    id = id, title = title, description = description, category = category,
    quantity = quantity, price = price, currency = currency,
    logoUri = MediaUtils.resolveMediaUrl(logoUri), imagesUris = MediaUtils.resolveMediaUrls(imagesUris), reelsUri = MediaUtils.resolveMediaUrl(reelsUri),
    merchantId = merchantId, merchantName = merchantName, merchantPhone = merchantPhone,
    likes = likes, rating = rating, dateAdded = dateAdded,
    latitude = latitude, longitude = longitude, address = address, commercialZone = commercialZone,
    facebookLink = facebookLink, instagramLink = instagramLink, whatsappNumber = whatsappNumber,
    barcodeValue = barcodeValue, barcodeImageUri = MediaUtils.resolveMediaUrl(barcodeImageUri), barcodeType = barcodeType
)

fun Product.toEntity(): ProductEntity = ProductEntity(
    id = id, title = title, description = description, category = category,
    quantity = quantity, price = price, currency = currency,
    logoUri = MediaUtils.resolveMediaUrl(logoUri), imagesUris = MediaUtils.resolveMediaUrls(imagesUris), reelsUri = MediaUtils.resolveMediaUrl(reelsUri),
    merchantId = merchantId, merchantName = merchantName, merchantPhone = merchantPhone,
    likes = likes, rating = rating, dateAdded = dateAdded,
    latitude = latitude, longitude = longitude, address = address, commercialZone = commercialZone,
    facebookLink = facebookLink, instagramLink = instagramLink, whatsappNumber = whatsappNumber,
    barcodeValue = barcodeValue, barcodeImageUri = MediaUtils.resolveMediaUrl(barcodeImageUri), barcodeType = barcodeType
)

// ── Reel ─────────────────────────────────────────────────────────────────
fun ReelEntity.toDomain(): Reel = Reel(
    id = id, productId = productId, videoUri = MediaUtils.resolveMediaUrl(videoUri), thumbnailUri = MediaUtils.resolveMediaUrl(thumbnailUri), audioUri = MediaUtils.resolveMediaUrl(audioUri),
    description = description, viewsCount = viewsCount, likesCount = likesCount,
    merchantId = merchantId, merchantName = merchantName, merchantAvatar = MediaUtils.resolveMediaUrl(merchantAvatar),
    isDeleted = isDeleted, isVisible = isVisible, dateAdded = dateAdded
)

fun Reel.toEntity(): ReelEntity = ReelEntity(
    id = id, productId = productId, videoUri = videoUri, thumbnailUri = thumbnailUri, audioUri = audioUri,
    description = description, viewsCount = viewsCount, likesCount = likesCount,
    merchantId = merchantId, merchantName = merchantName, merchantAvatar = merchantAvatar,
    isDeleted = isDeleted, isVisible = isVisible, dateAdded = dateAdded
)

// ── Merchant ─────────────────────────────────────────────────────────────
fun MerchantEntity.toDomain(): Merchant = Merchant(
    id = id, name = name, phone = phone, email = email, avatarUri = MediaUtils.resolveMediaUrl(avatarUri), coverUri = MediaUtils.resolveMediaUrl(coverUri),
    followersCount = followersCount, productsCount = productsCount, reelsCount = reelsCount,
    isGoogleAccount = isGoogleAccount, isBanned = isBanned, isVerified = isVerified, hasSubscription = hasSubscription
)

fun Merchant.toEntity(): MerchantEntity = MerchantEntity(
    id = id, name = name, phone = phone, email = email, avatarUri = avatarUri, coverUri = coverUri,
    followersCount = followersCount, productsCount = productsCount, reelsCount = reelsCount,
    isGoogleAccount = isGoogleAccount, isBanned = isBanned, isVerified = isVerified, hasSubscription = hasSubscription
)

// ── Conversation ─────────────────────────────────────────────────────────
fun ConversationEntity.toDomain(): AppConversation = AppConversation(
    id = id, user1Id = user1Id, user2Id = user2Id, otherUserName = otherUserName, otherUserAvatar = otherUserAvatar,
    lastMessage = lastMessage, lastMessageAt = lastMessageAt, unreadCount = unreadCount, isOnline = isOnline,
    lastSeq = lastSeq
)

fun AppConversation.toEntity(): ConversationEntity = ConversationEntity(
    id = id, user1Id = user1Id, user2Id = user2Id, otherUserName = otherUserName, otherUserAvatar = otherUserAvatar,
    lastMessage = lastMessage, lastMessageAt = lastMessageAt, unreadCount = unreadCount, isOnline = isOnline,
    lastSeq = lastSeq
)

// ── Message ──────────────────────────────────────────────────────────────
fun MessageEntity.toDomain(): AppMessage = AppMessage(
    id = id, conversationId = conversationId, senderId = senderId, messageText = messageText,
    messageType = messageType, mediaUrl = mediaUrl, isRead = isRead, timestamp = timestamp,
    durationSeconds = durationSeconds, fileName = fileName, fileSize = fileSize,
    mimeType = mimeType, thumbnailUrl = thumbnailUrl, productJson = productJson,
    conversationSeq = conversationSeq, status = status, idempotencyKey = idempotencyKey
)

fun AppMessage.toEntity(): MessageEntity = MessageEntity(
    id = id, conversationId = conversationId, senderId = senderId, messageText = messageText,
    messageType = messageType, mediaUrl = mediaUrl, isRead = isRead, timestamp = timestamp,
    durationSeconds = durationSeconds, fileName = fileName, fileSize = fileSize,
    mimeType = mimeType, thumbnailUrl = thumbnailUrl, productJson = productJson,
    conversationSeq = conversationSeq, status = status, idempotencyKey = idempotencyKey
)
