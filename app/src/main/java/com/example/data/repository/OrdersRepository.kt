package com.example.data.repository
import com.example.core.security.SecureStorage
import com.example.data.database.ProductEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
data class Order(
    val id: String = UUID.randomUUID().toString(),
    val product: ProductEntity,
    val quantity: Int = 1,
    val status: String = "pending",
    val createdAt: Long = System.currentTimeMillis(),
    // Explicit retry identity: only a caller retrying the SAME logical
    // purchase (same token) dedupes onto a pending_sync row. Distinct
    // user-initiated purchases always mint a fresh order.
    val clientToken: String = ""
)
@Singleton
class OrdersRepository @Inject constructor(
    private val secureStorage: SecureStorage,
    private val orderApi: com.example.data.ai.remote.OrderApiService? = null,
    @com.example.core.common.ApplicationScope private val appScope: kotlinx.coroutines.CoroutineScope
) {
    private val _orders = MutableStateFlow<List<Order>>(emptyList())
    val orders: StateFlow<List<Order>> = _orders.asStateFlow()
    private val loaded = java.util.concurrent.atomic.AtomicBoolean(false)
    private val stateLock = Any()
    private fun ownerKey(owner: String = currentOwnerKey()): String = "${KEY_PREFIX}${owner}"
    private fun currentOwnerKey(): String =
        secureStorage.getString(SecureStorage.KEY_USER_ID, null)?.takeIf { it.isNotBlank() } ?: "anonymous"
    @Volatile private var loadedOwner: String? = null

    fun switchAccount(userId: String?) {
        val owner = userId?.takeIf { it.isNotBlank() } ?: "anonymous"
        synchronized(stateLock) {
            if (loaded.get() && loadedOwner == owner) return
            val persisted = loadOrders(owner)
            loadedOwner = owner
            loaded.set(true)
            _orders.value = persisted
        }
        persistInBackground(owner)
    }
    private fun loadOrders(owner: String = currentOwnerKey()): List<Order> {
        return try {
            val json = secureStorage.getString(ownerKey(owner), null) ?: return emptyList()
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
                            status = normalizeServerStatus(o.optString("status", "pending")),
                            createdAt = o.optLong("created_at", System.currentTimeMillis()),
                            clientToken = o.optString("client_token", "")
                        )
                    )
                }
            }
        } catch (_: Exception) { emptyList() }
    }
    private fun persist(orders: List<Order>, owner: String = currentOwnerKey()) {
        try {
            val arr = org.json.JSONArray()
            for (o in orders.take(MAX_ORDERS)) {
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
                        .put("client_token", o.clientToken)
                )
            }
            secureStorage.putString(ownerKey(owner), arr.toString())
        } catch (_: Exception) { }
    }
    private val persistMutex = kotlinx.coroutines.sync.Mutex()
    private val persistSeq = java.util.concurrent.atomic.AtomicLong(0L)
    private var lastWrittenSeq = 0L
    private fun persistInBackground(owner: String = currentOwnerKey()) {
        val (snapshot, seq) = synchronized(stateLock) {
            if (loadedOwner == owner) _orders.value to persistSeq.incrementAndGet() else null
        } ?: return
        appScope.launch(Dispatchers.IO) {
            persistMutex.withLock {
                if (seq < lastWrittenSeq) return@withLock
                persist(snapshot, owner)
                lastWrittenSeq = seq
            }
        }
    }
    private fun normalizeServerStatus(status: String): String = when (status.lowercase()) {
        "pending_sync" -> "pending_sync"
        "pending" -> "pending"
        "confirmed" -> "confirmed"
        "shipped" -> "shipped"
        "delivered" -> "delivered"
        "cancelled", "canceled" -> "cancelled"
        else -> "pending"
    }
    private fun parseCreatedAt(value: String, fallback: Long): Long {
        val raw = value.trim()
        if (raw.isEmpty()) return fallback
        raw.toLongOrNull()?.let { numeric ->
            return if (raw.length <= 10) numeric * 1_000L else numeric
        }
        val match = SERVER_TIMESTAMP.matchEntire(raw) ?: return fallback
        val year = match.groupValues[1].toIntOrNull() ?: return fallback
        val month = match.groupValues[2].toIntOrNull() ?: return fallback
        val day = match.groupValues[3].toIntOrNull() ?: return fallback
        val hour = match.groupValues[4].toIntOrNull() ?: return fallback
        val minute = match.groupValues[5].toIntOrNull() ?: return fallback
        val second = match.groupValues[6].toIntOrNull() ?: return fallback
        val fraction = match.groups[7]?.value.orEmpty().padEnd(3, '0').take(3).toIntOrNull() ?: 0
        if (month !in 1..12 || day !in 1..31 || hour !in 0..23 ||
            minute !in 0..59 || second !in 0..59 || fraction !in 0..999) return fallback

        val calendar = Calendar.getInstance(TimeZone.getTimeZone("UTC"), Locale.US)
        calendar.isLenient = false
        calendar.clear()
        calendar.set(year, month - 1, day, hour, minute, second)
        calendar.set(Calendar.MILLISECOND, fraction)
        val utcMillis = try { calendar.timeInMillis } catch (_: IllegalArgumentException) { return fallback }

        val offsetSign = match.groups[9]?.value
        if (offsetSign == null) return utcMillis
        val offsetHours = match.groups[10]?.value?.toIntOrNull() ?: return fallback
        val offsetMinutes = match.groups[11]?.value?.toIntOrNull() ?: 0
        if (offsetHours !in 0..23 || offsetMinutes !in 0..59) return fallback
        val offsetMillis = (offsetHours * 60L + offsetMinutes) * 60_000L *
            if (offsetSign == "+") 1L else -1L
        return utcMillis - offsetMillis
    }
    private fun serverOrderProduct(remote: com.example.data.ai.dto.ServerOrderDto): ProductEntity =
        ProductEntity(
            id = remote.productId,
            title = remote.productTitle,
            description = "",
            category = "",
            quantity = 0,
            price = remote.unitPrice,
            currency = remote.currency.ifBlank { "MAD" },
            logoUri = "",
            imagesUris = "",
            reelsUri = "",
            merchantId = remote.merchantId,
            merchantName = "",
            merchantPhone = ""
        )
    init {
        appScope.launch(Dispatchers.IO) {
            switchAccount(currentOwnerKey())
        }
    }
        suspend fun placeServerOrder(
        productId: String,
        quantity: Int,
        orderId: String
    ): com.example.data.ai.dto.ServerOrderDto? {
        val api = orderApi ?: return null
        if (productId.isBlank() || orderId.isBlank()) throw IllegalArgumentException("invalid_order")
        val q = quantity.coerceIn(1, 999)
        val response = api.createOrder(
            com.example.data.ai.dto.CreateOrderRequest(
                productId = productId,
                quantity = q,
                idempotencyKey = orderId,
                id = orderId
            )
        )
        if (!response.isSuccessful) {
            // A retry after a lost response may race with an order already committed.
            if (response.code() == 409) {
                val existing = runCatching { api.getOrder(orderId) }.getOrNull()
                if (existing?.isSuccessful == true) {
                    existing.body()?.order?.takeIf { it.id.isNotBlank() }?.let { return it }
                }
            }
            val serverCode = parseErrorCode(response)
            throw IllegalStateException(
                if (serverCode.isBlank()) "order_submit_http_${response.code()}"
                else "order_submit_http_${response.code()}:$serverCode"
            )
        }
        return response.body()?.order?.takeIf { it.id.isNotBlank() }
            ?: throw IllegalStateException("order_response_missing")
    }
    suspend fun submitOrder(
        product: ProductEntity,
        quantity: Int = 1,
        requireServer: Boolean = false,
        retryToken: String? = null
    ): Result<String> =
        withContext(Dispatchers.IO) {
            val owner = currentOwnerKey()
            switchAccount(owner)
            val qty = quantity.coerceIn(1, 999)
            val order = synchronized(stateLock) {
                // Dedupe ONLY an explicit retry of the same logical purchase
                // (same retryToken). The old (product, qty) match collapsed
                // two distinct intentional buys into the first order.
                _orders.value.firstOrNull {
                    it.status == "pending_sync" && retryToken != null && it.clientToken == retryToken
                } ?: Order(
                    product = product,
                    quantity = qty,
                    status = if (orderApi == null && !requireServer) "pending" else "pending_sync",
                    clientToken = retryToken.orEmpty()
                // M5: cap at insertion so memory never holds orders that the
                // 200-row persist cap would silently drop on process death.
                ).also { _orders.value = (listOf(it) + _orders.value).take(MAX_ORDERS) }
            }
            persistInBackground(owner)
            val api = orderApi ?: return@withContext if (requireServer) {
                Result.failure(IllegalStateException("order_api_unavailable"))
            } else {
                Result.success(order.id)
            }
            try {
                val server = placeServerOrder(product.id, qty, order.id)
                    ?: throw IllegalStateException("order_api_unavailable")
                synchronized(stateLock) {
                    val base = if (loadedOwner == owner) _orders.value else loadOrders(owner)
                    val next = base.map {
                        if (it.id == order.id) it.copy(
                            id = server.id,
                            status = normalizeServerStatus(server.status),
                            createdAt = parseCreatedAt(server.createdAt, it.createdAt)
                        ) else it
                    }
                    if (loadedOwner == owner) _orders.value = next
                }
                persistInBackground(owner)
                Result.success(server.id)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                synchronized(stateLock) {
                    val base = if (loadedOwner == owner) _orders.value else loadOrders(owner)
                    val next = base.map { if (it.id == order.id) it.copy(status = "pending_sync") else it }
                    if (loadedOwner == owner) _orders.value = next
                }
                // Keep the same ID so a later retry cannot create a duplicate order.
                persistInBackground(owner)
                Result.failure(e)
            }
        }
    fun addOrder(product: ProductEntity, quantity: Int = 1) {
        val owner = currentOwnerKey()
        switchAccount(owner)
        val order = Order(
            product = product,
            quantity = quantity.coerceIn(1, 999),
            status = if (orderApi == null) "pending" else "pending_sync"
        )
        synchronized(stateLock) {
            _orders.value = (listOf(order) + _orders.value).take(MAX_ORDERS)
        }
        persistInBackground(owner)
        if (orderApi == null) return
        appScope.launch(Dispatchers.IO) {
            try {
                val server = placeServerOrder(product.id, order.quantity, order.id) ?: return@launch
                synchronized(stateLock) {
                    val base = if (loadedOwner == owner) _orders.value else loadOrders(owner)
                    val next = base.map {
                        if (it.id == order.id) it.copy(id = server.id, status = normalizeServerStatus(server.status),
                            createdAt = parseCreatedAt(server.createdAt, it.createdAt)) else it
                    }
                    if (loadedOwner == owner) _orders.value = next
                }
                persistInBackground(owner)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                // Retain the local pending_sync row; the UI must not lose the order on a timeout.
            }
        }
    }
    fun removeOrder(orderId: String) {
        val owner = currentOwnerKey()
        synchronized(stateLock) {
            _orders.value = _orders.value.filter { it.id != orderId }
        }
        persistInBackground(owner)
    }
    fun updateStatus(orderId: String, status: String) {
        if (status !in setOf("pending", "pending_sync", "confirmed", "shipped", "delivered", "cancelled")) return
        val owner = currentOwnerKey()
        var previousStatus: String? = null
        synchronized(stateLock) {
            _orders.value = _orders.value.map {
                if (it.id == orderId) {
                    previousStatus = it.status
                    it.copy(status = status)
                } else it
            }
        }
        persistInBackground(owner)
        // Push the transition to the server as well: a local-only update never
        // restored stock on cancellation and other devices never saw it.
        val api = orderApi ?: return
        if (orderId.startsWith("local_") || orderId.startsWith("pending_")) return
        // A pending_sync order has no server row yet: pushing a status PUT
        // with the client UUID 404s and the rollback below reverts the local
        // change. flushPendingSync creates the row first; only then do
        // transitions belong on the server.
        if (previousStatus == "pending_sync") return
        val previous = previousStatus
        appScope.launch(Dispatchers.IO) {
            val ok = try {
                api.updateStatus(orderId, com.example.data.ai.dto.UpdateOrderStatusRequest(status)).isSuccessful
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
            if (!ok && previous != null) {
                synchronized(stateLock) {
                    _orders.value = _orders.value.map {
                        if (it.id == orderId && it.status == status) it.copy(status = previous) else it
                    }
                }
                persistInBackground(owner)
            }
        }
    }
    fun clearAll() {
        val owner = currentOwnerKey()
        synchronized(stateLock) {
            loadedOwner = owner
            loaded.set(true)
            _orders.value = emptyList()
        }
        persistInBackground(owner)
    }
    private val flushMutex = kotlinx.coroutines.sync.Mutex()

    /**
     * Retry every locally-queued pending_sync order against the server.
     * Orders placed offline (or whose submit response was lost) previously
     * stayed pending_sync forever — nothing ever retried them. The local id
     * doubles as the server idempotency key, so a retry after an ambiguous
     * failure dedupes instead of double-ordering.
     */
    suspend fun flushPendingSync(): Int = withContext(Dispatchers.IO) {
        if (orderApi == null) return@withContext 0
        if (!flushMutex.tryLock()) return@withContext 0
        try {
            val owner = currentOwnerKey()
            switchAccount(owner)
            val pending = synchronized(stateLock) { _orders.value.filter { it.status == "pending_sync" } }
            var flushed = 0
            for (local in pending) {
                if (local.product.id.isBlank()) continue
                val server = try {
                    placeServerOrder(local.product.id, local.quantity, local.id)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                } ?: continue
                synchronized(stateLock) {
                    val base = if (loadedOwner == owner) _orders.value else loadOrders(owner)
                    val next = base.map {
                        if (it.id == local.id) it.copy(
                            id = server.id,
                            status = normalizeServerStatus(server.status),
                            createdAt = parseCreatedAt(server.createdAt, it.createdAt)
                        ) else it
                    }
                    if (loadedOwner == owner) _orders.value = next
                }
                flushed++
            }
            if (flushed > 0) persistInBackground(owner)
            flushed
        } finally {
            flushMutex.unlock()
        }
    }

    suspend fun refreshOrders(): Boolean {
        val api = orderApi ?: return false
        val owner = currentOwnerKey()
        switchAccount(owner)
        try {
            val response = api.listOrders("buyer", 100, 0)
            if (!response.isSuccessful) return false
            val remoteOrders = response.body()?.orders ?: return false
            synchronized(stateLock) {
                val next = _orders.value.toMutableList()
                for (remote in remoteOrders) {
                    if (remote.id.isBlank()) continue
                    val index = next.indexOfFirst { it.id == remote.id }
                    val existing = if (index >= 0) next[index] else null
                    val baseTime = existing?.createdAt ?: System.currentTimeMillis()
                    val serverOrder = Order(
                        id = remote.id,
                        product = existing?.product ?: serverOrderProduct(remote),
                        quantity = remote.quantity.coerceIn(1, 999),
                        status = normalizeServerStatus(remote.status),
                        createdAt = parseCreatedAt(remote.createdAt, baseTime)
                    )
                    if (index >= 0) next[index] = serverOrder else next.add(serverOrder)
                }
                _orders.value = next.distinctBy { it.id }.sortedByDescending { it.createdAt }.take(MAX_ORDERS)
            }
            persistInBackground(owner)
            // Opportunistically retry offline-queued orders now that the
            // server listing succeeded (connectivity is back by definition).
            flushPendingSync()
            return true
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) { return false }
    }
    fun getOrdersCount(): Int = _orders.value.size
    companion object {
        private const val KEY_PREFIX = "orders_json_"
        const val MAX_ORDERS = 200
        private val SERVER_TIMESTAMP = Regex(
            """^(\d{4})-(\d{2})-(\d{2})[ T](\d{2}):(\d{2}):(\d{2})(?:\.(\d+))?(Z|([+-])(\d{2})(?::?(\d{2}))?)?$"""
        )
    }
}
