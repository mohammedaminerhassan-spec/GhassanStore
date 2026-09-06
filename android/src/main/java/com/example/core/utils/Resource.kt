package com.example.core.utils

import com.example.core.domain.AppError
import com.example.core.domain.Result

/**
 * Senior fix: unified error model — Resource is deprecated, use Result<AppError> instead.
 * Kept for backward compatibility; delegates to Result via toResult() / fromResult().
 */
@Deprecated(
    message = "Use com.example.core.domain.Result<AppError> instead — unified error model",
    replaceWith = ReplaceWith("com.example.core.domain.Result", "com.example.core.domain.Result")
)
sealed class Resource<T>(val data: T? = null, val message: String? = null) {
    class Success<T>(data: T) : Resource<T>(data)
    class Error<T>(message: String, data: T? = null) : Resource<T>(data, message)
    class Loading<T>(data: T? = null) : Resource<T>(data)

    fun toResult(): Result<T> = when (this) {
        is Success -> Result.Success(data as T)
        is Error -> Result.Error(AppError.NetworkError(message ?: "Unknown"))
        is Loading -> Result.Loading
    }
}

fun <T> Result<T>.toResource(): Resource<T> = when (this) {
    is Result.Success -> Resource.Success(data)
    is Result.Error -> Resource.Error(error.message ?: "Unknown")
    is Result.Loading -> Resource.Loading()
}
