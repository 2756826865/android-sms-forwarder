@file:Suppress("MaxLineLength")
package org.fossify.messages.interfaces

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import org.fossify.messages.models.Message
import org.fossify.messages.models.RecycleBinMessage

@Dao
interface MessagesDao {
    @Query("SELECT is_mms AS isMMS, is_scheduled AS isScheduled, COUNT(*) AS count FROM messages GROUP BY is_mms, is_scheduled")
    fun getHistorySyncCounts(): List<org.fossify.messages.models.SyncMessageCount>

    @Query("SELECT m.id, m.thread_id AS threadId, m.date, m.is_mms AS isMMS, m.is_scheduled AS isScheduled, EXISTS(SELECT 1 FROM recycle_bin_messages r WHERE r.id = m.id AND r.is_mms = m.is_mms) AS recycled FROM messages m WHERE m.id IN (:ids)")
    fun getHistorySyncMetadata(ids: List<Long>): List<org.fossify.messages.models.SyncMessageMetadata>

    @Query("SELECT DISTINCT m.thread_id FROM messages m INNER JOIN recycle_bin_messages r ON r.id = m.id AND r.is_mms = m.is_mms WHERE NOT EXISTS (SELECT 1 FROM messages visible LEFT JOIN recycle_bin_messages removed ON removed.id = visible.id AND removed.is_mms = visible.is_mms WHERE visible.thread_id = m.thread_id AND removed.id IS NULL)")
    fun getFullyRecycledThreadIds(): List<Long>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insertOrUpdate(message: Message)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insertRecycleBinEntry(recycleBinMessage: RecycleBinMessage)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    fun insertOrIgnore(message: Message): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    fun insertMessagesIgnore(messages: List<Message>): List<Long>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insertMessages(vararg message: Message)

    @Query("UPDATE messages SET sender_name=:name, sender_photo_uri=:photo WHERE id=:id AND (sender_phone_number=:address OR sender_phone_number='+86'||:address OR '+86'||sender_phone_number=:address)")
    fun updateSenderDisplay(id: Long, address: String, name: String, photo: String)

    @Query("SELECT * FROM messages")
    fun getAll(): List<Message>

    /**
     * 只取 id 列的轻量判重查询，用于替代 [getAll] 的全表对象加载。
     *
     * [getAll] 会把每条短信的完整实体（body / participants / attachment）全部实例化，
     * 在数万条的大库上会直接 OOM；补偿扫描只需要 id 做判重，这里只投影 id 一列。
     */
    @Query("SELECT COUNT(*) FROM messages WHERE type = 1 AND is_mms = 0 AND is_scheduled = 0 AND date >= :startSeconds AND date < :endSeconds AND NOT EXISTS (SELECT 1 FROM recycle_bin_messages r WHERE r.id = messages.id AND r.is_mms = messages.is_mms)")
    fun getReceivedSmsCountBetween(startSeconds: Long, endSeconds: Long): Int

    @Query("SELECT id FROM messages")
    fun getAllIds(): List<Long>

    @Query("SELECT id FROM messages WHERE id IN (:ids)")
    fun getExistingIds(ids: List<Long>): List<Long>

    @Query("SELECT id FROM messages WHERE is_mms = 0 AND id IN (:ids)")
    fun getExistingSmsIds(ids: List<Long>): List<Long>

    @Query("SELECT messages.* FROM messages LEFT OUTER JOIN recycle_bin_messages ON messages.id = recycle_bin_messages.id AND messages.is_mms = recycle_bin_messages.is_mms WHERE recycle_bin_messages.id IS NOT NULL")
    fun getAllRecycleBinMessages(): List<Message>

    @Query("SELECT messages.* FROM messages LEFT OUTER JOIN recycle_bin_messages ON messages.id = recycle_bin_messages.id AND messages.is_mms = recycle_bin_messages.is_mms WHERE recycle_bin_messages.id IS NULL AND is_scheduled = 1")
    fun getAllScheduledMessages(): List<Message>

    @Query("SELECT messages.* FROM messages LEFT OUTER JOIN recycle_bin_messages ON messages.id = recycle_bin_messages.id AND messages.is_mms = recycle_bin_messages.is_mms WHERE recycle_bin_messages.id IS NOT NULL AND recycle_bin_messages.deleted_ts < :timestamp")
    fun getOldRecycleBinMessages(timestamp: Long): List<Message>

    @Query("SELECT EXISTS(SELECT 1 FROM messages WHERE thread_id = :threadId)")
    fun hasThreadMessages(threadId: Long): Boolean

    // Load one latest message only for threads missing conversation metadata.
    @Query("SELECT m.* FROM messages m WHERE m.is_scheduled = 0 AND m.thread_id != 0 AND NOT EXISTS (SELECT 1 FROM conversations c WHERE c.thread_id = m.thread_id) AND NOT EXISTS (SELECT 1 FROM messages newer WHERE newer.thread_id = m.thread_id AND newer.is_scheduled = 0 AND (newer.date > m.date OR (newer.date = m.date AND newer.id > m.id) OR (newer.date = m.date AND newer.id = m.id AND newer.is_mms > m.is_mms)))")
    fun getLatestMessagesWithoutConversation(): List<Message>

    @Query("SELECT * FROM messages WHERE thread_id = :threadId")
    fun getThreadMessages(threadId: Long): List<Message>

    @Query("SELECT * FROM messages WHERE thread_id = :threadId ORDER BY date DESC, id DESC LIMIT :limit")
    fun getLatestThreadMessages(threadId: Long, limit: Int): List<Message>

    @Query("SELECT messages.* FROM messages LEFT OUTER JOIN recycle_bin_messages ON messages.id = recycle_bin_messages.id AND messages.is_mms = recycle_bin_messages.is_mms WHERE recycle_bin_messages.id IS NULL AND thread_id = :threadId AND date < :beforeDate ORDER BY messages.date DESC, messages.id DESC LIMIT :limit")
    fun getOlderThreadMessages(threadId: Long, beforeDate: Int, limit: Int): List<Message>

    @Query("SELECT messages.* FROM messages LEFT OUTER JOIN recycle_bin_messages ON messages.id = recycle_bin_messages.id AND messages.is_mms = recycle_bin_messages.is_mms WHERE recycle_bin_messages.id IS NULL AND thread_id = :threadId")
    fun getNonRecycledThreadMessages(threadId: Long): List<Message>

    @Query(
        "SELECT messages.* FROM messages LEFT OUTER JOIN recycle_bin_messages " +
            "ON messages.id = recycle_bin_messages.id AND messages.is_mms = recycle_bin_messages.is_mms " +
            "WHERE recycle_bin_messages.id IS NULL AND thread_id = :threadId " +
            "ORDER BY messages.date DESC, messages.id DESC LIMIT :limit"
    )
    fun getLatestNonRecycledThreadMessages(threadId: Long, limit: Int): List<Message>

    @Query("""SELECT messages.* FROM messages LEFT JOIN recycle_bin_messages r ON messages.id=r.id AND messages.is_mms=r.is_mms
        WHERE r.id IS NULL AND messages.thread_id=:threadId ORDER BY messages.date DESC,messages.id DESC LIMIT 1""")
    fun getLatestNonRecycledMessage(threadId: Long): Message?

    @Query("""SELECT COUNT(*) FROM messages LEFT JOIN recycle_bin_messages r ON messages.id=r.id AND messages.is_mms=r.is_mms
        WHERE r.id IS NULL AND messages.thread_id=:threadId AND messages.read=0 AND messages.type=1""")
    fun countUnreadNonRecycledInboxMessages(threadId: Long): Int

    @Query("""SELECT m.* FROM messages m LEFT JOIN recycle_bin_messages r ON m.id=r.id AND m.is_mms=r.is_mms
        WHERE r.id IS NULL AND m.thread_id=:threadId AND m.read=0 AND m.type=1
        ORDER BY m.date DESC,m.id DESC LIMIT 1""")
    fun getLatestUnreadInboxMessage(threadId: Long): Message?

    @Query("SELECT messages.* FROM messages LEFT OUTER JOIN recycle_bin_messages ON messages.id = recycle_bin_messages.id AND messages.is_mms = recycle_bin_messages.is_mms WHERE recycle_bin_messages.id IS NOT NULL AND thread_id = :threadId")
    fun getThreadMessagesFromRecycleBin(threadId: Long): List<Message>

    @Query("SELECT messages.* FROM messages LEFT OUTER JOIN recycle_bin_messages ON messages.id = recycle_bin_messages.id AND messages.is_mms = recycle_bin_messages.is_mms WHERE recycle_bin_messages.id IS NULL AND thread_id = :threadId AND is_scheduled = 1")
    fun getScheduledThreadMessages(threadId: Long): List<Message>

    @Query("SELECT * FROM messages WHERE thread_id = :threadId AND id = :messageId AND is_scheduled = 1")
    fun getScheduledMessageWithId(threadId: Long, messageId: Long): Message

    @Query(
        "SELECT thread_id FROM messages " +
            "WHERE is_scheduled = 0 " +
            "AND body LIKE '%' || :text || '%' " +
            "AND NOT EXISTS (SELECT 1 FROM recycle_bin_messages r WHERE r.id = messages.id AND r.is_mms = messages.is_mms) " +
            "ORDER BY date DESC LIMIT :limit"
    )
    fun searchConversationIds(text: String, limit: Int = 300): List<Long>

    @Query(
        "SELECT messages.* FROM messages " +
            "LEFT OUTER JOIN recycle_bin_messages ON messages.id = recycle_bin_messages.id AND messages.is_mms = recycle_bin_messages.is_mms " +
            "WHERE recycle_bin_messages.id IS NULL AND messages.is_scheduled = 0 AND messages.body LIKE :text " +
            "ORDER BY messages.date DESC LIMIT :limit"
    )
    fun getMessagesWithText(text: String, limit: Int = 100): List<Message>

    @Query("SELECT messages.* FROM messages LEFT OUTER JOIN recycle_bin_messages ON messages.id = recycle_bin_messages.id AND messages.is_mms = recycle_bin_messages.is_mms WHERE recycle_bin_messages.id IS NULL AND messages.is_scheduled = 0 AND messages.is_mms = 0 AND messages.type = 1 AND messages.read = 1 AND messages.date <= :cutoffSeconds ORDER BY messages.date ASC, messages.id ASC LIMIT :limit")
    fun getReadExpiredInboxSmsCandidates(cutoffSeconds: Int, limit: Int = 300): List<Message>

    @Query("SELECT * FROM messages WHERE id = :id ORDER BY is_mms ASC LIMIT 1")
    fun getMessageWithId(id: Long): Message?

    @Query("SELECT * FROM messages WHERE id = :id AND is_mms = :isMms LIMIT 1")
    fun getMessageWithKey(id: Long, isMms: Boolean): Message?

    @Query("SELECT * FROM messages WHERE type = 1 AND is_mms = 0 AND date BETWEEN :fromSeconds AND :toSeconds")
    fun getInboxSmsBetween(fromSeconds: Int, toSeconds: Int): List<Message>

    @Query("""SELECT m.* FROM messages m WHERE m.type=1 AND m.is_mms=0 AND m.is_scheduled=0
        AND m.id>=:syntheticBase AND m.date BETWEEN :fromSeconds AND :toSeconds
        AND NOT EXISTS(SELECT 1 FROM recycle_bin_messages r WHERE r.id=m.id AND r.is_mms=m.is_mms)""")
    fun getSyntheticMessagesBetween(syntheticBase: Long, fromSeconds: Int, toSeconds: Int): List<Message>

    @Query("UPDATE messages SET read = 1 WHERE id = :id")
    fun markRead(id: Long)

    @Query("UPDATE messages SET read = 1 WHERE id = :id AND is_mms = :isMms")
    fun markReadByKey(id: Long, isMms: Boolean)

    @Query("UPDATE messages SET read = 1 WHERE thread_id = :threadId AND read = 0")
    fun markThreadRead(threadId: Long)

    @Query(
        "UPDATE messages SET read = 0 WHERE thread_id = :threadId AND type = 1 AND is_scheduled = 0 " +
            "AND NOT EXISTS (SELECT 1 FROM recycle_bin_messages r WHERE r.id = messages.id AND r.is_mms = messages.is_mms) " +
            "AND NOT EXISTS (SELECT 1 FROM messages newer WHERE newer.thread_id = :threadId AND newer.type = 1 AND newer.is_scheduled = 0 " +
            "AND NOT EXISTS (SELECT 1 FROM recycle_bin_messages r2 WHERE r2.id = newer.id AND r2.is_mms = newer.is_mms) " +
            "AND (newer.date > messages.date OR (newer.date = messages.date AND newer.id > messages.id) OR (newer.date = messages.date AND newer.id = messages.id AND newer.is_mms > messages.is_mms)))"
    )
    fun markLatestThreadMessageUnread(threadId: Long)

    @Query("UPDATE messages SET type = :type WHERE id = :id")
    fun updateType(id: Long, type: Int): Int

    @Query("UPDATE messages SET type = :type WHERE id = :id AND is_mms = :isMms")
    fun updateTypeByKey(id: Long, isMms: Boolean, type: Int): Int

    @Query("UPDATE messages SET status = :status WHERE id = :id")
    fun updateStatus(id: Long, status: Int): Int

    @Query("UPDATE messages SET status = :status WHERE id = :id AND is_mms = :isMms")
    fun updateStatusByKey(id: Long, isMms: Boolean, status: Int): Int

    @Transaction
    fun delete(id: Long) {
        deleteFromMessages(id)
        deleteFromRecycleBin(id)
    }

    @Transaction
    fun deleteByKey(id: Long, isMms: Boolean) {
        deleteFromMessagesByKey(id, isMms)
        deleteFromRecycleBinByKey(id, isMms)
    }

    @Query("DELETE FROM messages WHERE id = :id")
    fun deleteFromMessages(id: Long)

    @Query("DELETE FROM messages WHERE id = :id AND is_mms = :isMms")
    fun deleteFromMessagesByKey(id: Long, isMms: Boolean)

    @Query("DELETE FROM recycle_bin_messages WHERE id = :id")
    fun deleteFromRecycleBin(id: Long)

    @Query("DELETE FROM recycle_bin_messages WHERE id = :id AND is_mms = :isMms")
    fun deleteFromRecycleBinByKey(id: Long, isMms: Boolean)

    @Transaction
    fun deleteThreadMessages(threadId: Long) {
        deleteThreadMessagesFromRecycleBin(threadId)
        deleteAllThreadMessages(threadId)
    }

    @Query("DELETE FROM messages WHERE thread_id = :threadId")
    fun deleteAllThreadMessages(threadId: Long)

    @Query("DELETE FROM recycle_bin_messages WHERE EXISTS (SELECT 1 FROM messages m WHERE m.thread_id = :threadId AND m.id = recycle_bin_messages.id AND m.is_mms = recycle_bin_messages.is_mms)")
    fun deleteThreadMessagesFromRecycleBin(threadId: Long)

    @Query("DELETE FROM messages")
    fun deleteAll()
}
