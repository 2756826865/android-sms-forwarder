@file:Suppress("MaxLineLength")
package org.fossify.messages.interfaces

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import org.fossify.messages.models.Conversation
import org.fossify.messages.models.ConversationWithSnippetOverride

@Dao
interface ConversationsDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insertOrUpdate(conversation: Conversation): Long

    @Query("SELECT (SELECT body FROM messages LEFT OUTER JOIN recycle_bin_messages ON messages.id = recycle_bin_messages.id AND messages.is_mms = recycle_bin_messages.is_mms WHERE recycle_bin_messages.id IS NULL AND messages.thread_id = conversations.thread_id AND (messages.is_scheduled = 0 OR conversations.is_scheduled = 1) ORDER BY messages.date DESC, messages.id DESC LIMIT 1) as new_snippet, (SELECT messages.date FROM messages LEFT OUTER JOIN recycle_bin_messages ON messages.id = recycle_bin_messages.id AND messages.is_mms = recycle_bin_messages.is_mms WHERE recycle_bin_messages.id IS NULL AND messages.thread_id = conversations.thread_id AND (messages.is_scheduled = 0 OR conversations.is_scheduled = 1) ORDER BY messages.date DESC, messages.id DESC LIMIT 1) as new_date, * FROM conversations WHERE EXISTS (SELECT 1 FROM messages LEFT OUTER JOIN recycle_bin_messages ON messages.id = recycle_bin_messages.id AND messages.is_mms = recycle_bin_messages.is_mms WHERE recycle_bin_messages.id IS NULL AND messages.thread_id = conversations.thread_id)")
    fun getAllRegularWithLatestSnippet(): List<ConversationWithSnippetOverride>

    fun getAllRegular(): List<Conversation> {
        return getAllRegularWithLatestSnippet().map { it.toConversation() }
    }

    @Query("SELECT (SELECT body FROM messages LEFT OUTER JOIN recycle_bin_messages ON messages.id = recycle_bin_messages.id AND messages.is_mms = recycle_bin_messages.is_mms WHERE recycle_bin_messages.id IS NOT NULL AND messages.thread_id = conversations.thread_id AND (messages.is_scheduled = 0 OR conversations.is_scheduled = 1) ORDER BY messages.date DESC, messages.id DESC LIMIT 1) as new_snippet, (SELECT messages.date FROM messages LEFT OUTER JOIN recycle_bin_messages ON messages.id = recycle_bin_messages.id AND messages.is_mms = recycle_bin_messages.is_mms WHERE recycle_bin_messages.id IS NOT NULL AND messages.thread_id = conversations.thread_id AND (messages.is_scheduled = 0 OR conversations.is_scheduled = 1) ORDER BY messages.date DESC, messages.id DESC LIMIT 1) as new_date, * FROM conversations WHERE EXISTS (SELECT 1 FROM messages LEFT OUTER JOIN recycle_bin_messages ON messages.id = recycle_bin_messages.id AND messages.is_mms = recycle_bin_messages.is_mms WHERE recycle_bin_messages.id IS NOT NULL AND messages.thread_id = conversations.thread_id)")
    fun getAllWithMessagesInRecycleBinWithLatestSnippet(): List<ConversationWithSnippetOverride>

    fun getAllWithMessagesInRecycleBin(): List<Conversation> {
        return getAllWithMessagesInRecycleBinWithLatestSnippet().map { it.toConversation() }
    }

    @Query("SELECT * FROM conversations WHERE thread_id IN (SELECT messages.thread_id FROM messages INNER JOIN recycle_bin_messages ON messages.id = recycle_bin_messages.id AND messages.is_mms = recycle_bin_messages.is_mms) ORDER BY date DESC LIMIT 50")
    fun getRecentRecycledConversations(): List<Conversation>

    @Query("SELECT * FROM conversations WHERE thread_id = :threadId")
    fun getConversationWithThreadId(threadId: Long): Conversation?

    // A display title is not sender identity. Two matches are sufficient to reject ambiguity.
    @Query("SELECT * FROM conversations WHERE phone_number IN (:sender, :alternate) AND is_group_conversation = 0 LIMIT 2")
    fun findConversationByAddress(sender: String, alternate: String): List<Conversation>

    @Query("SELECT thread_id FROM conversations WHERE thread_id IN (:threadIds)")
    fun getExistingThreadIds(threadIds: List<Long>): List<Long>

    @Query("UPDATE conversations SET title=:name,photo_uri=:photo WHERE thread_id=:threadId AND (phone_number=:address OR phone_number='+86'||:address OR '+86'||phone_number=:address) AND uses_custom_title=0 AND is_group_conversation=0")
    fun updateSenderDisplay(threadId: Long, address: String, name: String, photo: String)

    @Query("SELECT * FROM conversations WHERE read = 0")
    fun getUnreadConversations(): List<Conversation>

    @Query(
        "SELECT * FROM conversations WHERE is_scheduled = 0 " +
            "AND (title LIKE :text OR phone_number LIKE :text) " +
            "AND EXISTS (SELECT 1 FROM messages LEFT OUTER JOIN recycle_bin_messages " +
            "ON messages.id = recycle_bin_messages.id AND messages.is_mms = recycle_bin_messages.is_mms " +
            "WHERE recycle_bin_messages.id IS NULL AND messages.is_scheduled = 0 AND messages.thread_id = conversations.thread_id) " +
            "ORDER BY date DESC LIMIT :limit"
    )
    fun getConversationsWithText(text: String, limit: Int = 50): List<Conversation>

    @Query("UPDATE conversations SET read = (:remaining = 0), unread_count = :remaining WHERE thread_id = :threadId")
    fun updateUnreadAfterForward(threadId: Long, remaining: Int)

    @Query("UPDATE conversations SET read = 1, unread_count = 0 WHERE thread_id = :threadId")
    fun markRead(threadId: Long)

    @Query("UPDATE conversations SET read = 0, unread_count = CASE WHEN unread_count < 1 THEN 1 ELSE unread_count END WHERE thread_id = :threadId")
    fun markUnread(threadId: Long)

    @Query("DELETE FROM conversations WHERE thread_id = :threadId")
    fun deleteThreadId(threadId: Long)
}
