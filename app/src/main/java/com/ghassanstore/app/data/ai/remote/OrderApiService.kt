package com.ghassanstore.app.data.ai.remote
import com.ghassanstore.app.data.ai.dto.CreateOrderRequest
import com.ghassanstore.app.data.ai.dto.CreateOrderResponse
import com.ghassanstore.app.data.ai.dto.OrdersListResponse
import com.ghassanstore.app.data.ai.dto.ServerOrderDto
import com.ghassanstore.app.data.ai.dto.UpdateOrderStatusRequest
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.PATCH
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query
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
}
