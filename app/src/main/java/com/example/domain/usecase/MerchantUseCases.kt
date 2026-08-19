package com.example.domain.usecase

import com.example.core.domain.Result
import com.example.domain.repository.MerchantRepositoryInterface
import com.example.data.database.MerchantEntity
import javax.inject.Inject

class GetMerchantProfileUseCase @Inject constructor(
    private val repository: MerchantRepositoryInterface
) {
    suspend operator fun invoke(merchantId: String): Result<MerchantEntity> = repository.getMerchantProfile(merchantId)
}

class UpdateMerchantProfileUseCase @Inject constructor(
    private val repository: MerchantRepositoryInterface
) {
    suspend operator fun invoke(
        name: String,
        phone: String,
        avatar: String,
        cover: String
    ): Result<MerchantEntity> = repository.updateProfile(name, phone, avatar, cover)
}

class LogoutUseCase @Inject constructor(
    private val repository: MerchantRepositoryInterface
) {
    suspend operator fun invoke() = repository.logout()
}

class CheckEmailExistsUseCase @Inject constructor(
    private val repository: MerchantRepositoryInterface
) {
    suspend operator fun invoke(email: String): Boolean = repository.checkEmailExists(email)
}

class RequestPasswordResetUseCase @Inject constructor(
    private val repository: MerchantRepositoryInterface
) {
    suspend operator fun invoke(email: String): Boolean = repository.requestPasswordReset(email)
}

class VerifyPasswordResetUseCase @Inject constructor(
    private val repository: MerchantRepositoryInterface
) {
    suspend operator fun invoke(email: String, code: String): Boolean = repository.verifyPasswordReset(email, code)
}

class UpdatePasswordUseCase @Inject constructor(
    private val repository: MerchantRepositoryInterface
) {
    suspend operator fun invoke(email: String, newPassword: String) = repository.updatePassword(email, newPassword)
}