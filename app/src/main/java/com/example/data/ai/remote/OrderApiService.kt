package com.example.data.ai.remote

import com.example.data.ai.dto.CreateOrderRequest
import com.example.data.ai.dto.CreateOrderResponse
import com.example.data.ai.dto.OrdersListResponse
import com.example.data.ai.dto.ServerOrderDto
import com.example.data.ai.dto.UpdateOrderStatusRequest
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.PATCH
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query

/**
 * P0 FIX: server-side orders API — matches OrderController.h routes.
 * All calls require Bearer auth (added by NetworkModule interceptor).
 */
interface OrderApiService {
    @POST("api/v1/orders")
    suspend fun createOrder(@Body request: CreateOrderRequest): Response<CreateOrderResponse>

    @GET("api/v1/orders")
    suspend fun listOrders(
        @Query("role") role: String = "buyer",
        @Query("limit") limit: Int = 50,
        @Query("offset") offset: Int = 0
    ): Response<OrdersListResponse>

    @GET("api/v1/orders/{id}")
    suspend fun getOrder(@Path("id") orderId: String): Response<CreateOrderResponse>

    @PATCH("api/v1/orders/{id}/status")
    suspend fun updateStatus(
        @Path("id") orderId: String,
        @Body request: UpdateOrderStatusRequest
    ): Response<CreateOrderResponse>

    @POST("api/v1/orders/{id}/status")
    suspend fun updateStatusPost(
        @Path("id") orderId: String,
        @Body request: UpdateOrderStatusRequest
    ): Response<CreateOrderResponse>
}
