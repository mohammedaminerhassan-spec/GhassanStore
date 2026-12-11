package com.example.core.domain

import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

sealed interface AppError {
    val message: String? get() = null
    sealed interface Network : AppError {
        data object Timeout : Network
        data object NoConnection : Network
        data class ServerError(val code: Int, override val message: String?) : Network
        data object Unknown : Network
    }
    sealed interface Auth : AppError {
        data object Unauthorized : Auth
        data object TokenExpired : Auth
        data class InvalidCredentials(override val message: String?) : Auth
    }
    sealed interface Database : AppError {
        data class QueryFailed(val reason: String?) : Database { override val message get() = reason }
        data object NotFound : Database
    }
    sealed interface Media : AppError {
        data class ProcessingFailed(val reason: String?) : Media { override val message get() = reason }
        data object UnsupportedFormat : Media
    }
    sealed interface AI : AppError {
        data object ProviderUnavailable : AI
        data object RateLimited : AI
        data class GenerationFailed(val reason: String?) : AI { override val message get() = reason }
    }
    // F-41: message deliberately does NOT expose the wrapped exception's
    // message (callers must go through the UI string mapper, which derives
    // a safe string from the exception type/cause chain instead).
    data class Unknown(val exception: Throwable? = null) : AppError { override val message: String? get() = null }
}

/**
 * F-41: single HTTP-code / Throwable → [AppError] mapping used by every
 * repository and usecase, so typed leaves (Timeout, RateLimited,
 * Unauthorized, NoConnection) are actually produced instead of everything
 * collapsing into Unknown. The catch-all parameter is kept for Retrofit
 * codes outside the enumerated set.
 */
object AppErrorMapper {
    fun fromHttpCode(code: Int): AppError = when (code) {
        401, 403 -> AppError.Auth.Unauthorized
        429 -> AppError.AI.RateLimited
        408, 504 -> AppError.Network.Timeout
        else -> AppError.Network.ServerError(code, null)
    }

    fun fromThrowable(throwable: Throwable): AppError {
        var cause: Throwable? = throwable
        while (cause != null) {
            when (cause) {
                is SocketTimeoutException -> return AppError.Network.Timeout
                is UnknownHostException, is ConnectException -> return AppError.Network.NoConnection
                is IOException -> return AppError.Network.NoConnection
            }
            cause = cause.cause
        }
        return AppError.Unknown(throwable)
    }
}
