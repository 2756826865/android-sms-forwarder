package org.fossify.messages.forwarding

import androidx.annotation.StringRes
import org.fossify.messages.R

/** Presentation only. No rule evaluation, inference from SMS text, or work scheduling. */
internal object ForwardingHistoryTrace {
    data class Key(val owner: String, val receivedAt: Long, val subscriptionId: Int, val test: Boolean)

    fun smsRoot(record: ForwardingHistoryRecord): String? =
        if (record.isTest) null else NetworkFailoverSmsDirect.baseSmsKey(record.workId)

    fun key(record: ForwardingHistoryRecord) = Key(
        smsRoot(record) ?: record.workId.ifBlank { record.recordId },
        record.receivedAt,
        record.subscriptionId,
        record.isTest,
    )

    @StringRes
    fun source(record: ForwardingHistoryRecord): Int = when {
        record.isTest -> R.string.forward_trace_test_source
        smsRoot(record)?.startsWith("sms-notify-") == true -> R.string.forward_trace_notification_source
        smsRoot(record) != null -> R.string.forward_trace_sms_source
        else -> R.string.forward_trace_other_source
    }

    @StringRes
    fun outcome(status: String): Int = when (status) {
        ForwardingHistoryStore.STATUS_QUEUED -> R.string.forward_trace_queued
        ForwardingHistoryStore.STATUS_WAITING_NETWORK -> R.string.forward_trace_network
        ForwardingHistoryStore.STATUS_RUNNING -> R.string.forward_trace_running
        ForwardingHistoryStore.STATUS_RETRY -> R.string.forward_trace_retry
        ForwardingHistoryStore.STATUS_SUCCESS -> R.string.forward_trace_accepted
        ForwardingHistoryStore.STATUS_FAILED -> R.string.forward_trace_failed
        ForwardingHistoryStore.STATUS_SKIPPED -> R.string.forward_trace_skipped
        else -> R.string.forward_trace_unknown
    }
}
