package com.ghassanstore.app.data.repository
internal fun parseErrorCode(response: retrofit2.Response<*>): String {
    return try {
        response.errorBody()?.use { body ->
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
        hasMoreRaw != null -> hasMoreRaw.equals("true", ignoreCase = true) || hasMoreRaw == "1"
        else -> next != null
    }
    return next to hasMore
}
