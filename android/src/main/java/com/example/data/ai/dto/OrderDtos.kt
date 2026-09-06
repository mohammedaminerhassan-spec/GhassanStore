package com.example.data.ai.dto

import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass

// P0 FIX: server-side orders — previously local-only SharedPrefs.
// These DTOs match OrderController.cc exactly.

@JsonClass(generateAdapter = true)
data class CreateOrderRequest(
    @Json(name = "product_id") val productId: String,
    @Json(name = "quantity") val quantity: Int = 1,
    @Json(name = "idempotency_key") val idempotencyKey: String = "",
    @Json(name = "id") val id: String = ""
)

@JsonClass(generateAdapter = true)
data class ServerOrderDto(
    @Json(name = "id") val id: String = "",
    @Json(name = "buyer_id") val buyerId: String = "",
    @Json(name = "merchant_id") val merchantId: String = "",
    @Json(name = "product_id") val productId: String = "",
    @Json(name = "product_title") val productTitle: String = "",
    @Json(name = "quantity") val quantity: Int = 1,
    @Json(name = "unit_price") val unitPrice: Double = 0.0,
    @Json(name = "total_price") val totalPrice: Double = 0.0,
    @Json(name = "currency") val currency: String = "MAD",
    @Json(name = "status") val status: String = "pending",
    @Json(name = "created_at") val createdAt: String = ""
)

@JsonClass(generateAdapter = true)
data class CreateOrderResponse(
    @Json(name = "order") val order: ServerOrderDto = ServerOrderDto(),
    @Json(name = "duplicate") val duplicate: Boolean = false
)

@JsonClass(generateAdapter = true)
data class OrdersListResponse(
    @Json(name = "orders") val orders: List<ServerOrderDto> = emptyList(),
    @Json(name = "hasMore") val hasMore: Boolean = false
)

@JsonClass(generateAdapter = true)
data class UpdateOrderStatusRequest(
    @Json(name = "status") val status: String
)
