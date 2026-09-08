package com.example.core.domain

/**
 * A unified Result wrapper for all domain and data operations.
 * Use this to return data from Repositories and UseCases instead of throwing exceptions.
 */
sealed class Result<out D> {
    data class Success<out D>(val data: D) : Result<D>()
    data class Error(val error: AppError) : Result<Nothing>()
    data object Loading : Result<Nothing>()

    /**
     * Helper extension to process successful results.
     */
    inline fun onSuccess(action: (D) -> Unit): Result<D> {
        if (this is Success) action(data)
        return this
    }

    /**
     * Helper extension to process error results.
     */
    inline fun onError(action: (AppError) -> Unit): Result<D> {
        if (this is Error) action(error)
        return this
    }
    
    /**
     * Maps the data type of a Success result, leaving Errors untouched.
     */
    inline fun <R> map(transform: (D) -> R): Result<R> {
        return when (this) {
            is Success -> Success(transform(data))
            is Error -> Error(error)
            is Loading -> Loading
        }
    }
}
