package com.example.data.repository
internal fun parseErrorCode(response: retrofit2.Response<*>): String {
    return try {
        response.errorBody()?.use { body ->
            // Error bodies are one-shot and unbounded in theory: a proxy HTML
            // error page must not be slurped whole just to read a code.
            val length = body.contentLength()
            if (length > 64L * 1024L) return@use ""
            var raw = body.string()
            if (raw.length > 64 * 1024) raw = raw.substring(0, 64 * 1024)
            val json = org.json.JSONObject(raw)
            json.optString("error").ifEmpty { json.optString("code") }
        } ?: ""
    } catch (e: Exception) {
        ""
    }
}
internal fun isRemoteUri(uri: String): Boolean =
    uri.startsWith("http://") || uri.startsWith("https://")
/**
 * Seconds from a `Retry-After` header (integer-seconds form only; the
 * backend always sends delta-seconds — Governor 2s, moderation 30s, auth
 * 60s, vision 300s). Capped at 300 so a hostile/buggy value cannot park a
 * retry loop for hours. Null when absent or unparsable.
 */
internal fun parseRetryAfterSeconds(headers: okhttp3.Headers): Long? {
    val raw = (headers["Retry-After"] ?: headers["retry-after"])?.trim() ?: return null
    val seconds = raw.toLongOrNull() ?: return null
    if (seconds < 0L) return null
    return seconds.coerceAtMost(300L)
}
internal fun parseRetryAfterSeconds(response: retrofit2.Response<*>): Long? =
    parseRetryAfterSeconds(response.headers())
internal fun parseCursorHeaders(headers: okhttp3.Headers): Pair<String?, Boolean> {
    val next = (headers["X-Next-Cursor"] ?: headers["x-next-cursor"])?.takeIf { it.isNotBlank() }
    val hasMoreRaw = headers["X-Has-More"] ?: headers["x-has-more"]
    val hasMore = when {
        hasMoreRaw != null -> hasMoreRaw.equals("true", ignoreCase = true)
        else -> next != null
    }
    return next to hasMore
}
