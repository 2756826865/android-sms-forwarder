package org.fossify.messages.autoreply

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

data class AutoReplyAuditRecord(
    val id: String,
    val ruleName: String,
    val targetNumber: String,
    val replyPreview: String,
    val status: String,
    val detail: String,
    val timestamp: Long,
)

/**
 * Durable ring-buffered audit log of Auto-Reply executions & skips so users can inspect
 * every automatic SMS reply in Operations Center and Auto-Reply settings.
 */
object AutoReplyHistoryStore {
    private const val PREFS_NAME = "auto_reply_audit_history"
    private const val KEY_ITEMS = "items"
    private const val MAX_ITEMS = 60

    fun record(
        context: Context,
        ruleName: String,
        targetNumber: String,
        replyPreview: String,
        status: String,
        detail: String = "",
        nowMs: Long = System.currentTimeMillis(),
    ) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        recordInternal(prefs, ruleName, targetNumber, replyPreview, status, detail, nowMs)
    }

    internal fun recordInternal(
        prefs: SharedPreferences,
        ruleName: String,
        targetNumber: String,
        replyPreview: String,
        status: String,
        detail: String,
        nowMs: Long,
    ) {
        synchronized(this) {
            val current = listInternal(prefs)
            val entry = AutoReplyAuditRecord(
                id = "ar-$nowMs-${(targetNumber + ruleName).hashCode()}",
                ruleName = ruleName,
                targetNumber = targetNumber,
                replyPreview = replyPreview.take(80),
                status = status,
                detail = detail.take(160),
                timestamp = nowMs,
            )
            val updated = (listOf(entry) + current).take(MAX_ITEMS)
            val arr = JSONArray()
            updated.forEach { item ->
                arr.put(
                    JSONObject()
                        .put("id", item.id)
                        .put("ruleName", item.ruleName)
                        .put("targetNumber", item.targetNumber)
                        .put("replyPreview", item.replyPreview)
                        .put("status", item.status)
                        .put("detail", item.detail)
                        .put("timestamp", item.timestamp)
                )
            }
            prefs.edit().putString(KEY_ITEMS, arr.toString()).apply()
        }
    }

    fun list(context: Context): List<AutoReplyAuditRecord> =
        listInternal(context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE))

    internal fun listInternal(prefs: SharedPreferences): List<AutoReplyAuditRecord> = runCatching {
        val raw = prefs.getString(KEY_ITEMS, "[]").orEmpty()
        val arr = JSONArray(raw)
        buildList {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                add(
                    AutoReplyAuditRecord(
                        id = obj.optString("id"),
                        ruleName = obj.optString("ruleName"),
                        targetNumber = obj.optString("targetNumber"),
                        replyPreview = obj.optString("replyPreview"),
                        status = obj.optString("status"),
                        detail = obj.optString("detail"),
                        timestamp = obj.optLong("timestamp"),
                    )
                )
            }
        }
    }.getOrDefault(emptyList())

    fun clear(context: Context) {
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().remove(KEY_ITEMS).apply()
    }
}
