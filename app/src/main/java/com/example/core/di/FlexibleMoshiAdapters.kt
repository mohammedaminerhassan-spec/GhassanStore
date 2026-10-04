package com.example.core.di

import com.squareup.moshi.FromJson
import com.squareup.moshi.JsonQualifier
import com.squareup.moshi.JsonReader
import com.squareup.moshi.ToJson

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
