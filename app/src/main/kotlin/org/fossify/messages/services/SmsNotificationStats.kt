package org.fossify.messages.services

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Per-process notification events. No sender, content or timestamps are retained. */
internal enum class SmsNotificationStats {
    POSTED, FILTERED_BATCH,
    SUMMARY, EMPTY, DUPLICATE, INSERTED, WRITE_FAILED, EXISTING, FORWARD_CHECK;

    private val events = MutableStateFlow(0L)
    val count = events.asStateFlow()

    fun record() {
        events.update { it + 1 }
    }
}
