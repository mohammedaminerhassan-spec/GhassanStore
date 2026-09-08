package com.example.core.domain

/**
 * A unified hierarchy for all errors that can occur within the application.
 * This ensures that the Presentation layer can handle errors predictably
 * without dealing with raw exceptions.
 */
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
    
    data class Unknown(val exception: Throwable? = null) : AppError { override val message get() = exception?.message }
    data class NetworkError(override val message: String) : AppError
}
