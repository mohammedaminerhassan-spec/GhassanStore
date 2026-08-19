package com.example.domain.repository

import com.example.core.domain.Result
import com.example.data.database.MerchantEntity
import kotlinx.coroutines.flow.Flow

interface MerchantRepositoryInterface {
    fun getCurrentUser(): Flow<MerchantEntity?>
    suspend fun getMerchantProfile(id: String): Result<MerchantEntity>
    suspend fun updateProfile(name: String, phone: String, avatar: String, cover: String): Result<MerchantEntity>
    suspend fun logout()
    fun isLoggedIn(): Boolean
    suspend fun checkEmailExists(email: String): Boolean
    suspend fun requestPasswordReset(email: String): Boolean
    suspend fun verifyPasswordReset(email: String, code: String): Boolean
    suspend fun updatePassword(email: String, newPassword: String)
}