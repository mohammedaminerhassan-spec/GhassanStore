package com.example.domain.repository

import com.example.data.repository.LoginResult
import com.example.data.repository.SignupResult

interface AuthRepositoryInterface {
    suspend fun performEmailPasswordLogin(email: String, password: String): LoginResult
    suspend fun performEmailPasswordSignup(email: String, name: String, phone: String, password: String): SignupResult
    fun isValidEmail(email: String): Boolean
    suspend fun checkEmailExists(email: String): Boolean
    suspend fun requestPasswordReset(email: String): Boolean
    suspend fun verifyPasswordReset(email: String, code: String): Boolean
    suspend fun updatePassword(email: String, code: String, newPassword: String): Boolean
    fun logout()
}
