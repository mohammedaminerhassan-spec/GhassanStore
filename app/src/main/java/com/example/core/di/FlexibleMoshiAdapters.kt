package com.example.core.di
import com.squareup.moshi.FromJson
import com.squareup.moshi.JsonQualifier
import com.squareup.moshi.JsonReader
import com.squareup.moshi.ToJson
@Retention(AnnotationRetention.RUNTIME)
@JsonQualifier
annotation class FlexibleString
class FlexibleStringAdapter {
    @ToJson
    fun toJson(@FlexibleString value: String): String = value
    @FromJson
    @FlexibleString
    fun fromJson(reader: JsonReader): String {
        return when (reader.peek()) {
            JsonReader.Token.NULL -> reader.nextNull<String>().let { "" }
            // nextLong() throws on a decimal ("12.5") after possibly consuming
            // part of the value, and the catch then read a moved reader. Read the
            // literal once and keep it exactly as the server sent it.
            JsonReader.Token.NUMBER -> reader.nextString()
            JsonReader.Token.BOOLEAN -> reader.nextBoolean().toString()
            else -> try { reader.nextString() } catch (_: Exception) { reader.skipValue(); "" }
        }
    }
}
