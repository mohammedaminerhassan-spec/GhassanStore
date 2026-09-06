package com.example.data.repository

import androidx.paging.ExperimentalPagingApi
import androidx.paging.LoadType
import androidx.paging.PagingState
import androidx.paging.RemoteMediator
import com.example.data.ai.remote.AiApiService
import com.example.data.database.ProductEntity
import com.example.data.database.ShopDao

/**
 * P1 cursor-feed RemoteMediator skeleton: server is cursor-based
 * (X-Next-Cursor / X-Has-More headers), it ignores ?page=.
 *
 * Wiring TODO (backend contract is stable, UI still uses manual
 * ShopRepository.syncProductsFromServer loop capped at 5 pages for the
 * feed + 50 for background sync):
 *  1. Expose RemoteMediator via Pager(config, remoteMediator=this) in DI.
 *  2. Persist next-cursor per query in DataStore (currently in-memory only).
 *  3. Handle REFRESH vs APPEND with stored cursor; stop when X-Has-More=false.
 */
@OptIn(ExperimentalPagingApi::class)
class ProductRemoteMediator(
    private val aiApiService: AiApiService,
    private val shopDao: ShopDao,
    private val query: String = "",
    private val category: String? = null,
    private val merchantId: String? = null
) : RemoteMediator<String, ProductEntity>() {

    private var nextCursor: String? = null
    private var hasMore: Boolean = true

    override suspend fun load(
        loadType: LoadType,
        state: PagingState<String, ProductEntity>
    ): MediatorResult {
        try {
            if (loadType == LoadType.REFRESH) {
                nextCursor = null
                hasMore = true
            }
            if (loadType == LoadType.APPEND && !hasMore) {
                return MediatorResult.Success(endOfPaginationReached = true)
            }
            // Backward compat: null cursor == first page.
            val cursor = if (loadType == LoadType.REFRESH) null else nextCursor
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
            // TODO: insert mapped entities into Room in a transaction.
            val headers = res.headers()
            nextCursor = (headers["X-Next-Cursor"] ?: headers["x-next-cursor"])?.takeIf { it.isNotBlank() }
            val hasMoreHeader = headers["X-Has-More"] ?: headers["x-has-more"]
            hasMore = when {
                hasMoreHeader != null -> hasMoreHeader.equals("true", ignoreCase = true)
                else -> nextCursor != null && dtos.isNotEmpty()
            }
            return MediatorResult.Success(endOfPaginationReached = !hasMore)
        } catch (e: Exception) {
            return MediatorResult.Error(e)
        }
    }
}
