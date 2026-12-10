package com.example.ui.state

import com.example.core.domain.AppError
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/**
 * The ONLY place UI error strings are produced from failures.
 *
 * ViewModels/screens must never display `Throwable.message` or
 * `AppError.message` directly: those routinely contain coroutine labels,
 * OkHttp/Retrofit internals, HTTP bodies or stack fragments. Map the typed
 * [AppError] (or a caught [Throwable]) to a localized, actionable Arabic
 * string here. Error *codes* stay available via [userErrorStringForCode]
 * for retry/UX branching without ever being shown raw.
 */
fun userErrorString(
    error: AppError?,
    fallback: String = "حدث خطأ غير متوقع، حاول مرة أخرى",
): String = when (error) {
    null -> fallback
    is AppError.Network.NoConnection, is AppError.NetworkError -> NETWORK_ERROR
    is AppError.Network.Timeout -> TIMEOUT_ERROR
    is AppError.Network.ServerError -> userErrorStringForCode(error.code, fallback)
    is AppError.Network.Unknown -> fallback
    is AppError.Auth.Unauthorized, is AppError.Auth.TokenExpired -> SESSION_EXPIRED
    is AppError.Auth.InvalidCredentials -> "بيانات الدخول غير صحيحة، تحقق وحاول مرة أخرى"
    is AppError.Database.NotFound -> "العنصر غير موجود"
    is AppError.Database.QueryFailed -> fallback
    is AppError.Media.UnsupportedFormat -> "صيغة الملف غير مدعومة"
    is AppError.Media.ProcessingFailed -> "تعذر معالجة الملف، حاول مرة أخرى"
    is AppError.AI.ProviderUnavailable -> "الخدمة الذكية غير متاحة مؤقتاً، حاول مرة أخرى بعد قليل"
    is AppError.AI.RateLimited -> RATE_LIMITED
    is AppError.AI.GenerationFailed -> fallback
    is AppError.Unknown -> userErrorString(error.exception, fallback)
}

fun userErrorString(
    throwable: Throwable?,
    fallback: String = "حدث خطأ غير متوقع، حاول مرة أخرى",
): String {
    if (throwable == null) return fallback
    var cause: Throwable? = throwable
    while (cause != null) {
        when (cause) {
            is UnknownHostException -> return NETWORK_ERROR
            is SocketTimeoutException -> return TIMEOUT_ERROR
            is IOException -> return NETWORK_ERROR
            else -> {
                val m = cause.message.orEmpty()
                if (m.contains("Unable to resolve host", ignoreCase = true) ||
                    m.contains("timed out", ignoreCase = true) ||
                    m.contains("timeout", ignoreCase = true)
                ) return NETWORK_ERROR
                if (m.contains("401") || m.contains("Unauthorized", ignoreCase = true)) return SESSION_EXPIRED
                if (m.contains("429") || m.contains("Too Many Requests", ignoreCase = true)) return RATE_LIMITED
            }
        }
        cause = cause.cause
    }
    return fallback
}

fun userErrorStringForCode(
    code: Int,
    fallback: String = "حدث خطأ غير متوقع، حاول مرة أخرى",
): String = when (code) {
    400 -> "طلب غير صالح، تحقق من البيانات وحاول مرة أخرى"
    401, 403 -> SESSION_EXPIRED
    404 -> "العنصر غير موجود"
    408, 504 -> TIMEOUT_ERROR
    409 -> "تعارض في البيانات، حدّث الصفحة وحاول مرة أخرى"
    422 -> "بعض البيانات غير صالحة، راجع الحقول وحاول مرة أخرى"
    429 -> RATE_LIMITED
    in 500..599 -> "مشكلة في الخادم، حاول مرة أخرى بعد قليل"
    else -> fallback
}

const val NETWORK_ERROR = "لا يوجد اتصال بالإنترنت، تحقق من الشبكة وحاول مرة أخرى"
const val TIMEOUT_ERROR = "انتهت مهلة الاتصال، حاول مرة أخرى"
const val SESSION_EXPIRED = "انتهت الجلسة، سجّل الدخول مرة أخرى"
const val RATE_LIMITED = "محاولات كثيرة، انتظر قليلاً ثم حاول مرة أخرى"
