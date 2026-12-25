package com.ghassanstore.app.core.util

import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
object ServerTimestamp {

    private val ISO = Regex(
        """^(\d{4})-(\d{2})-(\d{2})[ T](\d{2}):(\d{2}):(\d{2})(?:\.(\d+))?(Z|([+-])(\d{2})(?::?(\d{2}))?)?$"""
    )

    fun parse(value: String?, fallback: Long): Long {
        val raw = value?.trim().orEmpty()
        if (raw.isEmpty()) return fallback
        raw.toLongOrNull()?.let { numeric ->
            return if (raw.length <= 10) numeric * 1_000L else numeric
        }
        raw.toDoubleOrNull()?.let { numeric ->
            if (numeric.isFinite()) {
                return if (kotlin.math.abs(numeric) < 100_000_000_000.0) {
                    (numeric * 1_000.0).toLong()
                } else {
                    numeric.toLong()
                }
            }
        }
        val match = ISO.matchEntire(raw) ?: return fallback
        val year = match.groupValues[1].toIntOrNull() ?: return fallback
        val month = match.groupValues[2].toIntOrNull() ?: return fallback
        val day = match.groupValues[3].toIntOrNull() ?: return fallback
        val hour = match.groupValues[4].toIntOrNull() ?: return fallback
        val minute = match.groupValues[5].toIntOrNull() ?: return fallback
        val second = match.groupValues[6].toIntOrNull() ?: return fallback
        val fraction = match.groups[7]?.value.orEmpty().padEnd(3, '0').take(3).toIntOrNull() ?: 0
        if (month !in 1..12 || day !in 1..31 || hour !in 0..23 ||
            minute !in 0..59 || second !in 0..59 || fraction !in 0..999
        ) return fallback

        val calendar = Calendar.getInstance(TimeZone.getTimeZone("UTC"), Locale.US)
        calendar.isLenient = false
        calendar.clear()
        calendar.set(year, month - 1, day, hour, minute, second)
        calendar.set(Calendar.MILLISECOND, fraction)
        val utcMillis = try {
            calendar.timeInMillis
        } catch (_: IllegalArgumentException) {
            return fallback
        }

        val offsetSign = match.groups[9]?.value ?: return utcMillis
        val offsetHours = match.groups[10]?.value?.toIntOrNull() ?: return fallback
        val offsetMinutes = match.groups[11]?.value?.toIntOrNull() ?: 0
        if (offsetHours !in 0..23 || offsetMinutes !in 0..59) return fallback
        val offsetMillis = (offsetHours * 60L + offsetMinutes) * 60_000L *
            if (offsetSign == "+") 1L else -1L
        return utcMillis - offsetMillis
    }
}
