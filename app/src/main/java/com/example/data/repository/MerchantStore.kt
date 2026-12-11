package com.example.data.repository
import android.content.Context
import androidx.room.withTransaction
import com.example.core.security.SecureStorage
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
    private val aiApiService: AiApiService,
    private val secureStorage: SecureStorage? = null
) {
    private val pageMutex = Mutex()
    @Volatile private var nextPage = 1
    @Volatile private var hasMorePages = true
    @Volatile private var pagingOwner: String? = null

    fun hasMoreMerchantPages(): Boolean = hasMorePages

    private fun prefs() = context.getSharedPreferences("merchant_paging", Context.MODE_PRIVATE)
    private fun currentOwner(): String =
        secureStorage?.getString(SecureStorage.KEY_USER_ID, null)?.takeIf { it.isNotBlank() } ?: "anonymous"

    // G-39: paging state is persisted per owner (survives process death and
    // does not bleed across accounts). Caller must hold pageMutex (or be in
    // IO context at start after acquiring it).
    private fun restorePagingLocked() {
        val owner = currentOwner()
        if (pagingOwner == owner) return
        pagingOwner = owner
        try {
            val store = prefs()
            nextPage = store.getInt("page_$owner", 1).coerceAtLeast(1)
            hasMorePages = store.getBoolean("has_more_$owner", true)
        } catch (_: Exception) {
            nextPage = 1
            hasMorePages = true
        }
    }
    private fun persistPagingLocked() {
        val owner = pagingOwner ?: return
        try {
            prefs().edit()
                .putInt("page_$owner", nextPage)
                .putBoolean("has_more_$owner", hasMorePages)
                .apply()
        } catch (_: Exception) {}
    }

    suspend fun resetPagination() = withContext(Dispatchers.IO) {
        pageMutex.withLock {
            restorePagingLocked()
            nextPage = 1
            hasMorePages = true
            persistPagingLocked()
        }
    }
    fun getAllMerchants(): Flow<List<MerchantEntity>> = shopDao.getAllMerchants()
    suspend fun getMerchantProfile(id: String): MerchantEntity? = withContext(Dispatchers.IO) {
        shopDao.getMerchantById(id)?.let { return@withContext it }
        // G-39: fetch on miss — there is no get-user-by-id endpoint, so scan
        // the first merchant pages (bounded) for this id and upsert it.
        try {
            for (page in 1..3) {
                val resp = aiApiService.getMerchants(page = page, limit = PAGE_SIZE)
                if (!resp.isSuccessful) break
                val users = resp.body()?.users.orEmpty()
                if (users.isEmpty()) break
                upsertMerchants(users)
                shopDao.getMerchantById(id)?.let { return@withContext it }
                if (users.size < PAGE_SIZE) break
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {}
        shopDao.getMerchantById(id)
    }
    fun getFollowerCount(userId: String): Flow<Int> = shopDao.getFollowerCountFlow(userId)

    private suspend fun upsertMerchants(users: List<com.example.data.ai.dto.MerchantSyncDto>) {
        val mdb = com.example.data.database.ShopDatabase.getDatabase(context)
        mdb.withTransaction {
            // G-39: one batch read instead of a query per row.
            val existingById = shopDao.getMerchantsByIds(users.map { it.id }.filter { it.isNotBlank() })
                .associateBy { it.id }
            for (dto in users) {
                if (dto.id.isBlank()) continue
                try {
                    val existing = existingById[dto.id]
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
                            accountType = dto.accountType.takeIf { it.isNotBlank() } ?: existing.accountType,
                            storeDescription = dto.storeDescription.takeIf { it.isNotBlank() } ?: existing.storeDescription,
                            storeAddress = dto.storeAddress.takeIf { it.isNotBlank() } ?: existing.storeAddress,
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
                            accountType = dto.accountType.takeIf { it.isNotBlank() } ?: "personal",
                            storeDescription = dto.storeDescription,
                            storeAddress = dto.storeAddress,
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
    }

    suspend fun syncMerchantsFromServer(maxPages: Int = 1): Boolean = withContext(Dispatchers.IO) {
        try {
            pageMutex.withLock {
                restorePagingLocked()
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
                        if (response.code() == 404) {
                            hasMorePages = false
                            persistPagingLocked()
                        }
                        return@withLock false
                    }
                    val body = response.body() ?: return@withLock false
                    val users = body.users
                    if (users.isEmpty()) {
                        hasMorePages = false
                        persistPagingLocked()
                        return@withLock true
                    }
                    upsertMerchants(users)
                    nextPage = page + 1
                    // Backend `count` is THIS page's row count (SocialController
                    // listMerchantsBlocking:935), not a catalogue total — so a
                    // full page means "maybe more", a short page ends it. The
                    // server honors limit<=100, and we request PAGE_SIZE=40.
                    hasMorePages = users.size >= PAGE_SIZE
                    persistPagingLocked()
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
