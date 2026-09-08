package com.example.data.repository

import androidx.paging.PagingSource
import androidx.paging.PagingState
import com.example.data.database.ProductEntity
import com.example.data.database.ShopDao

class ProductPagingSource(
    private val shopDao: ShopDao,
    private val merchantId: String? = null
) : PagingSource<Int, ProductEntity>() {

    override fun getRefreshKey(state: PagingState<Int, ProductEntity>): Int? {
        return state.anchorPosition?.let { anchorPos ->
            state.closestPageToPosition(anchorPos)?.prevKey?.plus(1)
                ?: state.closestPageToPosition(anchorPos)?.nextKey?.minus(1)
        }
    }

    override suspend fun load(params: LoadParams<Int>): LoadResult<Int, ProductEntity> {
        return try {
            val page = params.key ?: 0
            val pageSize = params.loadSize
            val offset = page * pageSize

            val products = if (merchantId != null) {
                shopDao.getProductsByMerchantSync(merchantId, pageSize, offset)
            } else {
                shopDao.getProductsSync(pageSize, offset)
            }

            LoadResult.Page(
                data = products,
                prevKey = if (page > 0) page - 1 else null,
                nextKey = if (products.size == pageSize) page + 1 else null
            )
        } catch (e: Exception) {
            LoadResult.Error(e)
        }
    }
}
