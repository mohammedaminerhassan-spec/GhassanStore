package com.example.data.repository
import androidx.paging.PagingSource
import androidx.paging.PagingState
import com.example.data.ai.remote.AiApiService
import com.example.data.database.ProductEntity
class ServerProductPagingSource(
    private val aiApiService: AiApiService,
    private val query: String = "",
    private val category: String? = null,
    private val merchantId: String? = null
) : PagingSource<String, ProductEntity>() {
    override fun getRefreshKey(state: PagingState<String, ProductEntity>): String? = null
    override suspend fun load(params: LoadParams<String>): LoadResult<String, ProductEntity> {
        return try {
            val cursor = params.key
            val limit = params.loadSize.coerceIn(10, 50)
            val res = aiApiService.getProducts(
                page = null,
                limit = limit,
                cursor = cursor,
                search = query.ifBlank { null },
                category = category,
                merchantId = merchantId
            )
            if (!res.isSuccessful) {
                // Surface the backend's shed hint in the error so Paging
                // retry/UI copy can back off instead of instant-retrying (H1).
                val retryAfter = parseRetryAfterSeconds(res.headers())
                return LoadResult.Error(
                    Exception("Server ${res.code()}" + if (retryAfter != null) " retry-after=${retryAfter}s" else "")
                )
            }
            val dtos = res.body() ?: emptyList()
            val headers = res.headers()
            val nextCursor = (headers["X-Next-Cursor"] ?: headers["x-next-cursor"])?.takeIf { it.isNotBlank() }
            val hasMoreHeader = headers["X-Has-More"] ?: headers["x-has-more"]
            val hasMore = when {
                hasMoreHeader != null -> hasMoreHeader.equals("true", ignoreCase = true)
                else -> nextCursor != null && dtos.isNotEmpty()
            }
            if (hasMore && nextCursor == null) {
                android.util.Log.w("Paging", "hasMore=true without X-Next-Cursor (q=$query)")
            }
            val entities = dtos.map { dto ->
                ProductEntity(
                    id = dto.id, title = dto.title, description = dto.description,
                    category = dto.category, quantity = dto.quantity, price = dto.price,
                    currency = dto.currency, logoUri = dto.logoUri, imagesUris = dto.imagesUris,
                    reelsUri = dto.reelsUri, merchantId = dto.merchantId, merchantName = dto.merchantName,
                    merchantPhone = dto.merchantPhone, likes = dto.likes, rating = dto.rating,
                    dateAdded = dto.dateAdded.takeIf { it != 0L } ?: System.currentTimeMillis(),
                    latitude = dto.latitude, longitude = dto.longitude, address = dto.address,
                    commercialZone = dto.commercialZone,
                    facebookLink = dto.facebookLink, instagramLink = dto.instagramLink,
                    whatsappNumber = dto.whatsappNumber,
                    barcodeValue = dto.barcodeValue, barcodeImageUri = dto.barcodeImageUri,
                    barcodeType = dto.barcodeType,
                    isVisible = dto.isVisible ?: false, moderationStatus = dto.moderationStatus ?: "unknown"
                ).resolved()
            }
            LoadResult.Page(
                data = entities,
                prevKey = null,
                nextKey = if (hasMore) nextCursor else null
            )
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            LoadResult.Error(e)
        }
    }
}
