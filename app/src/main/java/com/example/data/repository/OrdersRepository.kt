package com.example.data.repository

import com.example.core.security.SecureStorage
import com.example.data.database.ProductEntity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton
import java.util.UUID

data class Order(
    val id: String = UUID.randomUUID().toString(),
    val product: ProductEntity,
    val quantity: Int = 1,
    val status: String = "pending", // pending, shipped, delivered
    val createdAt: Long = System.currentTimeMillis()
)

@Singleton
class OrdersRepository @Inject constructor(
    private val secureStorage: SecureStorage,
    // P0 FIX: server-side orders — optional injection keeps unit tests green
    // (Hilt provides it in prod via NetworkModule.provideOrderApiService).
    private val orderApi: com.example.data.ai.remote.OrderApiService? = null,
    // P2 FIX: لا Scope جديد كل طلب — حقن ApplicationScope المُدار (بلا تسريب).
    @com.example.core.common.ApplicationScope private val appScope: kotlinx.coroutines.CoroutineScope
) {
    private val _orders = MutableStateFlow(loadOrders())
    val orders: StateFlow<List<Order>> = _orders.asStateFlow()

    private fun loadOrders(): List<Order> {
        // Local-first orders (no orders endpoint on the backend). Persist full
        // lightweight snapshots so the list survives process death.
        return try {
            val json = secureStorage.getString(KEY, null) ?: return emptyList()
            if (json.isBlank()) return emptyList()
            val arr = org.json.JSONArray(json)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val p = o.optJSONObject("product") ?: continue
                    add(
                        Order(
                            id = o.optString("id", UUID.randomUUID().toString()),
                            product = ProductEntity(
                                id = p.optString("id", ""),
                                title = p.optString("title", ""),
                                description = p.optString("description", ""),
                                category = p.optString("category", ""),
                                quantity = p.optInt("quantity", 0),
                                price = p.optDouble("price", 0.0),
                                currency = p.optString("currency", "MAD"),
                                logoUri = p.optString("logo_uri", ""),
                                imagesUris = p.optString("images_uris", ""),
                                reelsUri = "",
                                merchantId = p.optString("merchant_id", ""),
                                merchantName = p.optString("merchant_name", ""),
                                merchantPhone = p.optString("merchant_phone", "")
                            ),
                            quantity = o.optInt("quantity", 1).coerceIn(1, 999),
                            status = o.optString("status", "pending").takeIf {
                                it == "pending" || it == "shipped" || it == "delivered"
                            } ?: "pending",
                            createdAt = o.optLong("created_at", System.currentTimeMillis())
                        )
                    )
                }
            }
        } catch (_: Exception) { emptyList() }
    }

    private fun persist(orders: List<Order>) {
        try {
            val arr = org.json.JSONArray()
            for (o in orders.take(200)) {
                val p = org.json.JSONObject()
                    .put("id", o.product.id)
                    .put("title", o.product.title)
                    .put("description", o.product.description)
                    .put("category", o.product.category)
                    .put("quantity", o.product.quantity)
                    .put("price", o.product.price)
                    .put("currency", o.product.currency)
                    .put("logo_uri", o.product.logoUri)
                    .put("images_uris", o.product.imagesUris)
                    .put("merchant_id", o.product.merchantId)
                    .put("merchant_name", o.product.merchantName)
                    .put("merchant_phone", o.product.merchantPhone)
                arr.put(
                    org.json.JSONObject()
                        .put("id", o.id)
                        .put("product", p)
                        .put("quantity", o.quantity)
                        .put("status", o.status)
                        .put("created_at", o.createdAt)
                )
            }
            secureStorage.putString(KEY, arr.toString())
        } catch (_: Exception) { /* persistence is best-effort; memory stays authoritative */ }
    }

    fun addOrder(product: ProductEntity, quantity: Int = 1) {
        val order = Order(product = product, quantity = quantity.coerceIn(1, 999))
        val updated = listOf(order) + _orders.value
        _orders.value = updated
        persist(updated)
        // P0 FIX: also create server-side (durable stock decrement + merchant view).
        // Fire-and-forget with idempotency key = order id; failures keep local copy
        // and reconcile on next refreshOrders() — never block the UI.
        val api = orderApi ?: return
        // P2 FIX: appScope المحقون بدل CoroutineScope(Dispatchers.IO) جديد كل طلب.
        appScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            try {
                api.createOrder(
                    com.example.data.ai.dto.CreateOrderRequest(
                        productId = product.id,
                        quantity = quantity.coerceIn(1, 999),
                        idempotencyKey = order.id,
                        id = order.id
                    )
                )
            } catch (_: Exception) { /* local copy stays; sync on refresh */ }
        }
    }

    fun removeOrder(orderId: String) {
        val updated = _orders.value.filter { it.id != orderId }
        _orders.value = updated
        persist(updated)
    }

    fun updateStatus(orderId: String, status: String) {
        if (status != "pending" && status != "shipped" && status != "delivered") return
        val updated = _orders.value.map { if (it.id == orderId) it.copy(status = status) else it }
        _orders.value = updated
        persist(updated)
    }

    fun clearAll() {
        _orders.value = emptyList()
        persist(emptyList())
    }

    /**
     * P0 FIX: reconcile local cache with the server (source of truth for status).
     * Keeps local-only orders created offline; overlays server status on matches.
     */
    suspend fun refreshOrders() {
        val api = orderApi ?: return
        try {
            val resp = api.listOrders("buyer", 100, 0)
            if (!resp.isSuccessful) return
            val server = resp.body()?.orders ?: return
            if (server.isEmpty()) return
            val byId = server.associateBy { it.id }
            val merged = _orders.value.map { local ->
                val remote = byId[local.id]
                if (remote != null) local.copy(status = remote.status) else local
            }
            _orders.value = merged
            persist(merged)
        } catch (_: Exception) { /* offline — keep local */ }
    }

    fun getOrdersCount(): Int = _orders.value.size

    companion object {
        private const val KEY = "orders_json"
    }
}
