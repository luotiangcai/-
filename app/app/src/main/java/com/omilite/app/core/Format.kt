package com.omilite.app.core

import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

object Format {

    private val dateTimeFormatter: DateTimeFormatter =
        DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(ZoneId.systemDefault())

    /** mm:ss or h:mm:ss for durations (recording time, conversation duration). */
    fun duration(ms: Long): String {
        val totalSeconds = (ms / 1000L).coerceAtLeast(0L)
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        return if (hours > 0L) {
            "%d:%02d:%02d".format(hours, minutes, seconds)
        } else {
            "%02d:%02d".format(minutes, seconds)
        }
    }

    /** Formats an ISO-8601 timestamp coming from the backend; falls back to the raw value. */
    fun time(iso: String): String {
        if (iso.isBlank()) return ""
        val instant: Instant = try {
            try {
                OffsetDateTime.parse(iso).toInstant()
            } catch (e: Exception) {
                try {
                    Instant.parse(iso)
                } catch (e2: Exception) {
                    try {
                        LocalDateTime.parse(iso).atZone(ZoneId.systemDefault()).toInstant()
                    } catch (e3: Exception) {
                        return iso
                    }
                }
            }
        } catch (e: Exception) {
            return iso
        }
        return try {
            dateTimeFormatter.format(instant)
        } catch (e: Exception) {
            iso
        }
    }

    fun count(value: Long): String {
        if (value < 1000L) return value.toString()
        if (value < 1_000_000L) return "%.1fk".format(value / 1000.0)
        return "%.1fM".format(value / 1_000_000.0)
    }
}
