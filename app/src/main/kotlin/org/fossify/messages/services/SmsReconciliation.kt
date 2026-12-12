package org.fossify.messages.services

import org.fossify.messages.models.Message
import org.fossify.messages.helpers.stripInvisibleAndTrim

/** Match only a unique inbox pair. A provider id already in Room has already had its chance. */
internal fun Message.matchesLocalSms(other: Message): Boolean =
    type == 1 && other.type == 1 && !isMMS && !other.isMMS && !isScheduled && !other.isScheduled &&
        subscriptionId >= 0 && sameSmsSource(senderPhoneNumber, subscriptionId,
            other.senderPhoneNumber, other.subscriptionId) &&
        kotlin.math.abs(date.toLong() - other.date) <= 2L &&
        body.stripInvisibleAndTrim().let { it.isNotBlank() && it == other.body.stripInvisibleAndTrim() }
