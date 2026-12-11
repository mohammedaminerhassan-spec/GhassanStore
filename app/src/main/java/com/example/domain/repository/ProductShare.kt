package com.example.domain.repository

/**
 * Product snapshot shared into a chat message (was defined in the deleted
 * domain/model/Product.kt). [merchantId] is carried for analytics/rendering
 * and defaults to "" for callers that only have the card payload.
 */
data class ProductShare(
    val productId: String,
    val title: String,
    val price: Double,
    val currency: String,
    val imageUri: String,
    val merchantId: String = ""
)
