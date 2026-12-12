package org.fossify.messages.services

import android.content.Context
import org.fossify.messages.extensions.conversationsDB
import org.fossify.messages.extensions.messagesDB
import org.fossify.messages.helpers.stripInvisibleAndTrim
import org.fossify.messages.models.Message

/** Match only a unique inbox pair. A provider id already in Room has already had its chance. */
internal fun Message.matchesLocalSms(other: Message): Boolean =
    type == 1 && other.type == 1 && !isMMS && !other.isMMS && !isScheduled && !other.isScheduled &&
        subscriptionId >= 0 && sameSmsSource(senderPhoneNumber, subscriptionId,
            other.senderPhoneNumber, other.subscriptionId) &&
        kotlin.math.abs(date.toLong() - other.date) <= 2L &&
        body.stripInvisibleAndTrim().let { it.isNotBlank() && it == other.body.stripInvisibleAndTrim() }

/** Only pair a one-to-one match, never two synthetic rows against one real row or vice versa. */
internal fun uniqueSmsPair(
    local: Message, drafts: List<Message>, provider: List<Message>,
): Message? {
    val real = provider.singleOrNull { local.matchesLocalSms(it) } ?: return null
    return real.takeIf { drafts.singleOrNull { candidate -> real.matchesLocalSms(candidate) }?.id == local.id }
}

/**
 * Call inside the same Room transaction as the real INSERT, and before it. Existing provider
 * rows are not evidence that a later, identical notification is a duplicate. Include other
 * visible provider rows to catch ambiguity across scan pages. Never consume a recycled draft.
 */
internal fun Context.reconcileNewInboxRows(rows: List<Message>): Map<Long, Message> {
    val base = IncomingSmsService.SYNTHETIC_MESSAGE_BASE
    val real = rows.filter { it.id in 1L until base && !it.isMMS && !it.isScheduled &&
        it.type == 1 && it.subscriptionId >= 0 }.distinctBy { it.id }
    if (real.isEmpty()) return emptyMap()
    val drafts = messagesDB.getSyntheticMessagesBetween(base, real.minOf { it.date } - 2, real.maxOf { it.date } + 2)
    if (drafts.isEmpty()) return emptyMap()

    val removed = mutableMapOf<Long, Message>()
    val byDate = real.groupBy { it.date }
    for (local in drafts) {
        val candidates = (local.date - 2..local.date + 2).flatMap { byDate[it].orEmpty() }
        val matched = uniqueSmsPair(local, drafts, candidates) ?: continue
        // Include competitors on the far side of the real row's time window too.
        val allDrafts = messagesDB.getSyntheticMessagesBetween(base, matched.date - 2, matched.date + 2)
        if (allDrafts.singleOrNull { matched.matchesLocalSms(it) }?.id != local.id) continue
        if (messagesDB.getMessageWithKey(matched.id, false) != null) continue
        if (messagesDB.getInboxSmsBetween(local.date - 2, local.date + 2).any {
                it.id < base && local.matchesLocalSms(it)
            }) continue
        messagesDB.deleteByKey(local.id, false)
        if (local.threadId != matched.threadId && !messagesDB.hasThreadMessages(local.threadId)) {
            conversationsDB.deleteThreadId(local.threadId)
        }
        removed[local.id] = matched
    }
    return removed
}
