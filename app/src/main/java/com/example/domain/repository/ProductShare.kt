package com.example.domain.repository
data class ProductShare(
    val productId: String,
    val title: String,
    val price: Double,
    val currency: String,
    val imageUri: String,
    val merchantId: String = ""
)
