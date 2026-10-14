package com.example.data.database

import androidx.room.TypeConverter
import com.example.data.ai.local.AiCacheType

class Converters {
    @TypeConverter
    fun fromAiCacheType(type: AiCacheType): String = type.name

    @TypeConverter
    fun toAiCacheType(value: String): AiCacheType =
        runCatching { AiCacheType.valueOf(value) }.getOrDefault(AiCacheType.ANALYTICS_REPORT)
}
