package org.fossify.messages.receivers

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import java.util.concurrent.ConcurrentHashMap
import org.fossify.commons.extensions.showErrorToast
import org.fossify.commons.helpers.ensureBackgroundThread
import org.fossify.messages.extensions.conversationsDB
import org.fossify.messages.extensions.deleteScheduledMessage
import org.fossify.messages.extensions.getAddresses
import org.fossify.messages.extensions.messagesDB
import org.fossify.messages.forwarding.SmsDirectSendGuard
import org.fossify.messages.helpers.SCHEDULED_MESSAGE_ID
import org.fossify.messages.helpers.THREAD_ID
import org.fossify.messages.helpers.refreshConversations
import org.fossify.messages.helpers.refreshMessages
import org.fossify.messages.messaging.sendMessageCompat
import org.fossify.messages.models.Message
import kotlin.time.Duration.Companion.minutes

class ScheduledMessageReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        val wakelock = powerManager.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "simple.messenger:scheduled.message.receiver"
        )
        wakelock.acquire(1.minutes.inWholeMilliseconds)

        val pendingResult = goAsync()
        ensureBackgroundThread {
            try {
                handleIntent(context, intent)
            } finally {
                try {
                    if (wakelock.isHeld) wakelock.release()
                } catch (_: Exception) {
                }

                pendingResult.finish()
            }
        }
    }

    private fun handleIntent(context: Context, intent: Intent) {
        val threadId = intent.getLongExtra(THREAD_ID, 0L)
        val messageId = intent.getLongExtra(SCHEDULED_MESSAGE_ID, 0L)
        if (messageId <= 0L || !claimInFlight(messageId)) {
            return
        }

        var deletedScheduledRow = false
        var submittedToCarrier = false
        var claimedMessage: Message? = null

        try {
            val message = try {
                context.messagesDB.getScheduledMessageWithId(threadId, messageId)
            } catch (e: Exception) {
                e.printStackTrace()
                return
            }
            claimedMessage = message

            val addresses = message.participants.getAddresses()
            val attachments = message.attachment?.attachments ?: emptyList()
            if (addresses.isEmpty()) return

            // Claim and delete the scheduled row BEFORE invoking carrier submission so concurrent
            // RescheduleAlarmsReceiver / App startup scans cannot re-arm and double-send it.
            context.deleteScheduledMessage(messageId)
            deletedScheduledRow = true

            if (message.body.isNotBlank()) {
                SmsDirectSendGuard.recordOutboundContent(
                    renderedContent = message.body,
                    source = "scheduled:$messageId",
                    context = context,
                )
            }

            context.sendMessageCompat(
                text = message.body,
                addresses = addresses,
                subId = message.subscriptionId,
                attachments = attachments,
                propagateErrors = true,
                triggerType = org.fossify.messages.models.SmsSendTriggerType.SCHEDULED_ALARM,
                beforeBillableSubmit = { _ ->
                    submittedToCarrier = true
                    if (message.body.isNotBlank()) {
                        SmsDirectSendGuard.recordOutboundContent(
                            renderedContent = message.body,
                            source = "scheduled:$messageId",
                            context = context,
                        )
                    }
                }
            )
            submittedToCarrier = true

            for (candidateThreadId in setOf(messageId, threadId)) {
                if (candidateThreadId > 0L &&
                    context.conversationsDB.getConversationWithThreadId(candidateThreadId)?.isScheduled == true &&
                    context.messagesDB.getNonRecycledThreadMessages(candidateThreadId).isEmpty() &&
                    context.messagesDB.getScheduledThreadMessages(candidateThreadId).isEmpty()
                ) {
                    context.conversationsDB.deleteThreadId(candidateThreadId)
                }
            }
            refreshMessages()
            refreshConversations()
        } catch (e: Exception) {
            if (deletedScheduledRow && !submittedToCarrier && claimedMessage != null) {
                runCatching { context.messagesDB.insertOrUpdate(claimedMessage) }
            }
            context.showErrorToast(e)
        } catch (e: Error) {
            if (deletedScheduledRow && !submittedToCarrier && claimedMessage != null) {
                runCatching { context.messagesDB.insertOrUpdate(claimedMessage) }
            }
            context.showErrorToast(
                e.localizedMessage ?: context.getString(org.fossify.commons.R.string.unknown_error_occurred)
            )
        } finally {
            releaseInFlight(messageId)
        }
    }

    companion object {
        private val inFlightMessageIds: MutableSet<Long> = ConcurrentHashMap.newKeySet()

        fun claimInFlight(messageId: Long): Boolean =
            messageId > 0L && inFlightMessageIds.add(messageId)

        fun releaseInFlight(messageId: Long) {
            if (messageId > 0L) {
                inFlightMessageIds.remove(messageId)
            }
        }

        fun isInFlight(messageId: Long): Boolean =
            messageId > 0L && inFlightMessageIds.contains(messageId)

        fun cancelInFlightAlarms(context: Context) {
            if (inFlightMessageIds.isEmpty()) return
            val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
            for (id in inFlightMessageIds) {
                runCatching {
                    val pi = PendingIntent.getBroadcast(
                        context,
                        id.toInt(),
                        Intent(context, ScheduledMessageReceiver::class.java),
                        PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE,
                    )
                    if (pi != null) {
                        alarmManager.cancel(pi)
                        pi.cancel()
                    }
                }
            }
        }
    }
}
