package com.example.data.repository

import androidx.paging.ExperimentalPagingApi
import androidx.paging.LoadType
import androidx.paging.PagingState
import androidx.paging.RemoteMediator
import com.example.data.ai.remote.AiApiService
import com.example.data.database.ProductEntity

/**
 * P4 production RemoteMediator: cursor-based network ↔ Room offline cache.
 *
 * - REFRESH يعيد من null (لا حذف أبداً: صفوف local_ المعلقة محمية).
 * - APPEND يتابع بالكورسر المحفوظ لكل استعلام (يبقى بعد موت العملية).
 * - PREPEND منتهٍ دوماً (cursor أمامي فقط).
 * - الإدخال REPLACE دفعي داخل معاملة عبر ShopRepository (بلا حذف).
 * - مفاتيح الكورسر per-query: "mediator:" + hash(query|category|merchant).
 */
@OptIn(ExperimentalPagingApi::class)
class ProductRemoteMediator(
    private val aiApiService: AiApiService,
    private val shopRepository: ShopRepository,
    private val query: String = "",
    private val category: String? = null,
    private val merchantId: String? = null
) : RemoteMediator<String, ProductEntity>() {

    private val feedKey: String =
        "mediator:" + (query + "|" + (category ?: "") + "|" + (merchantId ?: "")).hashCode().toString(16)

    override suspend fun load(
        loadType: LoadType,
        state: PagingState<String, ProductEntity>
    ): MediatorResult {
        try {
            if (loadType == LoadType.PREPEND) {
                return MediatorResult.Success(endOfPaginationReached = true)
            }
            // REFRESH يبدأ من الأولى وينسى الكورسر؛ APPEND يستأنف المحفوظ
            // (موت العملية لا يعيد التحميل من الصفر).
            val cursor: String? = if (loadType == LoadType.REFRESH) {
                try { shopRepository.storeCursor(feedKey, null) } catch (_: Exception) {}
                null
            } else {
                try { shopRepository.getStoredCursor(feedKey) } catch (_: Exception) { null }
            }
            val res = aiApiService.getProducts(
                page = null,
                limit = state.config.pageSize.coerceIn(10, 50),
                cursor = cursor,
                merchantId = merchantId,
                category = category,
                search = query.ifBlank { null }
            )
            if (!res.isSuccessful) return MediatorResult.Error(Exception("Server ${res.code()}"))
            val dtos = res.body() ?: emptyList()
            try {
                shopRepository.upsertNetworkProducts(dtos)
            } catch (_: Exception) { /* الكاش اختياري: الصفحة معروضة من الذاكرة */ }
            val headers = res.headers()
            val nextCursor = (headers["X-Next-Cursor"] ?: headers["x-next-cursor"])?.takeIf { it.isNotBlank() }
            val hasMoreHeader = headers["X-Has-More"] ?: headers["x-has-more"]
            val hasMore = when {
                hasMoreHeader != null -> hasMoreHeader.equals("true", ignoreCase = true)
                else -> nextCursor != null && dtos.isNotEmpty()
            }
            try {
                shopRepository.storeCursor(feedKey, if (hasMore) nextCursor else null)
            } catch (_: Exception) {}
            return MediatorResult.Success(endOfPaginationReached = !hasMore)
        } catch (e: Exception) {
            return MediatorResult.Error(e)
        }
    }
}
