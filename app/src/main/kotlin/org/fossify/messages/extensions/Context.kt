package org.fossify.messages.extensions

import android.annotation.SuppressLint
import android.app.Application
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteException
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.ContactsContract.PhoneLookup
import android.provider.OpenableColumns
import android.provider.Telephony.Mms
import android.provider.Telephony.MmsSms
import android.provider.Telephony.Sms
import android.provider.Telephony.Threads
import android.provider.Telephony.ThreadsColumns
import android.telephony.SubscriptionManager
import android.text.TextUtils
import androidx.core.net.toUri
import com.bumptech.glide.Glide
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.bumptech.glide.request.RequestOptions
import com.google.android.mms.pdu_alt.PduHeaders
import org.fossify.commons.extensions.getBlockedNumbers
import org.fossify.commons.extensions.getIntValue
import org.fossify.commons.extensions.getIntValueOr
import org.fossify.commons.extensions.getLongValue
import org.fossify.messages.services.reconcileNewInboxRows
import org.fossify.messages.extensions.getOptionalPrivateContactsCursor as getMyContactsCursor
import org.fossify.commons.extensions.getStringValue
import org.fossify.commons.extensions.hasPermission
import org.fossify.commons.extensions.isNumberBlocked
import org.fossify.commons.extensions.normalizeString
import org.fossify.commons.extensions.notificationManager
import org.fossify.commons.extensions.queryCursor
import org.fossify.commons.extensions.showErrorToast
import org.fossify.commons.extensions.toast
import org.fossify.commons.extensions.trimToComparableNumber
import org.fossify.commons.helpers.DAY_SECONDS
import org.fossify.commons.helpers.MONTH_SECONDS
import org.fossify.commons.helpers.MyContactsContentProvider
import org.fossify.commons.helpers.PERMISSION_READ_CONTACTS
import org.fossify.commons.helpers.PERMISSION_READ_SMS
import org.fossify.commons.helpers.SimpleContactsHelper
import org.fossify.commons.helpers.ensureBackgroundThread
import org.fossify.commons.helpers.isQPlus
import org.fossify.commons.models.PhoneNumber
import org.fossify.commons.models.SimpleContact
import org.fossify.messages.R
import org.fossify.messages.databases.MessagesDatabase
import org.fossify.messages.helpers.AttachmentUtils.parseAttachmentNames
import org.fossify.messages.helpers.Config
import org.fossify.messages.helpers.FILE_SIZE_NONE
import org.fossify.messages.helpers.MAX_MESSAGE_LENGTH
import org.fossify.messages.helpers.MESSAGES_LIMIT
import org.fossify.messages.helpers.MessagingCache
import org.fossify.messages.helpers.PhoneNumberDisplayHelper
import org.fossify.messages.helpers.YellowPageHelper
import org.fossify.messages.helpers.NotificationHelper
import org.fossify.messages.helpers.ShortcutHelper
import org.fossify.messages.helpers.ThreadRecipient
import org.fossify.messages.helpers.parseThreadRecipientIds
import org.fossify.messages.helpers.resolveThreadRecipients
import org.fossify.messages.helpers.generateRandomId
import org.fossify.messages.interfaces.AttachmentsDao
import org.fossify.messages.interfaces.ConversationsDao
import org.fossify.messages.interfaces.DraftsDao
import org.fossify.messages.interfaces.MessageAttachmentsDao
import org.fossify.messages.interfaces.MessagesDao
import org.fossify.messages.messaging.MessagingUtils
import org.fossify.messages.messaging.MessagingUtils.Companion.ADDRESS_SEPARATOR
import org.fossify.messages.messaging.SmsSender
import org.fossify.messages.messaging.scheduleMessage
import org.fossify.messages.messaging.cancelScheduleSendPendingIntent
import org.fossify.messages.models.Attachment
import org.fossify.messages.models.Conversation
import org.fossify.messages.models.Draft
import org.fossify.messages.models.Message
import org.fossify.messages.models.MessageAttachment
import org.fossify.messages.models.NamePhoto
import org.fossify.messages.models.RecycleBinMessage
import org.xmlpull.v1.XmlPullParserException
import java.io.FileNotFoundException
import kotlin.time.Duration.Companion.minutes

val Context.config: Config
    get() = Config.newInstance(applicationContext)

fun Context.getMessagesDB() = MessagesDatabase.getInstance(this)

val Context.conversationsDB: ConversationsDao
    get() = getMessagesDB().ConversationsDao()

val Context.attachmentsDB: AttachmentsDao
    get() = getMessagesDB().AttachmentsDao()

val Context.messageAttachmentsDB: MessageAttachmentsDao
    get() = getMessagesDB().MessageAttachmentsDao()

val Context.messagesDB: MessagesDao
    get() = getMessagesDB().MessagesDao()

val Context.draftsDB: DraftsDao
    get() = getMessagesDB().DraftsDao()

val Context.notificationHelper
    get() = NotificationHelper(this)

val Context.messagingUtils
    get() = MessagingUtils(this)

val Context.smsSender
    get() = SmsSender.getInstance(applicationContext as Application)

val Context.shortcutHelper get() = ShortcutHelper(this)

fun Context.getMessages(
    threadId: Long,
    address: String? = null,
    dateFrom: Int = -1,
    includeScheduledMessages: Boolean = true,
    limit: Int = MESSAGES_LIMIT,
    strict: Boolean = false,
    traceId: String? = null,
): ArrayList<Message> {
    val uri = Sms.CONTENT_URI
    val projection = arrayOf(
        Sms._ID, Sms.BODY, Sms.TYPE, Sms.ADDRESS, Sms.DATE, Sms.READ,
        Sms.THREAD_ID, Sms.SUBSCRIPTION_ID, Sms.STATUS
    )

    val rangeQuery = if (dateFrom == -1) "" else "AND ${Sms.DATE} < ${dateFrom.toLong() * 1000}"
    val selection = "${Sms.THREAD_ID} = ? $rangeQuery"
    val selectionArgs = arrayOf(threadId.toString())
    val sortOrder = "${Sms.DATE} DESC LIMIT $limit"

    val messages = ArrayList<Message>()

    try {
        if (!hasPermission(PERMISSION_READ_SMS)) {
            if (strict) throw SecurityException("SMS_PERMISSION_DENIED")
            return ArrayList(messagesDB.getNonRecycledThreadMessages(threadId))
        }

        // 优先尝试按 threadId 查询
        if (strict) {
            val cursor = contentResolver.query(uri, projection, selection, selectionArgs, sortOrder)
                ?: error("sms_provider_cursor_unavailable")
            cursor.use { while (it.moveToNext()) parseSmsFromCursor(it, messages) }
        } else {
            queryCursor(uri, projection, selection, selectionArgs, sortOrder, showErrors = true) { cursor ->
                parseSmsFromCursor(cursor, messages)
            }
        }

        // 小米/HyperOS 兼容性兜底：
        // 修改策略：只有当主查询（按 ID）确实没有返回任何消息，且提供了号码时，才触发按号码的全库查询。
        // 这避免了短号码（服务号）每次查询都触发无意义的 fallback。
        val targetAddress = if (messages.isNotEmpty()) null else address ?: if (threadId != 0L) getPhoneNumbersFromSmsTable(threadId).firstOrNull() else null
        if (messages.isEmpty() && !targetAddress.isNullOrBlank()) {
            val addrSelection = "${Sms.ADDRESS} = ? $rangeQuery"
            val addrArgs = arrayOf(targetAddress)
            contentResolver.query(uri, projection, addrSelection, addrArgs, sortOrder)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val existingIds = messages.map { it.id }.toSet()
                    do {
                        val id = cursor.getLongValue(Sms._ID)
                        if (!existingIds.contains(id)) {
                            parseSmsFromCursor(cursor, messages, forceThreadId = threadId)
                        }
                    } while (cursor.moveToNext())
                }
            }
        }

        messages.addAll(getMMS(threadId, sortOrder, dateFrom))
    } catch (error: Exception) {
        if (error is java.util.concurrent.CancellationException) throw error
        android.util.Log.w("SmsSync", "trace=$traceId getMessages_failed kind=${error.javaClass.simpleName}")
        if (strict) throw error
        messages.clear()
    }

    // Cached messages provide a fallback, while current provider values remain authoritative.
    val localMessages = try {
        messagesDB.getNonRecycledThreadMessages(threadId)
    } catch (_: Exception) {
        emptyList()
    }
    val finalMessages = ArrayList(org.fossify.messages.helpers.mergeThreadMessageSources(
        provider = messages,
        cached = localMessages,
        dateBefore = dateFrom,
        includeScheduled = includeScheduledMessages
    ).filter { it.participants.isNotEmpty() }
        .sortedWith(compareBy<Message> { it.date }.thenBy { it.id })
        .takeLast(limit))

    return finalMessages
}

private fun Context.parseSmsFromCursor(
    cursor: Cursor,
    messages: ArrayList<Message>,
    forceThreadId: Long? = null
) {
    val senderNumber = cursor.getStringValue(Sms.ADDRESS) ?: return
    // Blocking controls incoming notifications/forwarding, not access to stored SMS.
    // Keep provider messages visible even after the sender is added to the system blocklist.

    val id = cursor.getLongValue(Sms._ID)
    val body = cursor.getStringValue(Sms.BODY) ?: ""
    val type = cursor.getIntValue(Sms.TYPE)
    val namePhoto = getNameAndPhotoFromPhoneNumber(senderNumber)
    val rawDate = cursor.getLongValue(Sms.DATE)
    val date = if (rawDate > 9999999999L) (rawDate / 1000L).toInt() else rawDate.toInt()
    val read = cursor.getIntValue(Sms.READ) == 1
    val thread = forceThreadId ?: cursor.getLongValue(Sms.THREAD_ID)
    var subscriptionId = cursor.getIntValueOr(Sms.SUBSCRIPTION_ID, SubscriptionManager.INVALID_SUBSCRIPTION_ID)
    if (subscriptionId == SubscriptionManager.INVALID_SUBSCRIPTION_ID) {
        subscriptionId = cursor.getIntValueOr("sim_id", SubscriptionManager.INVALID_SUBSCRIPTION_ID)
    }
    val status = cursor.getIntValue(Sms.STATUS)

    val participants = senderNumber.split(ADDRESS_SEPARATOR).map { number ->
        val participantPhoto = getNameAndPhotoFromPhoneNumber(number)
        SimpleContact(
            rawId = 0, contactId = 0, name = participantPhoto.name, photoUri = participantPhoto.photoUri ?: "",
            phoneNumbers = arrayListOf(PhoneNumber(number, 0, "", number)),
            birthdays = ArrayList(), anniversaries = ArrayList()
        )
    }

    messages.add(Message(
        id = id, body = body, type = type, status = status,
        participants = ArrayList(participants), date = date, read = read,
        threadId = thread, isMMS = false, attachment = null,
        senderPhoneNumber = senderNumber, senderName = namePhoto.name,
        senderPhotoUri = namePhoto.photoUri ?: "", subscriptionId = subscriptionId
    ))
}

// as soon as a message contains multiple recipients it counts as an MMS instead of SMS
fun Context.getMMS(
    threadId: Long? = null,
    sortOrder: String? = null,
    dateFrom: Int = -1,
    uri: Uri = Mms.CONTENT_URI,
    strict: Boolean = false,
): ArrayList<Message> {
    val projection = arrayOf(
        Mms._ID,
        Mms.DATE,
        Mms.READ,
        Mms.MESSAGE_BOX,
        Mms.THREAD_ID,
        Mms.SUBSCRIPTION_ID,
        Mms.STATUS
    )

    var selection: String? = null
    var selectionArgs: Array<String>? = null

    if (threadId == null && dateFrom != -1) {
        // Should not multiply 1000 here, because date in mms's database is different from sms's.
        selection = "${Sms.DATE} < ${dateFrom.toLong()}"
    } else if (threadId != null && dateFrom == -1) {
        selection = "${Sms.THREAD_ID} = ?"
        selectionArgs = arrayOf(threadId.toString())
    } else if (threadId != null) {
        selection = "${Sms.THREAD_ID} = ? AND ${Sms.DATE} < ${dateFrom.toLong()}"
        selectionArgs = arrayOf(threadId.toString())
    }

    val messages = ArrayList<Message>()
    val contactsMap = HashMap<Int, SimpleContact>()
    val consume: (Cursor) -> Unit = { cursor ->
        val mmsId = cursor.getLongValue(Mms._ID)
        val type = cursor.getIntValue(Mms.MESSAGE_BOX)
        val date = cursor.getLongValue(Mms.DATE).toInt()
        val read = cursor.getIntValue(Mms.READ) == 1
        val threadId = cursor.getLongValue(Mms.THREAD_ID)
        val subscriptionId = cursor.getIntValue(Mms.SUBSCRIPTION_ID)
        val status = cursor.getIntValue(Mms.STATUS)
        val participants = getThreadParticipants(threadId, contactsMap).ifEmpty {
            // Do not overwrite a stored MMS's known participants with an empty
            // result when the provider temporarily cannot resolve its keys.
            messagesDB.getMessageWithKey(mmsId, true)
                ?.takeIf { !it.isScheduled && it.threadId == threadId }
                ?.participants ?: arrayListOf()
        }

        val isMMS = true
        val attachment = try {
            getMmsAttachment(mmsId)
        } catch (e: Exception) {
            if (strict) throw e
            e.printStackTrace()
            MessageAttachment(mmsId, "", arrayListOf())
        }
        val body = attachment.text
        var senderNumber = ""
        var senderName = ""
        var senderPhotoUri = ""

        if (type != Mms.MESSAGE_BOX_SENT && type != Mms.MESSAGE_BOX_FAILED) {
            senderNumber = try {
                getMMSSender(mmsId)
            } catch (e: Exception) {
                if (strict) throw e
                e.printStackTrace()
                ""
            }
            val namePhoto = getNameAndPhotoFromPhoneNumber(senderNumber)
            senderName = namePhoto.name
            senderPhotoUri = namePhoto.photoUri ?: ""
        }

        val message =
            Message(
                id = mmsId,
                body = body,
                type = type,
                status = status,
                participants = participants,
                date = date,
                read = read,
                threadId = threadId,
                isMMS = isMMS,
                attachment = attachment,
                senderPhoneNumber = senderNumber,
                senderName = senderName,
                senderPhotoUri = senderPhotoUri,
                subscriptionId = subscriptionId
            )
        messages.add(message)

        participants.forEach {
            contactsMap[it.rawId] = it
        }
    }

    if (strict) {
        val cursor = contentResolver.query(uri, projection, selection, selectionArgs, sortOrder)
            ?: error("MMS_NULL_CURSOR")
        cursor.use { while (it.moveToNext()) consume(it) }
    } else {
        queryCursor(uri, projection, selection, selectionArgs, sortOrder, showErrors = true) { consume(it) }
    }
    return messages
}

fun Context.getMMSSender(msgId: Long): String {
    val uri = "${Mms.CONTENT_URI}/$msgId/addr".toUri()
    val projection = arrayOf(
        Mms.Addr.ADDRESS
    )

    val selection = "${Mms.Addr.TYPE} = ?"
    val selectionArgs = arrayOf(PduHeaders.FROM.toString())

    try {
        contentResolver.query(uri, projection, selection, selectionArgs, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                return cursor.getStringValue(Mms.Addr.ADDRESS)
            }
        }
    } catch (_: Exception) {
    }
    return ""
}

fun Context.getUnreadCountsByThread(threadId: Long? = null): Map<Long, Int> {
    val result = HashMap<Long, Int>(128)

    fun bump(id: Long) {
        result[id] = (result[id] ?: 0) + 1
    }

    // Unread SMS
    queryCursor(
        uri = Sms.CONTENT_URI,
        projection = arrayOf(Sms.THREAD_ID),
        selection = "${Sms.READ}=0 AND ${Sms.TYPE}=${Sms.MESSAGE_TYPE_INBOX}" +
            if (threadId != null) " AND ${Sms.THREAD_ID} = ?" else "",
        selectionArgs = threadId?.let { arrayOf(it.toString()) },
        showErrors = false
    ) { bump(it.getLongValue(Sms.THREAD_ID)) }

    // Unread MMS
    queryCursor(
        uri = Mms.CONTENT_URI,
        projection = arrayOf(Mms.THREAD_ID),
        selection = "${Mms.READ}=0 AND ${Mms.MESSAGE_BOX}=${Mms.MESSAGE_BOX_INBOX}" +
            if (threadId != null) " AND ${Mms.THREAD_ID} = ?" else "",
        selectionArgs = threadId?.let { arrayOf(it.toString()) },
        showErrors = false
    ) { bump(it.getLongValue(Mms.THREAD_ID)) }

    return result
}

/** A null/failed cursor must not be mistaken for a successful zero-unread snapshot. */
private fun Context.getUnreadCountsByThreadStrict(threadId: Long?): Map<Long, Int> {
    val counts = HashMap<Long, Int>()
    for ((uri, selection) in listOf(
        Sms.CONTENT_URI to "${Sms.READ}=0 AND ${Sms.TYPE}=${Sms.MESSAGE_TYPE_INBOX}",
        Mms.CONTENT_URI to "${Mms.READ}=0 AND ${Mms.MESSAGE_BOX}=${Mms.MESSAGE_BOX_INBOX}"
    )) {
        val filter = selection + if (threadId != null) " AND ${Sms.THREAD_ID}=?" else ""
        val cursor = contentResolver.query(uri, arrayOf(Sms.THREAD_ID), filter,
            threadId?.let { arrayOf(it.toString()) }, null)
            ?: throw IllegalStateException("Unread query returned no cursor")
        cursor.use {
            while (it.moveToNext()) {
                val id = it.getLong(0)
                counts[id] = (counts[id] ?: 0) + 1
            }
        }
    }
    return counts
}

/** Read message timestamps in two batched queries rather than trusting OEM thread metadata. */
private fun Context.getStoredThreadDates(threadId: Long?): Map<Long, Int> {
    val dates = HashMap<Long, Int>()
    val rowCap = if (threadId != null) 1 else 2000
    for ((uri, threadColumn, dateColumn, milliseconds) in listOf(
        StoredThreadDateSource(Sms.CONTENT_URI, Sms.THREAD_ID, Sms.DATE, true),
        StoredThreadDateSource(Mms.CONTENT_URI, Mms.THREAD_ID, Mms.DATE, false)
    )) {
        try {
            val sortOrder = "$dateColumn DESC LIMIT $rowCap"
            val cursor = try {
                contentResolver.query(
                    uri, arrayOf(threadColumn, dateColumn),
                    threadId?.let { "$threadColumn = ?" },
                    threadId?.let { arrayOf(it.toString()) }, sortOrder
                )
            } catch (_: Exception) {
                contentResolver.query(
                    uri, arrayOf(threadColumn, dateColumn),
                    threadId?.let { "$threadColumn = ?" },
                    threadId?.let { arrayOf(it.toString()) }, "$dateColumn DESC"
                )
            }
            cursor?.use { c ->
                var readRows = 0
                while (readRows < rowCap && c.moveToNext()) {
                    readRows++
                    val id = c.getLongValue(threadColumn)
                    val raw = c.getLongValue(dateColumn)
                    val seconds = if (milliseconds) raw / 1000L else raw
                    if (seconds in 1..Int.MAX_VALUE.toLong()) {
                        dates[id] = maxOf(dates[id] ?: 0, seconds.toInt())
                    }
                }
            }
        } catch (_: Exception) {
            // An unavailable SMS or MMS source must not discard the other source or thread fallback.
        }
    }
    return dates
}

private data class StoredThreadDateSource(
    val uri: Uri, val threadColumn: String, val dateColumn: String, val milliseconds: Boolean
)

fun Context.getConversations(
    threadId: Long? = null,
    privateContacts: ArrayList<SimpleContact> = ArrayList(),
    strict: Boolean = false,
    diagnostics: org.fossify.messages.helpers.SmsSyncDiagnostics? = null,
): ArrayList<Conversation> {
    val uri = "${Threads.CONTENT_URI}?simple=true".toUri()
    val projection = mutableListOf(
        Threads._ID,
        Threads.SNIPPET,
        Threads.DATE,
        Threads.READ,
        Threads.RECIPIENT_IDS,
    )

    var selection: String? = null
    var selectionArgs = arrayOf<String>()
    if (threadId != null) {
        selection = "${Threads._ID} = ?"
        selectionArgs = arrayOf(threadId.toString())
    }

    val sortOrder = "${Threads.DATE} DESC"

    val conversations = ArrayList<Conversation>()
    val simpleContactHelper = SimpleContactsHelper(this)
    if (!hasPermission(PERMISSION_READ_SMS)) {
        diagnostics?.log("thread_query", "status=permission_denied result=local_fallback")
        if (strict) throw SecurityException("SMS_PERMISSION_DENIED")
        return ArrayList(conversationsDB.getAllRegular())
    }
    val unreadMap = runCatching { getUnreadCountsByThreadStrict(threadId) }.getOrNull()
    val storedThreadDates = getStoredThreadDates(threadId)
    var diagnosticTraversed = 0
    try {
        queryCursorUnsafe(
            uri,
            projection.toTypedArray(),
            selection,
            selectionArgs,
            sortOrder,
            onCursor = { c ->
                if (strict && c == null) error("thread_provider_cursor_unavailable")
                diagnostics?.optional("thread_cursor") {
                diagnostics.log("thread_cursor", if (c == null) "status=null_cursor" else "status=ok count=${c.count}")
            } }
        ) { cursor ->
            diagnosticTraversed++
            val id = cursor.getLongValue(Threads._ID)
            var snippet = cursor.getStringValue(Threads.SNIPPET) ?: ""
            if (snippet.isEmpty()) {
                snippet = getThreadSnippet(id)
            }

            var date = cursor.getLongValue(Threads.DATE)
            val diagnosticProviderDate = date
            if (date.toString().length > 10) {
                date /= 1000
            }
            date = maxOf(date, storedThreadDates[id]?.toLong() ?: 0L)
            diagnostics?.threadDate(id, diagnosticProviderDate, storedThreadDates[id], date)

            // drafts are stored locally they take priority over the original date
            val draft = draftsDB.getDraftById(id)
            if (draft != null) {
                date = maxOf(date, draft.date / 1000)
            }

            val rawIds = cursor.getStringValue(Threads.RECIPIENT_IDS)
            val recipients = resolveThreadRecipients(
                parseThreadRecipientIds(rawIds),
                lookup = { getPhoneNumberFromAddressId(it) },
                fallback = { getPhoneNumbersFromSmsTable(id) }
            )
            val phoneNumbers = recipients.map { it.number }

            // A system blocklist entry must not hide an existing conversation.
            if (phoneNumbers.isEmpty()) {
                diagnostics?.threadResolution(id, "unresolved_recipients_local_fallback")
                // An unresolved provider key does not prove that a thread was deleted.
                val storedConversation = conversationsDB.getConversationWithThreadId(id)
                diagnostics?.threadResolution(id, if (storedConversation == null) "unresolved_recipients_no_local_conversation" else "unresolved_recipients_using_local_conversation")
                storedConversation?.let(conversations::add)
                return@queryCursorUnsafe
            }

            val hasCommercialAddress = phoneNumbers.any { YellowPageHelper.isCommercialOrSpecialAddress(it) }
            val names = getThreadContactNames(phoneNumbers, privateContacts)
            val title = if (hasCommercialAddress) {
                names.firstOrNull() ?: phoneNumbers.first()
            } else {
                TextUtils.join(", ", names.toTypedArray())
            }
            val photoUri = if (phoneNumbers.size == 1 && hasPermission(PERMISSION_READ_CONTACTS)) {
                runCatching {
                    simpleContactHelper.getPhotoUriFromPhoneNumber(phoneNumbers.first())
                }.getOrDefault("")
            } else {
                ""
            }
            val isGroupConversation = phoneNumbers.size > 1 && !hasCommercialAddress
            val unreadCount = unreadMap?.get(id) ?: 0
            val read = if (unreadMap != null) unreadCount == 0 else cursor.getIntValue(Threads.READ) == 1
            val conversation = Conversation(
                threadId = id,
                snippet = snippet,
                date = date.toInt(),
                read = read,
                title = title,
                photoUri = photoUri,
                isGroupConversation = isGroupConversation,
                phoneNumber = phoneNumbers.first(),
                isArchived = false,
                unreadCount = unreadCount,
            )
            conversations.add(conversation)
            diagnostics?.threadResolution(id, "resolved")
        }
    } catch (error: SecurityException) {
        diagnostics?.log("thread_query", "status=failed kind=SecurityException strict=$strict")
        if (strict) throw error
        return ArrayList(conversationsDB.getAllRegular())
    } catch (sqliteException: SQLiteException) {
        diagnostics?.log("thread_query", "status=failed kind=${sqliteException.javaClass.simpleName} strict=$strict")
        if (strict) throw sqliteException
        return ArrayList(conversationsDB.getAllRegular())
    } catch (e: Exception) {
        diagnostics?.log("thread_query", "status=failed kind=${e.javaClass.simpleName} strict=$strict")
        if (e is java.util.concurrent.CancellationException || strict) throw e
        return ArrayList(conversationsDB.getAllRegular())
    }

    conversations.sortByDescending { it.date }
    diagnostics?.log("thread_query_complete", "traversed=$diagnosticTraversed returned=${conversations.size}")
    return conversations
}

private fun Context.queryCursorUnsafe(
    uri: Uri,
    projection: Array<String>,
    selection: String? = null,
    selectionArgs: Array<String>? = null,
    sortOrder: String? = null,
    onCursor: ((Cursor?) -> Unit)? = null,
    callback: (cursor: Cursor) -> Unit,
) {
    val cursor = contentResolver.query(uri, projection, selection, selectionArgs, sortOrder)
    cursor?.use {
        onCursor?.invoke(cursor)
        if (cursor.moveToFirst()) {
            do {
                callback(cursor)
            } while (cursor.moveToNext())
        }
    }
    if (cursor == null) onCursor?.invoke(null)
}

fun Context.getConversationIds(): List<Long> {
    val uri = "${Threads.CONTENT_URI}?simple=true".toUri()
    val projection = arrayOf(Threads._ID)
    val selection = "${Threads.MESSAGE_COUNT} > 0"
    val sortOrder = "${Threads.DATE} ASC"
    val conversationIds = mutableListOf<Long>()
    queryCursor(uri, projection, selection, null, sortOrder, true) { cursor ->
        val id = cursor.getLongValue(Threads._ID)
        conversationIds.add(id)
    }
    return conversationIds
}

// based on https://stackoverflow.com/a/6446831/1967672
@SuppressLint("NewApi")
fun Context.getMmsAttachment(id: Long): MessageAttachment {
    val uri = if (isQPlus()) {
        Mms.Part.CONTENT_URI
    } else {
        "content://mms/part".toUri()
    }

    val projection = arrayOf(
        Mms._ID,
        Mms.Part.CONTENT_TYPE,
        Mms.Part.TEXT,
        "name",
        "fn"
    )
    val selection = "${Mms.Part.MSG_ID} = ?"
    val selectionArgs = arrayOf(id.toString())
    val messageAttachment = MessageAttachment(id, "", arrayListOf())

    var attachmentNames: List<String>? = null
    var attachmentCount = 0
    queryCursor(uri, projection, selection, selectionArgs, showErrors = true) { cursor ->
        val partId = cursor.getLongValue(Mms._ID)
        val mimetype = cursor.getStringValue(Mms.Part.CONTENT_TYPE)
        if (mimetype == "text/plain") {
            messageAttachment.text = cursor
                .getStringValue(Mms.Part.TEXT)
                ?.take(MAX_MESSAGE_LENGTH)
                .orEmpty()
        } else if (mimetype.startsWith("image/") || mimetype.startsWith("video/")) {
            val fileUri = Uri.withAppendedPath(uri, partId.toString())
            val partName = cursor.getStringValue("name") ?: cursor.getStringValue("fn") ?: ""
            val currentNames = attachmentNames
            val attachmentName = currentNames?.getOrNull(attachmentCount) ?: partName
            messageAttachment.attachments.add(
                Attachment(
                    id = partId,
                    messageId = id,
                    uriString = fileUri.toString(),
                    mimetype = mimetype,
                    width = 0,
                    height = 0,
                    filename = attachmentName
                )
            )
            if (currentNames != null && attachmentCount < currentNames.size) {
                attachmentCount++
            }
        } else if (mimetype != "application/smil") {
            val partName = cursor.getStringValue("name") ?: cursor.getStringValue("fn") ?: ""
            val currentNames = attachmentNames
            val attachmentName = currentNames?.getOrNull(attachmentCount) ?: partName
            val attachment = Attachment(
                id = partId,
                messageId = id,
                uriString = Uri.withAppendedPath(uri, partId.toString()).toString(),
                mimetype = mimetype,
                width = 0,
                height = 0,
                filename = attachmentName
            )
            messageAttachment.attachments.add(attachment)
            if (currentNames != null && attachmentCount < currentNames.size) {
                attachmentCount++
            }
        } else {
            val text = cursor.getStringValue(Mms.Part.TEXT)
            // Malformed SMIL is handled internally by parseAttachmentNames and returns empty list
            attachmentNames = parseAttachmentNames(text, mmsId = id)
        }
    }

    return messageAttachment
}

fun Context.getLatestMMS(): Message? {
    val sortOrder = "${Mms.DATE} DESC LIMIT 1"
    return getMMS(sortOrder = sortOrder).firstOrNull()
}

fun Context.getMMS(messageUri: Uri): Message? {
    return getMMS(uri = messageUri).firstOrNull()
}

fun Context.getThreadSnippet(threadId: Long): String {
    val sortOrder = "${Mms.DATE} DESC LIMIT 1"
    val latestMms = getMMS(threadId, sortOrder).firstOrNull()
    var snippet = latestMms?.body?.ifBlank { null } ?: if (latestMms?.attachment?.attachments?.isNotEmpty() == true) "[图片]" else (latestMms?.attachment?.text ?: "")

    val uri = Sms.CONTENT_URI
    val projection = arrayOf(
        Sms.BODY
    )

    val selection = "${Sms.THREAD_ID} = ? AND ${Sms.DATE} > ?"
    val selectionArgs = arrayOf(
        threadId.toString(),
        ((latestMms?.date?.toLong() ?: 0L) * 1000L).toString()
    )
    try {
        contentResolver.query(uri, projection, selection, selectionArgs, sortOrder)?.use { cursor ->
            if (cursor.moveToFirst()) {
                snippet = cursor.getStringValue(Sms.BODY)
            }
        }
    } catch (_: Exception) {
    }
    return snippet
}

fun Context.getMessageRecipientAddress(messageId: Long): String {
    val uri = Sms.CONTENT_URI
    val projection = arrayOf(
        Sms.ADDRESS
    )

    val selection = "${Sms._ID} = ?"
    val selectionArgs = arrayOf(messageId.toString())

    try {
        contentResolver.query(uri, projection, selection, selectionArgs, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                return cursor.getStringValue(Sms.ADDRESS)
            }
        }
    } catch (_: Exception) {
    }

    return ""
}

fun Context.getThreadParticipants(
    threadId: Long,
    contactsMap: HashMap<Int, SimpleContact>?,
): ArrayList<SimpleContact> {
    val recipients = getThreadRecipients(threadId)
    val phoneNumbers = recipients.map { it.number }
    MessagingCache.participantsCache.get(threadId, phoneNumbers)?.let {
        return it
    }

    val participants = ArrayList<SimpleContact>()
    recipients.forEach { recipient ->
        val number = recipient.number
        val contactId = recipient.contactId
        val cachedContact = contactId?.let { contactsMap?.get(it) }
        val threadPhoneNumber = cachedContact
            ?.phoneNumbers
            ?.firstOrNull { it.normalizedNumber == number }
        if (cachedContact != null && threadPhoneNumber != null) {
            participants.add(
                cachedContact.copy(
                    phoneNumbers = arrayListOf(threadPhoneNumber.copy()),
                    birthdays = ArrayList(cachedContact.birthdays),
                    anniversaries = ArrayList(cachedContact.anniversaries)
                )
            )
            return@forEach
        }

        val namePhoto = getNameAndPhotoFromPhoneNumber(number)
        val name = namePhoto.name
        val photoUri = namePhoto.photoUri ?: ""
        val phoneNumber = PhoneNumber(number, 0, "", number)
        val contact = SimpleContact(
            rawId = contactId ?: 0,
            contactId = contactId ?: 0,
            name = name,
            photoUri = photoUri,
            phoneNumbers = arrayListOf(phoneNumber),
            birthdays = ArrayList(),
            anniversaries = ArrayList()
        )
        participants.add(contact)
    }

    MessagingCache.participantsCache.put(threadId, phoneNumbers, participants)
    return participants
}

private fun Context.getThreadRecipients(threadId: Long): List<ThreadRecipient> {
    var recipientIds = emptyList<String>()
    queryCursor(
        uri = "${MmsSms.CONTENT_CONVERSATIONS_URI}?simple=true".toUri(),
        projection = arrayOf(ThreadsColumns.RECIPIENT_IDS),
        selection = "${Mms._ID} = ?",
        selectionArgs = arrayOf(threadId.toString()),
        showErrors = true
    ) { cursor ->
        recipientIds = parseThreadRecipientIds(cursor.getStringValue(ThreadsColumns.RECIPIENT_IDS))
    }

    return resolveThreadRecipients(
        recipientIds,
        lookup = { getPhoneNumberFromAddressId(it) },
        fallback = { getPhoneNumbersFromSmsTable(threadId) }
    )
}

/**
 * Fallback for OEM builds where Threads.RECIPIENT_IDS is empty for short codes.
 * Reads the ADDRESS column directly from the SMS table for the given thread.
 */
fun Context.getPhoneNumbersFromSmsTable(threadId: Long): ArrayList<String> {
    val numbers = ArrayList<String>()
    try {
        val uri = Sms.CONTENT_URI
        val projection = arrayOf(Sms.ADDRESS)
        val selection = "${Sms.THREAD_ID} = ?"
        val selectionArgs = arrayOf(threadId.toString())
        val sortOrder = "${Sms.DATE} DESC LIMIT 1"
        queryCursor(uri, projection, selection, selectionArgs, sortOrder, showErrors = true) { cursor ->
            val address = cursor.getStringValue(Sms.ADDRESS)
            if (!address.isNullOrBlank()) {
                numbers.add(address)
            }
        }
    } catch (e: Exception) {
        android.util.Log.w("Context", "Error in getMessages: ${e.message}")
    }
    return numbers
}

fun Context.getThreadContactNames(
    phoneNumbers: List<String>,
    privateContacts: ArrayList<SimpleContact>,
): ArrayList<String> {
    val names = ArrayList<String>()
    phoneNumbers.forEach { number ->
        val name = if (hasPermission(PERMISSION_READ_CONTACTS)) {
            runCatching {
                SimpleContactsHelper(this).getNameFromPhoneNumber(number)
            }.getOrDefault(number)
        } else {
            number
        }
        if (name != number) {
            names.add(name)
        } else {
            val privateContact = privateContacts.firstOrNull { it.doesHavePhoneNumber(number) }
            if (privateContact != null) {
                names.add(privateContact.name)
            } else {
                val yellow = YellowPageHelper.lookup(this, number)
                names.add(yellow?.brand ?: PhoneNumberDisplayHelper.formatDisplayNumber(number))
            }
        }
    }
    return names
}

private fun Context.getPhoneNumberFromAddressId(canonicalAddressId: String): String {
    val uri = Uri.withAppendedPath(MmsSms.CONTENT_URI, "canonical-addresses")
    val projection = arrayOf(
        Mms.Addr.ADDRESS
    )

    val selection = "${Mms._ID} = ?"
    val selectionArgs = arrayOf(canonicalAddressId)
    try {
        contentResolver.query(uri, projection, selection, selectionArgs, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                return cursor.getStringValue(Mms.Addr.ADDRESS)
            }
        }
    } catch (_: NumberFormatException) {
        // Some providers still narrow their keys internally. Treat this lookup as
        // unresolved so the caller can use the real SMS address or cached thread.
    } catch (e: Exception) {
        showErrorToast(e)
    }
    return ""
}

fun Context.getSuggestedContacts(
    privateContacts: ArrayList<SimpleContact>,
): ArrayList<SimpleContact> {
    val contacts = ArrayList<SimpleContact>()
    val uri = Sms.CONTENT_URI
    val projection = arrayOf(
        Sms.ADDRESS
    )

    val sortOrder = "${Sms.DATE} DESC LIMIT 50"
    val blockedNumbers = getBlockedNumbers()

    queryCursor(uri, projection, null, null, sortOrder, showErrors = true) { cursor ->
        val senderNumber = cursor.getStringValue(Sms.ADDRESS) ?: return@queryCursor
        val namePhoto = getNameAndPhotoFromPhoneNumber(senderNumber)
        var senderName = namePhoto.name
        var photoUri = namePhoto.photoUri ?: ""
        if (isNumberBlocked(senderNumber, blockedNumbers)) {
            return@queryCursor
        } else if (namePhoto.name == senderNumber) {
            if (privateContacts.isNotEmpty()) {
                val privateContact = privateContacts.firstOrNull {
                    it.phoneNumbers.first().normalizedNumber == senderNumber
                }
                if (privateContact != null) {
                    senderName = privateContact.name
                    photoUri = privateContact.photoUri
                } else {
                    return@queryCursor
                }
            } else {
                return@queryCursor
            }
        }

        val phoneNumber = PhoneNumber(senderNumber, 0, "", senderNumber)
        val contact = SimpleContact(
            rawId = 0,
            contactId = 0,
            name = senderName,
            photoUri = photoUri,
            phoneNumbers = arrayListOf(phoneNumber),
            birthdays = ArrayList(),
            anniversaries = ArrayList()
        )
        if (!contacts.map { it.phoneNumbers.first().normalizedNumber.trimToComparableNumber() }
                .contains(senderNumber.trimToComparableNumber())) {
            contacts.add(contact)
        }
    }

    return contacts
}

fun Context.getNameAndPhotoFromPhoneNumber(number: String): NamePhoto {
    MessagingCache.namePhoto.get(number)?.let { return it }

    if (YellowPageHelper.isCommercialOrSpecialAddress(number)) {
        val yellow = YellowPageHelper.lookup(this, number)
        val name = yellow?.brand ?: PhoneNumberDisplayHelper.formatDisplayNumber(number)
        val result = NamePhoto(name, yellow?.logoUrl)
        MessagingCache.namePhoto.put(number, result)
        return result
    }

    var photoUri: String? = null
    var contactName: String? = null
    if (hasPermission(PERMISSION_READ_CONTACTS)) {
        val uri = Uri.withAppendedPath(PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number))
        val projection = arrayOf(
            PhoneLookup.DISPLAY_NAME,
            PhoneLookup.PHOTO_URI
        )
        try {
            contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    contactName = cursor.getStringValue(PhoneLookup.DISPLAY_NAME)
                    photoUri = cursor.getStringValue(PhoneLookup.PHOTO_URI)
                }
            }
        } catch (_: Exception) {
        }
    }

    var resolvedName = contactName?.takeIf { it.isNotBlank() }
    if (resolvedName == null) {
        val yellow = YellowPageHelper.lookup(this, number)
        if (yellow != null) {
            resolvedName = yellow.brand
            if (photoUri == null) {
                photoUri = yellow.logoUrl
            }
        } else {
            resolvedName = PhoneNumberDisplayHelper.formatDisplayNumber(number)
        }
    }
    val result = NamePhoto(resolvedName, photoUri)
    MessagingCache.namePhoto.put(number, result)
    return result
}

fun Context.insertNewSMS(
    address: String,
    subject: String,
    body: String,
    date: Long,
    dateSent: Long = date,
    read: Int,
    threadId: Long,
    type: Int,
    subscriptionId: Int,
): Long {
    val uri = if (type == Sms.MESSAGE_TYPE_INBOX) Sms.Inbox.CONTENT_URI else Sms.CONTENT_URI
    val contentValues = ContentValues().apply {
        put(Sms.ADDRESS, address)
        put(Sms.SUBJECT, subject)
        put(Sms.BODY, body)
        put(Sms.DATE, date)
        put(Sms.DATE_SENT, dateSent)
        put(Sms.READ, read)
        put(Sms.SEEN, if (read == 0) 0 else 1)
        if (threadId > 0L) {
            put(Sms.THREAD_ID, threadId)
        }
        put(Sms.TYPE, type)
        if (subscriptionId >= 0) {
            put(Sms.SUBSCRIPTION_ID, subscriptionId)
        }
    }

    val newUri = contentResolver.insert(uri, contentValues)
        ?: error("短信 Provider 返回了空 URI")
    val insertedId = newUri.lastPathSegment?.toLongOrNull()
        ?: error("短信 Provider 返回了无效 URI：$newUri")
    check(insertedId > 0L) { "短信 Provider 返回了无效 ID：$insertedId" }
    return insertedId
}

fun Context.getSmsThreadId(messageId: Long): Long {
    if (messageId <= 0L) return 0L
    var result = 0L
    val uri = Uri.withAppendedPath(Sms.CONTENT_URI, messageId.toString())
    queryCursor(uri, arrayOf(Sms.THREAD_ID), null, null, null, false) { cursor ->
        result = cursor.getLongValue(Sms.THREAD_ID)
    }
    return result
}

fun Context.deleteConversation(threadId: Long, failOnError: Boolean = false) {
    var uri = Sms.CONTENT_URI
    val selection = "${Sms.THREAD_ID} = ?"
    val selectionArgs = arrayOf(threadId.toString())
    try {
        contentResolver.delete(uri, selection, selectionArgs)
    } catch (e: Exception) {
        if (failOnError) throw e
        showErrorToast(e)
    }

    uri = Mms.CONTENT_URI
    try {
        contentResolver.delete(uri, selection, selectionArgs)
    } catch (e: Exception) {
        if (failOnError) throw e
        android.util.Log.w("Context", "Error in getMessages: ${e.message}")
    }

    conversationsDB.deleteThreadId(threadId)
    messagesDB.deleteThreadMessages(threadId)
    MessagingCache.participantsCache.remove(threadId)

    if (config.customNotifications.contains(threadId.toString())) {
        config.removeCustomNotificationsByThreadId(threadId)
        notificationManager.deleteNotificationChannel(threadId.toString())
    }
    if(shortcutHelper.getShortcut(threadId) != null) {
        shortcutHelper.removeShortcutForThread(threadId)
    }
}

fun Context.moveConversationToRecycleBin(threadId: Long) {
    messagesDB.getNonRecycledThreadMessages(threadId).forEach { message ->
        if (message.isScheduled) {
            cancelScheduleSendPendingIntent(message.id)
            deleteScheduledMessage(message.id, message.isMMS)
        } else {
            moveMessageToRecycleBin(message.id, message.isMMS)
        }
    }
}

fun Context.checkAndDeleteOldRecycleBinMessages(callback: (() -> Unit)? = null) {
    if (
        config.useRecycleBin
        && config.lastRecycleBinCheck < System.currentTimeMillis() - DAY_SECONDS * 1000
    ) {
        config.lastRecycleBinCheck = System.currentTimeMillis()
        ensureBackgroundThread {
            try {
                messagesDB.getOldRecycleBinMessages(
                    timestamp = System.currentTimeMillis() - MONTH_SECONDS * 1000L
                ).forEach { message ->
                    deleteMessage(message.id, message.isMMS)
                }
                callback?.invoke()
            } catch (_: Exception) {
            }
        }
    }
}

fun Context.emptyMessagesRecycleBin() {
    val messages = messagesDB.getAllRecycleBinMessages()
    for (message in messages) {
        deleteMessage(message.id, message.isMMS)
    }
}

fun Context.emptyMessagesRecycleBinForConversation(threadId: Long) {
    val messages = messagesDB.getThreadMessagesFromRecycleBin(threadId)
    for (message in messages) {
        deleteMessage(message.id, message.isMMS)
    }
    if (messagesDB.getNonRecycledThreadMessages(threadId).isEmpty()) {
        conversationsDB.deleteThreadId(threadId)
        MessagingCache.participantsCache.remove(threadId)
    }
}

fun Context.restoreAllMessagesFromRecycleBinForConversation(threadId: Long) {
    messagesDB.deleteThreadMessagesFromRecycleBin(threadId)
}

@JvmOverloads
fun Context.moveMessageToRecycleBin(id: Long, isMMS: Boolean = false) {
    try {
        messagesDB.insertRecycleBinEntry(RecycleBinMessage(id, System.currentTimeMillis(), isMMS))
    } catch (e: Exception) {
        showErrorToast(e)
    }
}

@JvmOverloads
fun Context.restoreMessageFromRecycleBin(id: Long, isMMS: Boolean = false) {
    try {
        messagesDB.deleteFromRecycleBinByKey(id, isMMS)
    } catch (e: Exception) {
        showErrorToast(e)
    }
}

fun Context.deleteMessage(id: Long, isMMS: Boolean) {
    val uri = if (isMMS) Mms.CONTENT_URI else Sms.CONTENT_URI
    val selection = "${Sms._ID} = ?"
    val selectionArgs = arrayOf(id.toString())
    try {
        contentResolver.delete(uri, selection, selectionArgs)
        messagesDB.deleteByKey(id, isMMS)
    } catch (e: Exception) {
        showErrorToast(e)
    }
}

@JvmOverloads
fun Context.deleteScheduledMessage(messageId: Long, isMMS: Boolean? = null) {
    try {
        if (isMMS != null) {
            messagesDB.deleteByKey(messageId, isMMS)
        } else {
            messagesDB.delete(messageId)
        }
    } catch (e: Exception) {
        showErrorToast(e)
    }
}

fun Context.markMessageRead(id: Long, isMMS: Boolean) {
    val uri = if (isMMS) Mms.CONTENT_URI else Sms.CONTENT_URI
    val contentValues = ContentValues().apply {
        put(Sms.READ, 1)
        put(Sms.SEEN, 1)
    }
    val selection = "${Sms._ID} = ?"
    val selectionArgs = arrayOf(id.toString())
    contentResolver.update(uri, contentValues, selection, selectionArgs)
    messagesDB.markReadByKey(id, isMMS)
}

fun Context.markThreadMessagesRead(threadId: Long) {
    val id = threadId.toString()

    val smsValues = ContentValues().apply {
        put(Sms.READ, 1)
        put(Sms.SEEN, 1)
    }
    val smsSelection = "${Sms.THREAD_ID} = ? AND (${Sms.READ} = 0 OR ${Sms.SEEN} = 0)"
    val smsArgs = arrayOf(id)
    runCatching { contentResolver.update(Sms.CONTENT_URI, smsValues, smsSelection, smsArgs) }
    runCatching {
        val threadUri = Uri.parse("${Threads.CONTENT_URI}/$threadId")
        contentResolver.update(threadUri, smsValues, null, null)
    }

    val mmsValues = ContentValues().apply {
        put(Mms.READ, 1)
        put(Mms.SEEN, 1)
    }
    val mmsSelection = "${Mms.THREAD_ID} = ? AND (${Mms.READ} = 0 OR ${Mms.SEEN} = 0)"
    val mmsArgs = arrayOf(id)
    runCatching { contentResolver.update(Mms.CONTENT_URI, mmsValues, mmsSelection, mmsArgs) }

    messagesDB.markThreadRead(threadId)
    conversationsDB.markRead(threadId)
    // Publish only after both provider and local writes have completed.
    org.fossify.messages.helpers.refreshConversations()
}

fun Context.markThreadMessagesUnread(threadId: Long) {
    runCatching {
        val contentValues = ContentValues().apply {
            put(Sms.READ, 0)
            put(Sms.SEEN, 0)
        }
        val latestSmsId = contentResolver.query(
            Sms.CONTENT_URI,
            arrayOf(Sms._ID),
            "${Sms.THREAD_ID} = ? AND ${Sms.TYPE} = ?",
            arrayOf(threadId.toString(), Sms.MESSAGE_TYPE_INBOX.toString()),
            "${Sms.DATE} DESC, ${Sms._ID} DESC",
        )?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getLong(0) else 0L
        } ?: 0L
        if (latestSmsId > 0L) {
            contentResolver.update(
                Sms.CONTENT_URI,
                contentValues,
                "${Sms._ID} = ?",
                arrayOf(latestSmsId.toString()),
            )
        } else {
            val latestMmsId = contentResolver.query(
                Mms.CONTENT_URI,
                arrayOf(Mms._ID),
                "${Mms.THREAD_ID} = ? AND ${Mms.MESSAGE_BOX} = ?",
                arrayOf(threadId.toString(), Mms.MESSAGE_BOX_INBOX.toString()),
                "${Mms.DATE} DESC, ${Mms._ID} DESC",
            )?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getLong(0) else 0L
            } ?: 0L
            if (latestMmsId > 0L) {
                contentResolver.update(
                    Mms.CONTENT_URI,
                    contentValues,
                    "${Mms._ID} = ?",
                    arrayOf(latestMmsId.toString()),
                )
            }
        }
    }
    messagesDB.markLatestThreadMessageUnread(threadId)
    conversationsDB.markUnread(threadId)
} 

@SuppressLint("NewApi")
fun Context.getThreadId(address: String): Long {
    return try {
        Threads.getOrCreateThreadId(this, address)
    } catch (_: Exception) {
        0L
    }
}

@SuppressLint("NewApi")
fun Context.getThreadId(addresses: Set<String>): Long {
    return try {
        Threads.getOrCreateThreadId(this, addresses)
    } catch (_: Exception) {
        0L
    }
}

fun Context.showReceivedMessageNotification(
    messageId: Long,
    address: String,
    senderName: String,
    body: String,
    threadId: Long,
    bitmap: Bitmap?,
    onPublished: () -> Unit = {},
    onFailed: () -> Unit = {},
    onSuppressed: () -> Unit = {},
) {
    val posted = Handler(Looper.getMainLooper()).post {
        runCatching {
            org.fossify.messages.helpers.NotificationHelper(
                this, onPublished, onFailed, onSuppressed,
            ).showMessageNotification(
            messageId = messageId,
            address = address,
            body = body,
            threadId = threadId,
            bitmap = bitmap,
            sender = senderName,
        )
        }
            .onFailure {
                onFailed()
                android.util.Log.w(
                    "IncomingSmsUi",
                    "notification unavailable: ${it.javaClass.simpleName}",
                )
            }
    }
    if (!posted) onFailed()
}

fun Context.getNameFromAddress(address: String, privateCursor: Cursor?): String {
    var sender = getNameAndPhotoFromPhoneNumber(address).name
    if (address == sender) {
        val privateContacts = MyContactsContentProvider.getSimpleContacts(this, privateCursor)
        sender = privateContacts.firstOrNull { it.doesHavePhoneNumber(address) }?.name ?: address
    }
    return sender
}

fun Context.getContactFromAddress(address: String, callback: ((contact: SimpleContact?) -> Unit)) {
    val privateCursor = getMyContactsCursor(false, true)
    SimpleContactsHelper(this).getAvailableContacts(false) {
        val contact = it.firstOrNull { it.doesHavePhoneNumber(address) }
        if (contact == null) {
            val privateContacts = MyContactsContentProvider.getSimpleContacts(this, privateCursor)
            val privateContact = privateContacts.firstOrNull { it.doesHavePhoneNumber(address) }
            callback(privateContact)
        } else {
            callback(contact)
        }
    }
}

fun Context.getNotificationBitmap(photoUri: String): Bitmap? {
    val size = resources.getDimension(R.dimen.notification_large_icon_size).toInt()
    if (photoUri.isEmpty()) {
        return null
    }

    val options = RequestOptions()
        .diskCacheStrategy(DiskCacheStrategy.ALL)
        .centerCrop()

    return try {
        Glide.with(this)
            .asBitmap()
            .load(photoUri)
            .apply(options)
            .apply(RequestOptions.circleCropTransform())
            .into(size, size)
            .get()
    } catch (_: Exception) {
        null
    }
}

fun Context.removeDiacriticsIfNeeded(text: String): String {
    return if (config.useSimpleCharacters) text.normalizeString() else text
}

fun Context.getSmsDraft(threadId: Long): String {
    val draft = try {
        draftsDB.getDraftById(threadId)
    } catch (_: Exception) {
        null
    }

    return draft?.body.orEmpty()
}

fun Context.getAllDrafts(): HashMap<Long, String> {
    val drafts = HashMap<Long, String>()
    try {
        draftsDB.getAll().forEach {
            drafts[it.threadId] = it.body
        }
    } catch (e: Exception) {
        android.util.Log.w("Context", "Error in getMessages: ${e.message}")
    }

    return drafts
}

fun Context.saveSmsDraft(body: String, threadId: Long) {
    val draft = Draft(
        threadId = threadId,
        body = body,
        date = System.currentTimeMillis()
    )

    try {
        draftsDB.insertOrUpdate(draft)
    } catch (e: Exception) {
        showErrorToast(e)
    }
}

fun Context.deleteSmsDraft(threadId: Long) {
    try {
        draftsDB.delete(threadId)
    } catch (e: Exception) {
        e.printStackTrace()
        showErrorToast(e)
    }
}

fun Context.updateLastConversationMessage(threadId: Long) {
    updateLastConversationMessage(setOf(threadId))
}

fun Context.updateLastConversationMessage(threadIds: Iterable<Long>) {
    // update the date and the snippet of the threads, by triggering the
    // following Android code (which runs even if no messages are deleted):
    // https://android.googlesource.com/platform/packages/providers/TelephonyProvider/+/android14-release/src/com/android/providers/telephony/MmsSmsProvider.java#1409
    val uri = Threads.CONTENT_URI
    val selection =
        "1 = 0" // always-false condition, because we don't actually want to delete any messages
    try {
        contentResolver.delete(uri, selection, null)
        for (threadId in threadIds) {
            val newConversation = getConversations(threadId).firstOrNull() ?: continue
            insertOrUpdateConversation(newConversation)
        }
    } catch (_: Exception) {
    }
}

fun Context.getFileSizeFromUri(uri: Uri): Long {
    val assetFileDescriptor = try {
        contentResolver.openAssetFileDescriptor(uri, "r")
    } catch (_: FileNotFoundException) {
        null
    }

    // uses ParcelFileDescriptor#getStatSize underneath if failed
    val length = assetFileDescriptor?.use { it.length } ?: FILE_SIZE_NONE
    if (length != -1L) {
        return length
    }

    // if "content://" uri scheme, try contentResolver table
    if (uri.scheme.equals(ContentResolver.SCHEME_CONTENT)) {
        return contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)
            ?.use { cursor ->
                val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (sizeIndex == -1) {
                    return@use FILE_SIZE_NONE
                }
                if (cursor.moveToFirst()) {
                    try {
                        cursor.getLong(sizeIndex)
                    } catch (_: Throwable) {
                        FILE_SIZE_NONE
                    }
                } else {
                    FILE_SIZE_NONE
                }
            } ?: FILE_SIZE_NONE
    } else {
        return FILE_SIZE_NONE
    }
}

// fix a glitch at enabling Release version minifying from 5.12.3
// reset messages in 5.14.3 again, as PhoneNumber is no longer minified
// reset messages in 5.19.1 again, as SimpleContact is no longer minified
fun Context.clearAllMessagesIfNeeded(callback: () -> Unit) {
    if (!config.wasDbCleared) {
        ensureBackgroundThread {
            messagesDB.deleteAll()
            config.wasDbCleared = true
            Handler(Looper.getMainLooper()).post(callback)
        }
    } else {
        callback()
    }
}

fun Context.subscriptionManagerCompat(): SubscriptionManager {
    return getSystemService(SubscriptionManager::class.java)
}

fun Context.insertOrUpdateConversation(
    conversation: Conversation,
    cachedConv: Conversation? = conversationsDB.getConversationWithThreadId(conversation.threadId),
) {
    var updatedConv = conversation
    if (cachedConv != null) {
        if (cachedConv.isArchived != updatedConv.isArchived) {
            updatedConv = updatedConv.copy(isArchived = cachedConv.isArchived)
        }
        if (cachedConv.usesCustomTitle) {
            updatedConv = updatedConv.copy(
                title = cachedConv.title,
                usesCustomTitle = true
            )
        }
    }
    conversationsDB.insertOrUpdate(updatedConv)
}

fun Context.createConversationFromMessage(message: Message): Conversation {
    val participantNumbers = message.participants
        .flatMap { contact -> contact.phoneNumbers.map { it.normalizedNumber.ifBlank { it.value } } }
        .filter { it.isNotBlank() }
        .distinct()
    val address = message.senderPhoneNumber.ifBlank { participantNumbers.firstOrNull().orEmpty() }
    val participantNames = message.participants.mapNotNull { contact ->
        contact.name.takeIf { it.isNotBlank() }
    }.distinct()
    val fallbackName = getNameAndPhotoFromPhoneNumber(address).name.ifBlank { address }
    val title = participantNames.joinToString(", ").ifBlank { fallbackName }
    return Conversation(
        threadId = message.threadId,
        snippet = message.body,
        date = message.date,
        read = message.read,
        title = title,
        photoUri = message.senderPhotoUri,
        isGroupConversation = participantNumbers.size > 1,
        phoneNumber = address,
        unreadCount = if (message.isReceivedMessage() && !message.read) 1 else 0
    )
}

fun Context.syncThreadToLocal(
    threadId: Long,
    address: String? = null,
    loadAll: Boolean = false,
    refreshConversation: Boolean = true,
    traceId: String? = null,
    requiredSmsIds: Set<Long> = emptySet(),
    requireProvider: Boolean = false,
): List<Message> {
    if (threadId == 0L) return emptyList()
    val revision = org.fossify.messages.helpers.ConversationRefreshRevision.current()
    val limit = if (loadAll) Int.MAX_VALUE else MESSAGES_LIMIT
    val providerMessages = getMessages(
        threadId = threadId,
        address = address,
        includeScheduledMessages = false,
        limit = limit,
        strict = requireProvider,
        traceId = traceId
    )
    loadRequiredRecoverySms(threadId, requiredSmsIds, providerMessages)
    getMessagesDB().runInTransaction {
        if (requireProvider) check(revision == org.fossify.messages.helpers.ConversationRefreshRevision.current()) {
            "recovery_snapshot_superseded"
        }
        if (revision == org.fossify.messages.helpers.ConversationRefreshRevision.current()) {
            reconcileNewInboxRows(providerMessages)
            providerMessages.chunked(100).forEach { batch -> messagesDB.insertMessages(*batch.toTypedArray()) }
        }
    }

    val localMessages = messagesDB.getNonRecycledThreadMessages(threadId)
    // The conversation-list refresh has already loaded and saved provider metadata.
    // Incoming-message/recovery callers keep the default and refresh their one thread.
    if (!refreshConversation) return localMessages
    val providerConversation = getConversations(threadId, strict = requireProvider).firstOrNull()
    val conversation = providerConversation ?: localMessages.filterNot { it.isScheduled }
        .maxByOrNull { it.date }
        ?.let(::createConversationFromMessage)
    if (conversation != null) {
        getMessagesDB().runInTransaction {
            if (requireProvider) check(revision == org.fossify.messages.helpers.ConversationRefreshRevision.current()) {
                "recovery_snapshot_superseded"
            }
            if (revision == org.fossify.messages.helpers.ConversationRefreshRevision.current()) {
                insertOrUpdateConversation(conversation)
            }
        }
    }
    return localMessages
}

/** Fetch only the page's older missing SMS, rather than loading an entire historical thread. */
private fun Context.loadRequiredRecoverySms(
    threadId: Long,
    requiredIds: Set<Long>,
    messages: ArrayList<Message>,
) {
    if (requiredIds.isEmpty()) return
    val missingIds = requiredIds - messages.filterNot { it.isMMS }.map { it.id }.toSet()
    if (missingIds.isNotEmpty()) {
        missingIds.chunked(400).forEach { chunk ->
            val selection = "${Sms.THREAD_ID}=? AND ${Sms._ID} IN (${chunk.joinToString { "?" }})"
            val args = (listOf(threadId.toString()) + chunk.map { it.toString() }).toTypedArray()
            val cursor = contentResolver.query(Sms.CONTENT_URI, null, selection, args, null)
                ?: error("sms_provider_cursor_unavailable")
            cursor.use { while (it.moveToNext()) parseSmsFromCursor(it, messages) }
        }
    }
    val loadedSmsIds = messages.asSequence().filterNot { it.isMMS }.map { it.id }.toHashSet()
    check(loadedSmsIds.containsAll(requiredIds)) {
        "recovery_messages_not_loaded"
    }
}

fun Context.renameConversation(conversation: Conversation, newTitle: String): Conversation {
    val updatedConv = conversation.copy(title = newTitle, usesCustomTitle = true)
    try {
        conversationsDB.insertOrUpdate(updatedConv)
        ensureBackgroundThread {
            shortcutHelper.createOrUpdateShortcut(updatedConv)
        }
    } catch (e: Exception) {
        android.util.Log.w("Context", "Error in getMessages: ${e.message}")
    }
    return updatedConv
}

fun Context.createTemporaryThread(
    message: Message,
    threadId: Long = generateRandomId(),
    cachedConv: Conversation?,
) {
    val addresses = message.participants.getAddresses()
    val photoUri = if (addresses.size == 1 && hasPermission(PERMISSION_READ_CONTACTS)) {
        runCatching {
            SimpleContactsHelper(this).getPhotoUriFromPhoneNumber(addresses.first())
        }.getOrDefault("")
    } else {
        ""
    }

    val title = if (cachedConv != null && cachedConv.usesCustomTitle) {
        cachedConv.title
    } else {
        message.participants.getThreadTitle()
    }

    val conversation = Conversation(
        threadId = threadId,
        snippet = message.body,
        date = message.date,
        read = true,
        title = title,
        photoUri = photoUri,
        isGroupConversation = addresses.size > 1,
        phoneNumber = addresses.first(),
        isScheduled = true,
        usesCustomTitle = cachedConv?.usesCustomTitle == true,
        isArchived = false,
        unreadCount = 0,
    )
    try {
        conversationsDB.insertOrUpdate(conversation)
    } catch (e: Exception) {
        android.util.Log.w("Context", "Error in getMessages: ${e.message}")
    }
}

fun Context.updateScheduledMessagesThreadId(messages: List<Message>, newThreadId: Long) {
    val scheduledMessages = messages.map { it.copy(threadId = newThreadId) }.toTypedArray()
    messagesDB.insertMessages(*scheduledMessages)
}

fun Context.clearExpiredScheduledMessages(threadId: Long, messagesToDelete: List<Message>? = null) {
    val messages = messagesToDelete ?: messagesDB.getScheduledThreadMessages(threadId)
    val cutoff = System.currentTimeMillis() - 1.minutes.inWholeMilliseconds

    try {
        // Never silently delete overdue scheduled messages delayed by Doze or device power-off;
        // re-schedule/trigger them immediately so ScheduledMessageReceiver dispatches them.
        messages.filter { it.isScheduled && it.millis() < cutoff }.forEach { msg ->
            runCatching { scheduleMessage(msg) }
        }
        if (messages.none { it.isScheduled }) {
            // delete empty temporary thread once no scheduled messages remain
            val conversation = conversationsDB.getConversationWithThreadId(threadId)
            if (conversation != null && conversation.isScheduled && messagesDB.getNonRecycledThreadMessages(threadId).isEmpty()) {
                conversationsDB.deleteThreadId(threadId)
            }
        }
    } catch (e: Exception) {
        e.printStackTrace()
        return
    }
}

fun Context.rescheduleAllScheduledMessages() {
    val scheduledMessages = try {
        messagesDB.getAllScheduledMessages()
    } catch (_: Exception) {
        return
    }

    scheduledMessages.forEach { message ->
        runCatching { scheduleMessage(message) }
    }
}

fun Context.getDefaultKeyboardHeight(): Int {
    return resources.getDimensionPixelSize(R.dimen.default_keyboard_height)
}

fun Context.copyToUri(src: Uri, dst: Uri) {
    contentResolver.openInputStream(src)?.use { input ->
        contentResolver.openOutputStream(dst, "rwt")?.use { out ->
            input.copyTo(out)
        }
    }
}

fun Context.clearPendingSmsNotification(event: String) {
    getSystemService(android.app.NotificationManager::class.java)?.cancel(event.hashCode())
}
