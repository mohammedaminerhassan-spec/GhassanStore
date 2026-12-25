package com.ghassanstore.app.domain.repository
data class ProductShare(
    val productId: String,
    val title: String,
    val price: Double,
    val currency: String,
    val imageUri: String,
    val merchantId: String = ""
)
