package com.ghassanstore.app.data.repository
import com.ghassanstore.app.core.security.SecureStorage
import com.ghassanstore.app.data.database.ProductEntity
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
    val clientToken: String = ""
)
@Singleton
class OrdersRepository @Inject constructor(
    private val secureStorage: SecureStorage,
    private val orderApi: com.ghassanstore.app.data.ai.remote.OrderApiService? = null,
    @com.ghassanstore.app.core.common.ApplicationScope private val appScope: kotlinx.coroutines.CoroutineScope
) {
    private val _orders = MutableStateFlow<List<Order>>(emptyList())
    val orders: StateFlow<List<Order>> = _orders.asStateFlow()
    private val loaded = java.util.concurrent.atomic.AtomicBoolean(false)
    private val stateLock = Any()
    private fun ownerKey(owner: String = currentOwnerKey()): String = "${KEY_PREFIX}${owner}"
    @Volatile private var boundOwner: String? = null
    private fun currentOwnerKey(): String = boundOwner?.takeIf { it.isNotBlank() } ?: "anonymous"
    @Volatile private var loadedOwner: String? = null
    fun bindOwner(userId: String?) {
        val owner = userId?.takeIf { it.isNotBlank() } ?: "anonymous"
        boundOwner = owner
        appScope.launch(Dispatchers.IO) { switchAccountBlocking(owner) }
    }
    suspend fun switchAccountAsync(userId: String?) {
        val owner = userId?.takeIf { it.isNotBlank() } ?: "anonymous"
        boundOwner = owner
        withContext(Dispatchers.IO) { switchAccountBlocking(owner) }
    }
    fun switchAccount(userId: String?) {
        bindOwner(userId)
    }
    private fun switchAccountBlocking(owner: String) {
        synchronized(stateLock) {
            if (loaded.get() && loadedOwner == owner) return
            val persisted = loadOrders(owner)
            loadedOwner = owner
            loaded.set(true)
            _orders.value = persisted
        }
    }
    private fun loadOrders(owner: String = currentOwnerKey()): List<Order> {
        val json = try {
            secureStorage.getString(ownerKey(owner), null) ?: return emptyList()
        } catch (_: Exception) {
            return emptyList()
        }
        if (json.isBlank()) return emptyList()
        return try {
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
                                reelsUri = p.optString("reels_uri", ""),
                                merchantId = p.optString("merchant_id", ""),
                                merchantName = p.optString("merchant_name", ""),
                                merchantPhone = p.optString("merchant_phone", ""),
                                likes = p.optInt("likes", 0),
                                rating = p.optDouble("rating", 0.0).toFloat(),
                                dateAdded = p.optLong("date_added", 0L),
                                latitude = p.optDouble("latitude", 0.0),
                                longitude = p.optDouble("longitude", 0.0),
                                address = p.optString("address", ""),
                                commercialZone = p.optString("commercial_zone", ""),
                                facebookLink = p.optString("facebook_link", ""),
                                instagramLink = p.optString("instagram_link", ""),
                                whatsappNumber = p.optString("whatsapp_number", ""),
                                barcodeValue = p.optString("barcode_value", ""),
                                barcodeImageUri = p.optString("barcode_image_uri", ""),
                                barcodeType = p.optString("barcode_type", ""),
                                isVisible = p.optBoolean("is_visible", false),
                                moderationStatus = p.optString("moderation_status", "unknown")
                            ),
                            quantity = o.optInt("quantity", 1).coerceIn(1, 999),
                            status = normalizeServerStatus(o.optString("status", "pending")),
                            createdAt = o.optLong("created_at", System.currentTimeMillis()),
                            clientToken = o.optString("client_token", "")
                        )
                    )
                }
            }
        } catch (e: Exception) {
            android.util.Log.w("Orders", "corrupt orders JSON for owner=$owner, quarantining", e)
            try {
                val backupKey = ownerKey(owner) + "_corrupt"
                if (secureStorage.getString(backupKey, null).isNullOrBlank()) {
                    secureStorage.putString(backupKey, json)
                }
                secureStorage.remove(ownerKey(owner))
            } catch (_: Exception) {}
            emptyList()
        }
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
                    .put("reels_uri", o.product.reelsUri)
                    .put("likes", o.product.likes)
                    .put("rating", o.product.rating.toDouble())
                    .put("date_added", o.product.dateAdded)
                    .put("latitude", o.product.latitude)
                    .put("longitude", o.product.longitude)
                    .put("address", o.product.address)
                    .put("commercial_zone", o.product.commercialZone)
                    .put("facebook_link", o.product.facebookLink)
                    .put("instagram_link", o.product.instagramLink)
                    .put("whatsapp_number", o.product.whatsappNumber)
                    .put("barcode_value", o.product.barcodeValue)
                    .put("barcode_image_uri", o.product.barcodeImageUri)
                    .put("barcode_type", o.product.barcodeType)
                    .put("is_visible", o.product.isVisible)
                    .put("moderation_status", o.product.moderationStatus)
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
    private suspend fun persistNow(owner: String) {
        val (snapshot, seq) = synchronized(stateLock) {
            if (loadedOwner == owner) _orders.value to persistSeq.incrementAndGet() else null
        } ?: return
        withContext(Dispatchers.IO) {
            persistMutex.withLock {
                if (seq < lastWrittenSeq) return@withLock
                persist(snapshot, owner)
                lastWrittenSeq = seq
            }
        }
    }
    private suspend fun persistForOwner(owner: String, snapshot: List<Order>) {
        withContext(Dispatchers.IO) {
            persistMutex.withLock {
                persist(snapshot.take(MAX_ORDERS), owner)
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
    private fun serverOrderProduct(remote: com.ghassanstore.app.data.ai.dto.ServerOrderDto): ProductEntity =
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
            boundOwner = currentOwnerKey()
            switchAccountBlocking(currentOwnerKey())
        }
    }
        suspend fun placeServerOrder(
        productId: String,
        quantity: Int,
        orderId: String
    ): com.ghassanstore.app.data.ai.dto.ServerOrderDto? {
        val api = orderApi ?: return null
        if (productId.isBlank() || orderId.isBlank()) throw IllegalArgumentException("invalid_order")
        val q = quantity.coerceIn(1, 999)
        val response = api.createOrder(
            com.ghassanstore.app.data.ai.dto.CreateOrderRequest(
                productId = productId,
                quantity = q,
                idempotencyKey = orderId,
                id = orderId
            )
        )
        if (!response.isSuccessful) {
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
            boundOwner = owner
            switchAccountBlocking(owner)
            val qty = quantity.coerceIn(1, 999)
            val order = synchronized(stateLock) {
                _orders.value.firstOrNull {
                    it.status == "pending_sync" && retryToken != null && it.clientToken == retryToken
                } ?: Order(
                    product = product,
                    quantity = qty,
                    status = if (orderApi == null && !requireServer) "pending" else "pending_sync",
                    clientToken = retryToken.orEmpty()
                ).also { _orders.value = (listOf(it) + _orders.value).take(MAX_ORDERS) }
            }
            persistNow(owner)
            val api = orderApi ?: return@withContext if (requireServer) {
                val mapped = synchronized(stateLock) {
                    val base = if (loadedOwner == owner) _orders.value else loadOrders(owner)
                    val filtered = base.filter { it.id != order.id }
                    if (loadedOwner == owner) _orders.value = filtered
                    filtered
                }
                persistForOwner(owner, mapped)
                Result.failure(IllegalStateException("order_api_unavailable"))
            } else {
                Result.success(order.id)
            }
            try {
                val server = placeServerOrder(product.id, qty, order.id)
                    ?: throw IllegalStateException("order_api_unavailable")
                val next = synchronized(stateLock) {
                    val base = if (loadedOwner == owner) _orders.value else loadOrders(owner)
                    val mapped = base.map {
                        if (it.id == order.id) it.copy(
                            id = server.id,
                            status = normalizeServerStatus(server.status),
                            createdAt = parseCreatedAt(server.createdAt, it.createdAt)
                        ) else it
                    }.distinctBy { it.id }
                    if (loadedOwner == owner) _orders.value = mapped
                    mapped
                }
                persistForOwner(owner, next)
                Result.success(server.id)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                val next = synchronized(stateLock) {
                    val base = if (loadedOwner == owner) _orders.value else loadOrders(owner)
                    val mapped = base.map { if (it.id == order.id) it.copy(status = "pending_sync") else it }
                    if (loadedOwner == owner) _orders.value = mapped
                    mapped
                }
                persistForOwner(owner, next)
                Result.failure(e)
            }
        }
    fun addOrder(product: ProductEntity, quantity: Int = 1) {
        val owner = currentOwnerKey()
        boundOwner = owner
        val order = Order(
            product = product,
            quantity = quantity.coerceIn(1, 999),
            status = if (orderApi == null) "pending" else "pending_sync"
        )
        appScope.launch(Dispatchers.IO) {
            switchAccountBlocking(owner)
            synchronized(stateLock) {
                if (loadedOwner == owner) {
                    _orders.value = (listOf(order) + _orders.value).take(MAX_ORDERS)
                }
            }
            persistNow(owner)
            if (orderApi == null) return@launch
            try {
                val server = placeServerOrder(product.id, order.quantity, order.id) ?: return@launch
                val next = synchronized(stateLock) {
                    val base = if (loadedOwner == owner) _orders.value else loadOrders(owner)
                    val mapped = base.map {
                        if (it.id == order.id) it.copy(id = server.id, status = normalizeServerStatus(server.status),
                            createdAt = parseCreatedAt(server.createdAt, it.createdAt)) else it
                    }.distinctBy { it.id }
                    if (loadedOwner == owner) _orders.value = mapped
                    mapped
                }
                persistForOwner(owner, next)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
            }
        }
    }
    fun removeOrder(orderId: String) {
        val owner = currentOwnerKey()
        val removed = synchronized(stateLock) {
            val found = _orders.value.firstOrNull { it.id == orderId }
            _orders.value = _orders.value.filter { it.id != orderId }
            found
        } ?: return
        persistInBackground(owner)
        val api = orderApi ?: return
        if (removed.status == "pending_sync") return
        appScope.launch(Dispatchers.IO) {
            val ok = try {
                api.updateStatus(orderId, com.ghassanstore.app.data.ai.dto.UpdateOrderStatusRequest("cancelled")).isSuccessful
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
              catch (_: Exception) { false }
            if (!ok && loadedOwner == owner) {
                synchronized(stateLock) {
                    if (_orders.value.none { it.id == orderId }) {
                        _orders.value = (listOf(removed) + _orders.value).take(MAX_ORDERS)
                    }
                }
                persistInBackground(owner)
            }
        }
    }
    fun updateStatus(orderId: String, status: String) {
        if (status !in setOf("pending", "pending_sync", "confirmed", "shipped", "delivered", "cancelled")) return
        val owner = currentOwnerKey()
        var previousStatus: String? = null
        var found = false
        synchronized(stateLock) {
            if (loadedOwner != owner) return
            _orders.value = _orders.value.map {
                if (it.id == orderId) {
                    found = true
                    previousStatus = it.status
                    it.copy(status = status)
                } else it
            }
        }
        if (!found) return
        persistInBackground(owner)
        val api = orderApi ?: return
        if (orderId.startsWith("local_") || orderId.startsWith("pending_")) return
        if (previousStatus == "pending_sync") return
        val previous = previousStatus
        appScope.launch(Dispatchers.IO) {
            val ok = try {
                api.updateStatus(orderId, com.ghassanstore.app.data.ai.dto.UpdateOrderStatusRequest(status)).isSuccessful
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
            if (!ok && previous != null) {
                synchronized(stateLock) {
                    if (loadedOwner == owner) {
                        _orders.value = _orders.value.map {
                            if (it.id == orderId && it.status == status) it.copy(status = previous) else it
                        }
                    }
                }
                if (loadedOwner == owner) persistInBackground(owner)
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
    suspend fun flushPendingSync(): Int = withContext(Dispatchers.IO) {
        if (orderApi == null) return@withContext 0
        if (!flushMutex.tryLock()) return@withContext 0
        try {
            val owner = currentOwnerKey()
            boundOwner = owner
            switchAccountBlocking(owner)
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
                val next = synchronized(stateLock) {
                    val base = if (loadedOwner == owner) _orders.value else loadOrders(owner)
                    val mapped = base.map {
                        if (it.id == local.id) it.copy(
                            id = server.id,
                            status = normalizeServerStatus(server.status),
                            createdAt = parseCreatedAt(server.createdAt, it.createdAt)
                        ) else it
                    }.distinctBy { it.id }
                    if (loadedOwner == owner) _orders.value = mapped
                    mapped
                }
                persistForOwner(owner, next)
                flushed++
            }
            flushed
        } finally {
            flushMutex.unlock()
        }
    }

    suspend fun refreshOrders(): Boolean {
        val api = orderApi ?: return false
        return withContext(Dispatchers.IO) {
            val owner = currentOwnerKey()
            boundOwner = owner
            switchAccountBlocking(owner)
            try {
                flushPendingSync()
                val remoteOrders = mutableListOf<com.ghassanstore.app.data.ai.dto.ServerOrderDto>()
                var pageFailed = false
                for (role in listOf("buyer", "merchant")) {
                    var offset = 0
                    while (offset < 500) {
                        val response = api.listOrders(role, 100, offset)
                        if (!response.isSuccessful) {
                            if (role == "buyer" && remoteOrders.isEmpty()) pageFailed = true
                            break
                        }
                        val page = response.body()?.orders ?: break
                        remoteOrders.addAll(page)
                        if (page.size < 100) break
                        offset += 100
                    }
                }
                if (pageFailed && remoteOrders.isEmpty()) return@withContext false
                val next = synchronized(stateLock) {
                    if (loadedOwner != owner) {
                        return@synchronized loadOrders(owner)
                    }
                    val merged = _orders.value.toMutableList()
                    for (remote in remoteOrders) {
                        if (remote.id.isBlank()) continue
                        val index = merged.indexOfFirst { it.id == remote.id }
                        val existing = if (index >= 0) merged[index] else null
                        val baseTime = existing?.createdAt ?: System.currentTimeMillis()
                        val serverOrder = Order(
                            id = remote.id,
                            product = existing?.product ?: serverOrderProduct(remote),
                            quantity = remote.quantity.coerceIn(1, 999),
                            status = normalizeServerStatus(remote.status),
                            createdAt = parseCreatedAt(remote.createdAt, baseTime),
                            clientToken = existing?.clientToken.orEmpty()
                        )
                        if (index >= 0) merged[index] = serverOrder else merged.add(serverOrder)
                    }
                    val deduped = merged.distinctBy { it.id }
                        .sortedByDescending { it.createdAt }.take(MAX_ORDERS)
                    _orders.value = deduped
                    deduped
                }
                persistForOwner(owner, next)
                true
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) { false }
        }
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
