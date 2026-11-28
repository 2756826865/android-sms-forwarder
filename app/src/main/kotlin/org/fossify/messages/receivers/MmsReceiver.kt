package org.fossify.messages.receivers

import android.content.Context
import android.net.Uri
import com.bumptech.glide.Glide
import com.klinker.android.send_message.MmsReceivedReceiver
import org.fossify.commons.extensions.baseConfig
import org.fossify.messages.extensions.getOptionalPrivateContactsCursor as getMyContactsCursor
import org.fossify.commons.extensions.isNumberBlocked
import org.fossify.commons.extensions.showErrorToast
import org.fossify.commons.helpers.ContactLookupResult
import org.fossify.commons.helpers.SimpleContactsHelper
import org.fossify.commons.helpers.ensureBackgroundThread
import org.fossify.messages.R
import org.fossify.messages.extensions.getConversations
import org.fossify.messages.extensions.config
import org.fossify.messages.extensions.getMMS
import org.fossify.messages.extensions.getLatestMMS
import org.fossify.messages.extensions.getNameFromAddress
import org.fossify.messages.extensions.insertOrUpdateConversation
import org.fossify.messages.extensions.showReceivedMessageNotification
import org.fossify.messages.helpers.ReceiverUtils.isMessageFilteredOut
import org.fossify.messages.helpers.refreshConversations
import org.fossify.messages.helpers.refreshMessages
import org.fossify.messages.models.Message

class MmsReceiver : MmsReceivedReceiver() {

    override fun isAddressBlocked(context: Context, address: String): Boolean {
        if (context.config.isNumberWhitelisted(address)) return false
        if (context.config.isNumberBlacklisted(address)) return true
        if (context.isNumberBlocked(address)) return true
        if (context.baseConfig.blockUnknownNumbers) {
            return context.getMyContactsCursor(favoritesOnly = false, withPhoneNumbersOnly = true).use { privateCursor ->
                val result = SimpleContactsHelper(context).existsSync(address, privateCursor)
                result == ContactLookupResult.NotFound
            }
        }

        return false
    }

    override fun isContentBlocked(context: Context, content: String): Boolean {
        return isMessageFilteredOut(context, content)
    }

    override fun onMessageReceived(context: Context, messageUri: Uri?) {
        val pendingResult = goAsync()
        val appContext = context.applicationContext
        val size = appContext.resources.getDimension(R.dimen.notification_large_icon_size).toInt()
        ensureBackgroundThread {
            try {
                var mms = if (messageUri != null) {
                    appContext.getMMS(messageUri)
                } else {
                    appContext.getLatestMMS()
                } ?: return@ensureBackgroundThread

                var address = mms.getSender()?.phoneNumbers?.firstOrNull()?.normalizedNumber
                    ?: mms.senderPhoneNumber
                if (address.isBlank() && messageUri != null) {
                    runCatching { Thread.sleep(250) }
                    appContext.getMMS(messageUri)?.let { refreshed ->
                        mms = refreshed
                        address = refreshed.getSender()?.phoneNumbers?.firstOrNull()?.normalizedNumber
                            ?: refreshed.senderPhoneNumber
                    }
                }
                handleMmsMessage(appContext, mms, size, address)
            } finally {
                pendingResult?.finish()
            }
        }
    }

    override fun onError(context: Context, error: String) {
        context.showErrorToast(context.getString(R.string.couldnt_download_mms))
    }

    private fun handleMmsMessage(
        context: Context,
        mms: Message,
        size: Int,
        address: String
    ) {
        val glideBitmap = try {
            Glide.with(context)
                .asBitmap()
                .load(mms.attachment!!.attachments.first().getUri())
                .centerCrop()
                .into(size, size)
                .get()
        } catch (e: Exception) {
            null
        }


        val senderName = context.getMyContactsCursor(favoritesOnly = false, withPhoneNumbersOnly = true).use {
            context.getNameFromAddress(address, it)
        }

        context.showReceivedMessageNotification(
            messageId = mms.id,
            address = address,
            senderName = senderName,
            body = mms.body,
            threadId = mms.threadId,
            bitmap = glideBitmap
        )

        val conversation = context.getConversations(mms.threadId).firstOrNull()
        if (conversation != null) {
            runCatching { context.insertOrUpdateConversation(conversation) }
        }
        runCatching { forwardIncomingMmsSummaryIfEnabled(context.applicationContext, mms, address) }
        refreshMessages()
        refreshConversations()
    }

    private fun forwardIncomingMmsSummaryIfEnabled(context: Context, mms: Message, address: String) {
        val multiConfig = org.fossify.messages.forwarding.MultiForwardConfig(context)
        if (!multiConfig.forwardMmsSummary) return
        if (org.fossify.messages.forwarding.ForwardingPauseController.isPaused(context)) return
        val sender = address.trim().ifBlank { "未知彩信发件人" }
        if (address.isNotBlank() && isAddressBlocked(context, address)) return
        val attachmentCount = mms.attachment?.attachments?.size ?: 0
        val mimeHint = mms.attachment?.attachments
            ?.mapNotNull { it.mimetype.takeIf(String::isNotBlank) }
            ?.distinct()
            ?.joinToString(", ")
            .orEmpty()
        val textPart = mms.body.trim()
        if (textPart.isNotBlank() && isContentBlocked(context, textPart)) return
        val summaryBody = buildString {
            append("【收到彩信 MMS】")
            if (textPart.isNotBlank()) {
                append('\n').append(textPart)
            }
            if (attachmentCount > 0) {
                append("\n📎 附件数量：").append(attachmentCount)
                if (mimeHint.isNotBlank()) append("（").append(mimeHint).append("）")
            }
        }
        val receivedAt = System.currentTimeMillis()
        // Use dedicated `mms-` prefix so `pdu._id` NEVER collides with `Telephony.Sms._ID` (`sms-<id>`)!
        val mmsUniqueId = "mms-${mms.id}-${mms.date}"
        val ruleDecision = org.fossify.messages.services.IncomingSmsService.evaluateCheapRules(
            context = context,
            address = sender,
            body = summaryBody,
            subscriptionId = mms.subscriptionId,
            receivedAt = receivedAt,
        )
        org.fossify.messages.services.IncomingSmsService.enqueueForwardingFallback(
            context = context,
            address = sender,
            body = summaryBody,
            receivedAt = receivedAt,
            subscriptionId = mms.subscriptionId,
            uniqueId = mmsUniqueId,
            operationId = null,
            ruleDecision = ruleDecision,
            threadId = mms.threadId,
        )
    }
}
