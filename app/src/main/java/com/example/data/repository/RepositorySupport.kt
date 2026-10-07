package com.example.data.repository


internal fun parseErrorCode(response: retrofit2.Response<*>): String {
    return try {
        response.errorBody()?.use { body ->
            val json = org.json.JSONObject(body.string())

            json.optString("error").ifEmpty { json.optString("code") }
        } ?: ""
    } catch (e: Exception) {
        ""
    }
}

internal fun isRemoteUri(uri: String): Boolean =
    uri.startsWith("http://") || uri.startsWith("https://")

internal fun parseCursorHeaders(headers: okhttp3.Headers): Pair<String?, Boolean> {
    val next = (headers["X-Next-Cursor"] ?: headers["x-next-cursor"])?.takeIf { it.isNotBlank() }
    val hasMoreRaw = headers["X-Has-More"] ?: headers["x-has-more"]
    val hasMore = when {
        hasMoreRaw != null -> hasMoreRaw.equals("true", ignoreCase = true)
        else -> next != null
    }
    return next to hasMore
}
