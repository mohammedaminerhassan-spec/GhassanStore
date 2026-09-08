package com.example.core.di

import com.squareup.moshi.FromJson
import com.squareup.moshi.JsonQualifier
import com.squareup.moshi.JsonReader
import com.squareup.moshi.ToJson

/**
 * Root-cause fix for backend/client type drift: the C++ backend serializes
 * epoch timestamps as JSON numbers (`Json::Value::Int64`) while several
 * Android DTOs declared them as `String`. Moshi's strict codegen throws
 * `Expected a string but was NUMBER`, which silently killed message sync,
 * message-send ACKs and any other timestamped payload.
 *
 * These qualifiers accept BOTH representations so old and new servers parse:
 * - [@FlexibleString] : NUMBER/BOOLEAN -> String, null -> ""
 * - [@FlexibleLong]   : "123"/123.0/true -> Long, null/garbage -> 0
 */
@Retention(AnnotationRetention.RUNTIME)
@JsonQualifier
annotation class FlexibleString

@Retention(AnnotationRetention.RUNTIME)
@JsonQualifier
annotation class FlexibleLong

class FlexibleStringAdapter {
    @ToJson
    fun toJson(@FlexibleString value: String): String = value

    @FromJson
    @FlexibleString
    fun fromJson(reader: JsonReader): String {
        return when (reader.peek()) {
            JsonReader.Token.NULL -> reader.nextNull<String>().let { "" }
            JsonReader.Token.NUMBER -> try { reader.nextLong().toString() } catch (_: Exception) { reader.nextString() }
            JsonReader.Token.BOOLEAN -> reader.nextBoolean().toString()
            else -> try { reader.nextString() } catch (_: Exception) { reader.skipValue(); "" }
        }
    }
}

class FlexibleLongAdapter {
    @ToJson
    fun toJson(@FlexibleLong value: Long): Long = value

    @FromJson
    @FlexibleLong
    fun fromJson(reader: JsonReader): Long {
        return when (reader.peek()) {
            JsonReader.Token.NULL -> reader.nextNull<Long>().let { 0L }
            // Root-cause guard: read the token ONCE — a second nextString()
            // would consume the FOLLOWING value and corrupt the stream.
            JsonReader.Token.STRING -> {
                val s = reader.nextString()
                s.toLongOrNull() ?: s.toDoubleOrNull()?.toLong() ?: 0L
            }
            JsonReader.Token.NUMBER -> try { reader.nextLong() } catch (_: Exception) { reader.nextDouble().toLong() }
            JsonReader.Token.BOOLEAN -> if (reader.nextBoolean()) 1L else 0L
            else -> { reader.skipValue(); 0L }
        }
    }
}
