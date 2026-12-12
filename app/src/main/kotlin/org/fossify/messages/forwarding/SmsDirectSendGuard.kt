package org.fossify.messages.forwarding

import android.content.ContentValues
import android.content.Context
import android.database.DefaultDatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteOpenHelper
import android.util.Log

/** Independent of optional shadow observations and deletable forwarding logs. */
internal object SmsDirectSendGuard {
    fun sendOnce(context: Context, source: String, destination: String, send: () -> Unit) {
        val key = SmsDirectBillingPolicy.key(source, destination)
        SmsDirectBillingPolicy.sendOnce(key, claim = { claim(context, it) }, send = send)
    }

    fun sendPrepared(context: Context, source: String, destination: String, recordId: String = "",
                     receiptRecordId: String = recordId, send: ((String) -> Unit) -> Unit) {
        val history = ForwardingHistoryStore(context)
        val key = SmsDirectBillingPolicy.key(source, destination)
        if (history.smsPhase(recordId) in setOf("submitting", "submitted", "sent", "failed", "unknown"))
            throw SmsDirectOutcomeUnknown("该短信已进入提交阶段，已阻止再次收费发送")
        history.setSmsPhase(recordId, "preparing")
        var claimed = false
        try {
            send { token ->
                check(!claimed) { "单个任务只允许一次收费提交" }
                if (!claim(context, key, token, receiptRecordId))
                    throw SmsDirectOutcomeUnknown("该短信已尝试提交，已阻止重复发送")
                claimed = true
                history.setSmsPhase(recordId, "submitting")
            }
            check(claimed) { "缺少收费提交边界" }
            database(context).writableDatabase.execSQL(
                "UPDATE sms_direct_claims SET phase='submitted' WHERE claim_key=? AND phase='submitting'", arrayOf(key))
            if (history.smsPhase(recordId) == "submitting") history.setSmsPhase(recordId, "submitted")
        } catch (error: Exception) {
            var cause: Throwable? = error
            val seen = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Throwable, Boolean>())
            while (cause != null && seen.add(cause)) {
                if (cause is SmsDirectOutcomeUnknown) {
                    history.setSmsPhase(recordId, "unknown")
                    throw cause
                }
                cause = cause.cause
            }
            if (claimed) {
                database(context).writableDatabase.execSQL(
                    "UPDATE sms_direct_claims SET phase='unknown' WHERE claim_key=? AND phase='submitting'", arrayOf(key))
                if (history.smsPhase(recordId) == "submitting") history.setSmsPhase(recordId, "unknown")
                if (error is java.util.concurrent.CancellationException) throw error
                throw SmsDirectOutcomeUnknown("短信可能已提交，停止自动重发", error)
            }
            history.setSmsPhase(recordId, "pre_submit_failed")
            if (error is java.util.concurrent.CancellationException) throw error
            throw SmsDirectPreSubmitFailure(error)
        }
    }

    fun recordSentResult(context: Context, token: String, success: Boolean) {
        if (token.isBlank()) return
        val db = database(context).writableDatabase
        db.beginTransaction()
        val records: List<Pair<String, Boolean>>
        try {
            db.execSQL("UPDATE sms_direct_claims SET phase=? WHERE message_uri=? AND phase<>'failed'",
                arrayOf(if (success) "sent" else "failed", token))
            records = db.rawQuery("SELECT record_id,phase FROM sms_direct_claims WHERE message_uri=?", arrayOf(token)).use { c ->
                buildList { while (c.moveToNext()) add(c.getString(0) to (c.getString(1) == "sent")) }
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        records.filter { it.first.isNotBlank() }.forEach {
            val history = ForwardingHistoryStore(context)
            history.recordSmsResult(it.first, it.second)
            if (it.second) SmsReadBatch.afterSuccess(context, history.record(it.first))
        }
    }

    fun countClaimsSince(context: Context, sinceTimestampMs: Long): Int {
        val db = database(context).readableDatabase
        return db.rawQuery(
            "SELECT COUNT(*) FROM sms_direct_claims WHERE claimed_at >= ? AND phase <> 'failed'",
            arrayOf(sinceTimestampMs.toString())
        ).use { cursor ->
            if (cursor.moveToFirst()) cursor.getInt(0) else 0
        }
    }

    fun hasExistingClaim(context: Context, source: String, destination: String): Boolean {
        if (source.isBlank() || destination.isBlank()) return false
        val key = runCatching { SmsDirectBillingPolicy.key(source, destination) }.getOrNull() ?: return false
        val db = database(context).readableDatabase
        return db.rawQuery(
            "SELECT 1 FROM sms_direct_claims WHERE claim_key = ? AND phase <> 'failed' LIMIT 1",
            arrayOf(key),
        ).use { it.moveToFirst() }
    }

    private fun claim(context: Context, key: String, token: String = "", recordId: String = ""): Boolean {
        val db = database(context).writableDatabase
        db.beginTransaction()
        return try {
            val values = ContentValues().apply {
                put("claim_key", key)
                put("claimed_at", System.currentTimeMillis())
                put("phase", "submitting"); put("message_uri", token); put("record_id", recordId)
            }
            val inserted = db.insertWithOnConflict("sms_direct_claims", null, values, SQLiteDatabase.CONFLICT_IGNORE) != -1L
            db.setTransactionSuccessful()
            inserted
        } finally {
            db.endTransaction()
        }
    }

    private data class OutboundLoopEntry(val sentAtMs: Long, val source: String)

    private val instances = java.util.concurrent.ConcurrentHashMap<String, GuardDatabase>()
    private val recentOutboundBodyHashes = java.util.concurrent.ConcurrentHashMap<String, OutboundLoopEntry>()
    @Volatile private var cachedAppContext: Context? = null

    fun recordOutboundContent(
        renderedContent: String,
        source: String = "",
        nowMs: Long = System.currentTimeMillis(),
        context: Context? = null,
    ) {
        val clean = renderedContent.trim()
        if (clean.isEmpty()) return
        val hash = sha256(clean)
        recentOutboundBodyHashes[hash] = OutboundLoopEntry(nowMs, source)
        val cutoff = nowMs - OUTBOUND_LOOP_WINDOW_MS
        if (recentOutboundBodyHashes.size > 200) {
            val it = recentOutboundBodyHashes.entries.iterator()
            while (it.hasNext()) {
                if (it.next().value.sentAtMs < cutoff) it.remove()
            }
            if (recentOutboundBodyHashes.size > 500) recentOutboundBodyHashes.clear()
        }
        val effectiveContext = context?.applicationContext?.also { cachedAppContext = it } ?: cachedAppContext
        if (effectiveContext != null) {
            runCatching {
                val db = database(effectiveContext).writableDatabase
                db.beginTransaction()
                try {
                    db.insertWithOnConflict(
                        "sms_direct_outbound_hashes",
                        null,
                        ContentValues().apply {
                            put("body_hash", hash)
                            put("sent_at", nowMs)
                            put("source", source)
                        },
                        SQLiteDatabase.CONFLICT_REPLACE,
                    )
                    db.delete("sms_direct_outbound_hashes", "sent_at < ?", arrayOf(cutoff.toString()))
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            }
        }
    }

    fun bodyHash(text: String): String {
        val trimmed = text.trim()
        return if (trimmed.isEmpty()) "" else sha256(trimmed)
    }

    fun isRecentOutboundLoop(
        incomingBody: String,
        currentSource: String = "",
        nowMs: Long = System.currentTimeMillis(),
        rawIncomingBodyHash: String = "",
        context: Context? = null,
    ): Boolean {
        val effectiveContext = context?.applicationContext?.also { cachedAppContext = it } ?: cachedAppContext
        if (rawIncomingBodyHash.isNotBlank()) {
            val rawEntry = recentOutboundBodyHashes[rawIncomingBodyHash]
                ?: loadPersistedOutboundEntry(effectiveContext, rawIncomingBodyHash, nowMs)
            if (rawEntry != null &&
                (currentSource.isBlank() || rawEntry.source != currentSource) &&
                nowMs - rawEntry.sentAtMs in 0..OUTBOUND_LOOP_WINDOW_MS
            ) {
                return true
            }
        }
        val trimmed = incomingBody.trim()
        if (trimmed.isEmpty()) return false
        val computedHash = sha256(trimmed)
        val entry = recentOutboundBodyHashes[computedHash]
            ?: loadPersistedOutboundEntry(effectiveContext, computedHash, nowMs)
            ?: return false
        if (currentSource.isNotBlank() && entry.source == currentSource) return false
        return nowMs - entry.sentAtMs in 0..OUTBOUND_LOOP_WINDOW_MS
    }

    private fun loadPersistedOutboundEntry(
        context: Context?,
        hash: String,
        nowMs: Long,
    ): OutboundLoopEntry? {
        if (context == null || hash.isBlank()) return null
        val minSentAt = nowMs - OUTBOUND_LOOP_WINDOW_MS
        return runCatching {
            database(context).readableDatabase.rawQuery(
                "SELECT sent_at, source FROM sms_direct_outbound_hashes WHERE body_hash = ? AND sent_at >= ? LIMIT 1",
                arrayOf(hash, minSentAt.toString()),
            ).use { cursor ->
                if (cursor.moveToFirst()) {
                    OutboundLoopEntry(cursor.getLong(0), cursor.getString(1).orEmpty()).also { loaded ->
                        recentOutboundBodyHashes[hash] = loaded
                    }
                } else {
                    null
                }
            }
        }.getOrNull()
    }

    private fun sha256(text: String): String =
        java.security.MessageDigest.getInstance("SHA-256")
            .digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    private const val OUTBOUND_LOOP_WINDOW_MS = 10 * 60_000L
    private const val DB_NAME = "sms_direct_guard.db"

    private fun database(context: Context): GuardDatabase {
        val app = context.applicationContext
        cachedAppContext = app
        return instances.computeIfAbsent(app.getDatabasePath(DB_NAME).absolutePath) {
            GuardDatabase(app)
        }
    }

    private class GuardDatabase(private val appContext: Context) :
        SQLiteOpenHelper(appContext, DB_NAME, null, 3, DefaultDatabaseErrorHandler()) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(CREATE_CLAIMS)
            db.execSQL("CREATE INDEX sms_direct_receipt ON sms_direct_claims(message_uri)")
            db.execSQL(CREATE_OUTBOUND_HASHES)
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            if (oldVersion < 2) {
                db.execSQL("ALTER TABLE sms_direct_claims ADD COLUMN phase TEXT NOT NULL DEFAULT 'unknown'")
                db.execSQL("ALTER TABLE sms_direct_claims ADD COLUMN message_uri TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE sms_direct_claims ADD COLUMN record_id TEXT NOT NULL DEFAULT ''")
                db.execSQL("CREATE INDEX sms_direct_receipt ON sms_direct_claims(message_uri)")
            }
            if (oldVersion < 3) {
                db.execSQL(CREATE_OUTBOUND_HASHES)
            }
            ensureSchema(db)
        }

        override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            Log.w("SmsDirectGuardDB", "Database downgrade $oldVersion -> $newVersion; preserving claims & loop hashes")
            ensureSchema(db)
        }

        override fun getWritableDatabase(): SQLiteDatabase = try {
            super.getWritableDatabase()
        } catch (e: SQLiteException) {
            recoverCorruptDatabase(e)
            super.getWritableDatabase()
        }

        override fun getReadableDatabase(): SQLiteDatabase = try {
            super.getReadableDatabase()
        } catch (e: SQLiteException) {
            recoverCorruptDatabase(e)
            super.getReadableDatabase()
        }

        private fun recoverCorruptDatabase(error: SQLiteException) {
            Log.e("SmsDirectGuardDB", "Recovering unreadable/corrupt $DB_NAME", error)
            runCatching { close() }
            runCatching { appContext.deleteDatabase(DB_NAME) }
        }

        private fun ensureSchema(db: SQLiteDatabase) {
            db.execSQL(CREATE_CLAIMS.replace("CREATE TABLE ", "CREATE TABLE IF NOT EXISTS "))
            db.execSQL("CREATE INDEX IF NOT EXISTS sms_direct_receipt ON sms_direct_claims(message_uri)")
            db.execSQL(CREATE_OUTBOUND_HASHES)
            ensureColumn(db, "sms_direct_claims", "phase", "TEXT NOT NULL DEFAULT 'unknown'")
            ensureColumn(db, "sms_direct_claims", "message_uri", "TEXT NOT NULL DEFAULT ''")
            ensureColumn(db, "sms_direct_claims", "record_id", "TEXT NOT NULL DEFAULT ''")
        }

        private fun ensureColumn(db: SQLiteDatabase, table: String, column: String, definition: String) {
            val exists = db.rawQuery("PRAGMA table_info($table)", null).use { cursor ->
                val nameIdx = cursor.getColumnIndex("name")
                var found = false
                while (cursor.moveToNext()) {
                    if (nameIdx >= 0 && cursor.getString(nameIdx).equals(column, ignoreCase = true)) {
                        found = true
                        break
                    }
                }
                found
            }
            if (!exists) {
                db.execSQL("ALTER TABLE $table ADD COLUMN $column $definition")
            }
        }
    }

    const val CREATE_CLAIMS = "CREATE TABLE sms_direct_claims (claim_key TEXT PRIMARY KEY NOT NULL, claimed_at INTEGER NOT NULL, phase TEXT NOT NULL DEFAULT 'unknown', message_uri TEXT NOT NULL DEFAULT '', record_id TEXT NOT NULL DEFAULT '')"
    private const val CREATE_OUTBOUND_HASHES = "CREATE TABLE IF NOT EXISTS sms_direct_outbound_hashes (body_hash TEXT PRIMARY KEY NOT NULL, sent_at INTEGER NOT NULL, source TEXT NOT NULL DEFAULT '')"
}
