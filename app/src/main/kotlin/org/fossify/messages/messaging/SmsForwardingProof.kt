package org.fossify.messages.messaging

import android.content.Context
import org.fossify.messages.forwarding.ForwardingHistoryRecord
import org.fossify.messages.forwarding.ForwardingHistoryStore
import org.fossify.messages.forwarding.ForwardingPauseController
import org.fossify.messages.forwarding.SmsDispatchGate

/**
 * Content-free durable evidence of an accepted WorkManager request, an actually started
 * worker, or an explicitly skipped SMS. Never write a proof from registerQueued().
 * An ingress identity alone does not prove a forwarding decision.
 */
internal class SmsForwardingProof(context: Context) {
    private val app = context.applicationContext
    private val db get() = SmsIngressDatabase.get(app).writableDatabase

    /**
     * Filtering and pausing are terminal decisions, not a missing queue entry. Record before any
     * scan checkpoint / journal completion. The dedicated key distinguishes a veto from admission.
     */
    fun vetoed(owner: String, receivedAt: Long, filtered: Boolean = false): Boolean {
        val key = "sms-veto:$owner"
        if (!filtered) {
            when (ForwardingPauseController.queuedAction(app, receivedAt)) {
                SmsDispatchGate.Action.PROCEED ->
                    return db.rawQuery("SELECT 1 FROM ingress_forwarding_proof WHERE work_id=?", arrayOf(key))
                        .use { it.moveToFirst() }
                // A recovery scan during a pause must not turn older accepted work into a
                // permanent skip. Its original worker will wait without claiming a send.
                SmsDispatchGate.Action.WAIT -> if (hasAny(owner)) return true
                SmsDispatchGate.Action.SKIP -> Unit
            }
        }
        val database = db
        database.beginTransaction()
        try {
            record(key)
            record(owner)
            database.setTransactionSuccessful()
        } finally {
            database.endTransaction()
        }
        return true
    }

    /** Check only indexed owner keys, never scan all historical receipts for every worker. */
    fun hasQueuedVeto(workId: String): Boolean {
        val owners = SmsDispatchGate.ownerCandidates(workId)
        val slots = owners.joinToString(",") { "?" }
        val veto = db.rawQuery(
            "SELECT work_id FROM ingress_forwarding_proof WHERE work_id IN ($slots) ORDER BY length(work_id) DESC LIMIT 1",
            owners.map { "sms-veto:$it" }.toTypedArray(),
        ).use { if (it.moveToFirst()) it.getString(0).removePrefix("sms-veto:") else null } ?: return false
        // A longer, separately registered ingress identity supersedes an older provider ID.
        return !db.rawQuery(
            "SELECT 1 FROM ingress WHERE work_id IN ($slots) AND length(work_id)>CAST(? AS INTEGER) LIMIT 1",
            (owners + veto.length.toString()).toTypedArray(),
        ).use { it.moveToFirst() }
    }

    /** Consume a verified notification once, even across scan pages or restarts. */
    fun pairNotification(root: String, owner: String): Boolean {
        val database = db
        database.beginTransaction()
        try {
            val key = "sms-paired-$root"
            if (hasAny(key)) return false
            record(key)
            record(owner)
            database.setTransactionSuccessful()
            return true
        } finally {
            database.endTransaction()
        }
    }

    fun record(workId: String) {
        require(workId.startsWith("sms-") && workId.length > 4)
        db.execSQL(
            "INSERT OR IGNORE INTO ingress_forwarding_proof(work_id,created_at) VALUES(?,?)",
            arrayOf<Any?>(workId, System.currentTimeMillis()),
        )
    }

    fun hasAny(owner: String): Boolean =
        db.rawQuery(
            """SELECT 1 FROM ingress_forwarding_proof
               WHERE work_id=? OR (work_id>=? AND work_id<?) LIMIT 1""".trimIndent(),
            // '-' (45) immediately precedes '.' (46): an exact indexed prefix range, not LIKE.
            arrayOf(owner, "$owner-", "$owner."),
        ).use { it.moveToFirst() }

    /**
     * One-time migration of only observable, already-recorded forwarding outcomes.
     * A queued/unknown record without a verified request is deliberately NOT proof.
     * History lost before migration cannot be reconstructed safely.
     */
    fun backfillKnownHistory(history: ForwardingHistoryStore) {
        val prefs = app.getSharedPreferences("sms_forwarding_proof_migration", Context.MODE_PRIVATE)
        if (prefs.getBoolean("known_history_imported_v1", false)) return
        val candidates = history.records().filter(::hasProvenOutcome)
        val writable = db
        writable.beginTransaction()
        try {
            candidates.forEach { record ->
                writable.execSQL(
                    "INSERT OR IGNORE INTO ingress_forwarding_proof(work_id,created_at) VALUES(?,?)",
                    arrayOf<Any?>(record.workId, System.currentTimeMillis()),
                )
            }
            writable.setTransactionSuccessful()
        } finally {
            writable.endTransaction()
        }
        check(prefs.edit().putBoolean("known_history_imported_v1", true).commit()) {
            "forwarding_proof_migration_marker_unavailable"
        }
    }

    companion object {
        internal fun hasProvenOutcome(record: ForwardingHistoryRecord): Boolean {
            if (record.isTest || !record.workId.startsWith("sms-")) return false
            return record.status == ForwardingHistoryStore.STATUS_SKIPPED ||
                record.status == ForwardingHistoryStore.STATUS_SUCCESS ||
                (record.attempts > 0 && record.status in setOf(
                    ForwardingHistoryStore.STATUS_RUNNING,
                    ForwardingHistoryStore.STATUS_RETRY,
                    ForwardingHistoryStore.STATUS_FAILED,
                    ForwardingHistoryStore.STATUS_UNKNOWN,
                ))
        }
    }
}
