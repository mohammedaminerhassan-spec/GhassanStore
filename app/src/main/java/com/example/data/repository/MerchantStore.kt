package com.example.data.repository
import android.content.Context
import androidx.room.withTransaction
import com.example.data.ai.remote.AiApiService
import com.example.data.database.MerchantEntity
import com.example.data.database.ShopDao
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
class MerchantStore(
    private val shopDao: ShopDao,
    private val context: Context,
    private val aiApiService: AiApiService
) {
    private val pageMutex = Mutex()
    @Volatile private var nextPage = 1
    @Volatile private var hasMorePages = true

    fun hasMoreMerchantPages(): Boolean = hasMorePages

    suspend fun resetPagination() = withContext(Dispatchers.IO) {
        pageMutex.withLock {
            nextPage = 1
            hasMorePages = true
        }
    }
    fun getAllMerchants(): Flow<List<MerchantEntity>> = shopDao.getAllMerchants()
    suspend fun getMerchantProfile(id: String): MerchantEntity? {
        return shopDao.getMerchantById(id)
    }
    fun getFollowerCount(userId: String): Flow<Int> = shopDao.getFollowerCountFlow(userId)
    suspend fun syncMerchantsFromServer(maxPages: Int = 1): Boolean = withContext(Dispatchers.IO) {
        try {
            pageMutex.withLock {
                repeat(maxPages.coerceIn(1, 2)) {
                    if (!hasMorePages) return@withLock true
                    val page = nextPage
                    val response = try {
                        aiApiService.getMerchants(page = page, limit = PAGE_SIZE)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        return@withLock false
                    }
                    if (!response.isSuccessful) {
                        if (response.code() == 404) hasMorePages = false
                        return@withLock false
                    }
                    val users = response.body()?.users ?: return@withLock false
                    if (users.isEmpty()) {
                        hasMorePages = false
                        return@withLock true
                    }

                    val mdb = com.example.data.database.ShopDatabase.getDatabase(context)
                    mdb.withTransaction {
                        for (dto in users) {
                            if (dto.id.isBlank()) continue
                            try {
                                val existing = shopDao.getMerchantById(dto.id)
                                if (existing != null) {
                                    shopDao.insertMerchant(existing.copy(
                                        name = dto.name.takeIf { it.isNotBlank() } ?: existing.name,
                                        phone = dto.phone.takeIf { it.isNotBlank() } ?: existing.phone,
                                        email = dto.email.takeIf { it.isNotBlank() } ?: existing.email,
                                        avatarUri = dto.avatarUri.takeIf { it.isNotBlank() } ?: existing.avatarUri,
                                        coverUri = dto.coverUri.takeIf { it.isNotBlank() } ?: existing.coverUri,
                                        followersCount = dto.followersCount,
                                        productsCount = dto.productsCount,
                                        reelsCount = dto.reelsCount,
                                        isVerified = dto.isVerified,
                                        hasSubscription = dto.hasSubscription,
                                        storeResponseTime = dto.storeResponseTime.takeIf { it.isNotBlank() } ?: existing.storeResponseTime,
                                        storePaymentInfo = dto.storePaymentInfo.takeIf { it.isNotBlank() } ?: existing.storePaymentInfo
                                    ).resolved())
                                } else {
                                    shopDao.insertMerchant(MerchantEntity(
                                        id = dto.id,
                                        name = dto.name,
                                        phone = dto.phone,
                                        email = dto.email,
                                        avatarUri = dto.avatarUri,
                                        coverUri = dto.coverUri,
                                        followersCount = dto.followersCount,
                                        productsCount = dto.productsCount,
                                        reelsCount = dto.reelsCount,
                                        isVerified = dto.isVerified,
                                        hasSubscription = dto.hasSubscription,
                                        storeResponseTime = dto.storeResponseTime,
                                        storePaymentInfo = dto.storePaymentInfo
                                    ).resolved())
                                }
                            } catch (e: kotlinx.coroutines.CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                android.util.Log.w("MerchantStore", "skip merchant ${dto.id}", e)
                            }
                        }
                    }
                    nextPage = page + 1
                    if (users.size < PAGE_SIZE) hasMorePages = false
                    if (!hasMorePages) return@withLock true
                }
                true
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }

    companion object {
        private const val PAGE_SIZE = 40
    }
}
