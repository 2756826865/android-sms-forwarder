package org.fossify.messages.forwarding

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.provider.Telephony.Mms
import android.provider.Telephony.Sms
import android.util.Log
import org.fossify.commons.extensions.notificationManager
import org.fossify.messages.extensions.conversationsDB
import org.fossify.messages.extensions.getMessagesDB
import org.fossify.messages.extensions.messagesDB
import org.fossify.messages.helpers.refreshConversations
import org.fossify.messages.helpers.refreshMessages
import org.fossify.messages.services.IncomingSmsService
import org.json.JSONArray
import org.json.JSONObject

/**
 * Enqueuing may race a fast worker. Only publish the immutable plan after the complete fan-out;
 * both sealing and completion recheck it. Missing, pruned or interrupted plans leave SMS unread.
 * The short-lived plan contains no plaintext message or phone number.
 */
class SmsReadBatch private constructor(
    private val app: Context,
    private val id: Long,
    private val date: Long,
    private val threadId: Long,
    private val fingerprint: String,
) {
    internal val targets = SmsReadTargets()

    internal fun seal() {
        if (!targets.usable) return
        safely {
            val groups = JSONArray()
            targets.clauses.forEach { groups.put(JSONArray(it)) }
            val plan = JSONObject()
                .put("thread", threadId)
                .put("fingerprint", fingerprint)
                .put("groups", groups)
                .put("direct", JSONArray(targets.direct))
            val db = ForwardingHistoryDatabase.get(app).writableDatabase
            // Metadata shares history's backup exclusion. Never replace an earlier receipt plan.
            db.execSQL("INSERT OR IGNORE INTO history_metadata(key,value) VALUES(?,?)",
                arrayOf(key(id, date), plan.toString()))
            db.delete("history_metadata", "key>=? AND key<?",
                arrayOf(PREFIX, key(0, (System.currentTimeMillis() - RETENTION_MS).coerceAtLeast(0L))))
            complete(app, id, date)
        }
    }

    companion object {
        private const val PREFIX = "sms_read_v1:"
        private const val RETENTION_MS = 7 * 24 * 60 * 60 * 1000L
        private fun key(id: Long, date: Long) = PREFIX + date.toString().padStart(19, '0') + ":" + id

        internal fun begin(
            context: Context, owner: String, sender: String, body: String, receivedAt: Long, threadId: Long,
        ): SmsReadBatch? {
            val id = SmsReadTargets.providerId(owner, IncomingSmsService.SYNTHETIC_MESSAGE_BASE) ?: return null
            if (receivedAt <= 0 || threadId <= 0L || sender.isBlank() || body.isBlank()) return null
            if (!MultiForwardConfig(context).markAsReadAfterForward) return null
            return SmsReadBatch(context.applicationContext, id, receivedAt, threadId,
                SmsReadTargets.fingerprint(sender, body))
        }

        internal fun afterSuccess(context: Context, record: ForwardingHistoryRecord?) {
            if (record == null || record.isTest) return
            val id = SmsReadTargets.providerId(record.workId, IncomingSmsService.SYNTHETIC_MESSAGE_BASE) ?: return
            safely { complete(context.applicationContext, id, record.receivedAt) }
        }

        private inline fun safely(action: () -> Unit) {
            try {
                action()
            } catch (error: Exception) {
                // A failed read receipt must never turn a successful delivery into a retry.
                Log.w("SmsReadBatch", "Unable to confirm exact read receipt: ${error.javaClass.simpleName}")
            }
        }

        private fun JSONArray.strings() = List(length()) { getString(it) }

        private fun complete(app: Context, id: Long, date: Long) {
            if (!MultiForwardConfig(app).markAsReadAfterForward) return
            val db = ForwardingHistoryDatabase.get(app).writableDatabase
            val key = key(id, date)
            val raw = db.rawQuery("SELECT value FROM history_metadata WHERE key=?", arrayOf(key))
                .use { if (it.moveToFirst()) it.getString(0) else null } ?: return
            val plan = JSONObject(raw)
            val groups = plan.getJSONArray("groups")
            val targets = SmsReadTargets()
            repeat(groups.length()) { targets.clauses += groups.getJSONArray(it).strings() }
            targets.direct.addAll(plan.getJSONArray("direct").strings())
            // One indexed read per group completion check, not one cursor per sibling.
            val successes = db.rawQuery(
                "SELECT record_id,sms_phase FROM history WHERE is_test=0 AND received_at=? AND status=?",
                arrayOf(date.toString(), ForwardingHistoryStore.STATUS_SUCCESS),
            ).use { cursor ->
                buildMap<String, Boolean> {
                    while (cursor.moveToNext()) put(cursor.getString(0), cursor.getString(1) == "sent")
                }
            }
            val done = targets.complete { record, direct ->
                if (direct) successes[record] == true else record in successes
            }
            if (!done) return
            // At most one worker (or late carrier callback) can consume this exact plan.
            if (db.delete("history_metadata", "key=? AND value=?", arrayOf(key, raw)) != 1) return
            markExact(app, id, date, plan.getLong("thread"), plan.getString("fingerprint"))
        }

        private fun markExact(app: Context, id: Long, date: Long, thread: Long, fingerprint: String) {
            val uri = ContentUris.withAppendedId(Sms.CONTENT_URI, id)
            val where = "${Sms.THREAD_ID}=? AND ${Sms.DATE}=? AND ${Sms.TYPE}=?"
            val args = arrayOf(thread.toString(), date.toString(), Sms.MESSAGE_TYPE_INBOX.toString())
            val resolver = app.contentResolver
            val alreadyRead = resolver.query(uri,
                arrayOf(Sms._ID, Sms.THREAD_ID, Sms.DATE, Sms.TYPE, Sms.ADDRESS, Sms.BODY, Sms.READ),
                where, args, null,
            )?.use { c ->
                if (!c.moveToFirst() || c.getLong(0) != id || c.getLong(1) != thread || c.getLong(2) != date ||
                    c.getInt(3) != Sms.MESSAGE_TYPE_INBOX ||
                    SmsReadTargets.fingerprint(c.getString(4).orEmpty(), c.getString(5).orEmpty()) != fingerprint
                ) return
                c.getInt(6) == 1
            } ?: return
            if (!alreadyRead) {
                val values = ContentValues().apply { put(Sms.READ, 1); put(Sms.SEEN, 1) }
                if (resolver.update(uri, values, where, args) != 1) return
            }
            // A failed query is NOT evidence that the whole conversation is read.
            val unread = runCatching {
                val sms = resolver.query(Sms.CONTENT_URI, arrayOf(Sms._ID),
                    "${Sms.THREAD_ID}=? AND ${Sms.TYPE}=1 AND ${Sms.READ}=0",
                    arrayOf(thread.toString()), null)?.use { it.count } ?: return@runCatching null
                val mms = resolver.query(Mms.CONTENT_URI, arrayOf(Mms._ID),
                    "${Mms.THREAD_ID}=? AND ${Mms.MESSAGE_BOX}=1 AND ${Mms.READ}=0",
                    arrayOf(thread.toString()), null)?.use { it.count } ?: return@runCatching null
                sms + mms
            }.getOrNull()
            var cancel = false
            app.getMessagesDB().runInTransaction {
                val row = app.messagesDB.getMessageWithKey(id, false) ?: return@runInTransaction
                if (row.threadId != thread || row.isScheduled || row.isMMS || row.type != Sms.MESSAGE_TYPE_INBOX ||
                    row.date.toLong() != date / 1000L ||
                    SmsReadTargets.fingerprint(row.senderPhoneNumber, row.body) != fingerprint
                ) return@runInTransaction
                app.messagesDB.markReadByKey(id, false)
                if (unread != null) {
                    val remaining = maxOf(unread, app.messagesDB.countUnreadNonRecycledInboxMessages(thread))
                    app.conversationsDB.updateUnreadAfterForward(thread, remaining)
                    cancel = remaining == 0
                }
            }
            if (cancel) app.notificationManager.cancel(thread.hashCode())
            refreshMessages()
            refreshConversations()
        }
    }
}
