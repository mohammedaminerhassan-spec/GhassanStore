package com.example.data.repository
internal fun parseErrorCode(response: retrofit2.Response<*>): String {
    return try {
        response.errorBody()?.use { body ->
            // M-13: bounded peek — contentLength is -1 for chunked bodies, so
            // body.string() could slurp an unbounded proxy HTML error page.
            // request() stops at EOF/64KiB without consuming more than that.
            val source = body.source()
            val available = try { source.request(64L * 1024L) } catch (_: Exception) { false }
            if (!available && source.buffer.size == 0L) return@use ""
            val raw = source.buffer.snapshot().utf8()
            val json = org.json.JSONObject(raw)
            json.optString("error").ifEmpty { json.optString("code") }
        } ?: ""
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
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
