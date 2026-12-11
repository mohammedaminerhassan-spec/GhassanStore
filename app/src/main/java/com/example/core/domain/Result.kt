package com.example.core.domain
sealed class Result<out D> {
    data class Success<out D>(val data: D) : Result<D>()
    data class Error(val error: AppError) : Result<Nothing>()
    // F-43: Loading state deleted — no producer ever emitted it; consumers
    // carried dead branches. Loading UI is each screen's own StateFlow job.
    inline fun onSuccess(action: (D) -> Unit): Result<D> {
        if (this is Success) action(data)
        return this
    }
    inline fun onError(action: (AppError) -> Unit): Result<D> {
        if (this is Error) action(error)
        return this
    }
    inline fun <R> map(transform: (D) -> R): Result<R> {
        return when (this) {
            is Success -> Success(transform(data))
            is Error -> Error(error)
        }
    }
}
