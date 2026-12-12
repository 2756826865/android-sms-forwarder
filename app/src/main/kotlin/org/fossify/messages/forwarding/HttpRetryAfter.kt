package org.fossify.messages.forwarding

import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

internal class HttpRetryAfter(status: Int, val deadline: Long) : IllegalStateException("HTTP $status Retry-After")

internal fun retryDeadline(header: String?, now: Long, serverDate: String? = null): Long? {
    val raw = header?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    fun date(value: String?) = runCatching {
        ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
    }.getOrNull()
    val delay = if (raw.all { it in '0'..'9' }) {
        val seconds = raw.toLongOrNull() ?: return null
        if (seconds > Long.MAX_VALUE / 1000) return null
        seconds * 1000
    } else {
        (date(raw) ?: return null) - (date(serverDate) ?: now)
    }
    if (delay <= 0 || delay > Long.MAX_VALUE - now) return null
    return now + delay
}
