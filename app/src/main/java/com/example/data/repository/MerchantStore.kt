package com.example.data.repository

import android.content.Context
import androidx.room.withTransaction
import com.example.data.ai.remote.AiApiService
import com.example.data.database.MerchantEntity
import com.example.data.database.ShopDao
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext

class MerchantStore(
    private val shopDao: ShopDao,
    private val context: Context,
    private val aiApiService: AiApiService
) {

    fun getAllMerchants(): Flow<List<MerchantEntity>> = shopDao.getAllMerchants()

    suspend fun getMerchantProfile(id: String): MerchantEntity? {
        return shopDao.getMerchantById(id)
    }

    fun getFollowerCount(userId: String): Flow<Int> = shopDao.getFollowerCountFlow(userId)

    suspend fun syncMerchantsFromServer(maxPages: Int = 20 ): Boolean = withContext(Dispatchers.IO) {
        try {
            var page = 1
            while (page <= maxPages.coerceIn(1, 100)) {
                val response = try {
                    aiApiService.getMerchants(page = page, limit = 50)
                } catch (e: java.io.IOException) {
                    return@withContext false
                }
                if (!response.isSuccessful) {
                    return@withContext false
                }
                val body = response.body() ?: break
                val users = body.users
                if (users.isEmpty()) break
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
                                hasSubscription = dto.hasSubscription
                            ).resolved())
                        } else {
                            shopDao.insertMerchant(
                                MerchantEntity(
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
                                    hasSubscription = dto.hasSubscription
                                ).resolved()
                            )
                        }
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        android.util.Log.w("MerchantStore", "skip merchant ${dto.id}", e)
                    }
                    }
                }
                if (users.size < 50) break
                page++
                kotlinx.coroutines.delay(50)
            }
            true
        } catch (e: java.io.IOException) { false }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { false }
    }
}
