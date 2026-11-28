package org.fossify.messages.receivers

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.RemoteInput
import org.fossify.commons.extensions.notificationManager
import org.fossify.commons.extensions.showErrorToast
import org.fossify.commons.helpers.ensureBackgroundThread
import org.fossify.messages.extensions.*
import org.fossify.messages.forwarding.SmsDirectSendGuard
import org.fossify.messages.helpers.REPLY
import org.fossify.messages.helpers.THREAD_ID
import org.fossify.messages.helpers.THREAD_NUMBER
import org.fossify.messages.helpers.refreshConversations
import org.fossify.messages.helpers.refreshMessages
import org.fossify.messages.messaging.sendMessageCompat
import org.fossify.messages.services.IncomingSmsService

import org.fossify.messages.messaging.SimResolutionRequest
import org.fossify.messages.messaging.SubscriptionResolver
import org.fossify.messages.models.SmsSendTriggerType

class DirectReplyReceiver : BroadcastReceiver() {
    @SuppressLint("MissingPermission")
    override fun onReceive(context: Context, intent: Intent) {
        val address = intent.getStringExtra(THREAD_NUMBER)
        val threadId = intent.getLongExtra(THREAD_ID, 0L)
        var body = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(REPLY)?.toString() ?: return

        body = context.removeDiacriticsIfNeeded(body)
        if (body.isBlank()) return

        if (address != null) {
            val simResult = SubscriptionResolver.resolve(
                context,
                SimResolutionRequest(
                    targetAddress = address,
                    allowFallback = true
                )
            )
            val subscriptionId: Int? = if (simResult.isSuccessful) simResult.resolvedSubscriptionId else null

            val pendingResult = goAsync()
            val appContext = context.applicationContext
            ensureBackgroundThread {
                try {
                    val isSyntheticThread = threadId >= IncomingSmsService.SYNTHETIC_MESSAGE_BASE
                    val providerThreadId = if (!isSyntheticThread && threadId > 0L) {
                        threadId
                    } else {
                        runCatching { appContext.getThreadId(address) }.getOrDefault(0L)
                            .takeIf { it in 1 until IncomingSmsService.SYNTHETIC_MESSAGE_BASE } ?: 0L
                    }

                    try {
                        SmsDirectSendGuard.recordOutboundContent(
                            renderedContent = body,
                            source = "direct-reply",
                            context = appContext,
                        )
                        appContext.sendMessageCompat(
                            text = body,
                            addresses = listOf(address),
                            subId = subscriptionId,
                            attachments = emptyList(),
                            propagateErrors = true,
                            triggerType = SmsSendTriggerType.DIRECT_REPLY
                        )
                        if (providerThreadId > 0L) {
                            val message = appContext.getMessages(
                                threadId = providerThreadId,
                                includeScheduledMessages = false,
                                limit = 1,
                            ).lastOrNull()
                            if (message != null) {
                                appContext.messagesDB.insertOrUpdate(message)
                                appContext.updateLastConversationMessage(providerThreadId)
                            }
                        }
                    } catch (e: Exception) {
                        appContext.showErrorToast(e)
                        return@ensureBackgroundThread
                    }

                    // Mark read BEFORE dismissing notification so NotificationHelper's async read check
                    // never races and leaves a stuck RemoteInput spinner or unread badge.
                    if (providerThreadId > 0L) {
                        runCatching { appContext.markThreadMessagesRead(providerThreadId) }
                        runCatching { appContext.conversationsDB.markRead(providerThreadId) }
                    }
                    if (isSyntheticThread && threadId > 0L) {
                        runCatching {
                            appContext.messagesDB.getNonRecycledThreadMessages(threadId)
                                .filter { !it.read }
                                .forEach { unreadMsg ->
                                    appContext.messagesDB.insertOrUpdate(unreadMsg.copy(read = true))
                                }
                            val existingConv = appContext.conversationsDB.getConversationWithThreadId(threadId)
                            if (existingConv != null) {
                                appContext.conversationsDB.insertOrUpdate(
                                    existingConv.copy(
                                        snippet = body,
                                        date = (System.currentTimeMillis() / 1000).toInt(),
                                        read = true,
                                        unreadCount = 0,
                                    )
                                )
                            } else {
                                appContext.conversationsDB.markRead(threadId)
                            }
                        }
                    } else if (threadId > 0L && threadId != providerThreadId) {
                        runCatching { appContext.conversationsDB.markRead(threadId) }
                    }

                    if (threadId != 0L) {
                        appContext.notificationManager.cancel(threadId.hashCode())
                    }
                    if (providerThreadId > 0L && providerThreadId != threadId) {
                        appContext.notificationManager.cancel(providerThreadId.hashCode())
                    }
                    refreshMessages()
                    refreshConversations()
                } finally {
                    pendingResult.finish()
                }
            }
        }
    }
}
