package org.fossify.messages.messaging

import android.content.Context
import android.database.DefaultDatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteOpenHelper
import android.util.Log

/** Additive migration: old event owners and submission aliases are never dropped. */
internal class SmsIngressDatabase private constructor(context: Context) :
    SQLiteOpenHelper(
        context,
        DB_NAME,
        null,
        DATABASE_VERSION,
        DefaultDatabaseErrorHandler(),
    ) {
    private val appContext = context.applicationContext

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(SmsIngressIdentity.CREATE)
        db.execSQL("CREATE INDEX ingress_content ON ingress(content_hash,sub_id,received_at)")
        createJournal(db)
        createExecutionSnapshots(db)
        createTiming(db)
        createAlerts(db)
        createForwardingProof(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < JOURNAL_VERSION) createJournal(db)
        if (oldVersion < SNAPSHOTS_VERSION) createExecutionSnapshots(db)
        if (oldVersion < TIMING_VERSION) createTiming(db)
        if (oldVersion < DELIVERY_VERSION) createAlerts(db)
        if (oldVersion < FORWARDING_PROOF_VERSION) createForwardingProof(db)
        // Self-healing additive column guarantees across all historical DB versions (v1..v7).
        ensureColumn(db, "ingress_journal", "sim_snapshot", "TEXT")
        ensureColumn(db, "ingress_journal", "routing_digest", "TEXT NOT NULL DEFAULT ''")
        ensureColumn(db, "ingress_journal", "notification_claimed", "INTEGER NOT NULL DEFAULT 0")
        ensureColumn(db, "ingress_execution_sim", "created_at", "INTEGER NOT NULL DEFAULT 0")
    }

    override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        Log.w("SmsIngressDB", "Database downgrade $oldVersion -> $newVersion; preserving ingress proofs & journal")
        ensureDowngradeSchema(db)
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
        Log.e("SmsIngressDB", "Recovering unreadable/corrupt $DB_NAME", error)
        runCatching { close() }
        runCatching { appContext.deleteDatabase(DB_NAME) }
    }

    private fun ensureDowngradeSchema(db: SQLiteDatabase) {
        db.execSQL(SmsIngressIdentity.CREATE.replace("CREATE TABLE ingress", "CREATE TABLE IF NOT EXISTS ingress"))
        db.execSQL("CREATE INDEX IF NOT EXISTS ingress_content ON ingress(content_hash,sub_id,received_at)")
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS ingress_journal(event_key TEXT PRIMARY KEY NOT NULL,
                        pdu_hash TEXT NOT NULL, first_action TEXT, raw_sub INTEGER NOT NULL, confirmed_sub INTEGER NOT NULL,
                        slot INTEGER NOT NULL, evidence TEXT NOT NULL, observed_at INTEGER NOT NULL,
                        received_at INTEGER NOT NULL, payload TEXT, provider_attempted INTEGER NOT NULL DEFAULT 0,
                        provider_id INTEGER NOT NULL DEFAULT -1, done INTEGER NOT NULL DEFAULT 0,
                        reason TEXT NOT NULL DEFAULT '', routing_digest TEXT NOT NULL DEFAULT '', sim_snapshot TEXT, notification_claimed INTEGER NOT NULL DEFAULT 0)
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS journal_pending ON ingress_journal(done,received_at)")
        db.execSQL("CREATE INDEX IF NOT EXISTS journal_pdu ON ingress_journal(pdu_hash,received_at)")
        db.execSQL("CREATE TABLE IF NOT EXISTS ingress_alias(alias TEXT PRIMARY KEY NOT NULL,event_key TEXT NOT NULL)")
        db.execSQL("CREATE TABLE IF NOT EXISTS ingress_execution_sim(request_id TEXT PRIMARY KEY NOT NULL,snapshot TEXT NOT NULL,created_at INTEGER NOT NULL DEFAULT 0)")
        db.execSQL("CREATE TABLE IF NOT EXISTS ingress_timing(event_key TEXT NOT NULL,phase TEXT NOT NULL,at INTEGER NOT NULL,PRIMARY KEY(event_key,phase))")
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS ingress_alert(event_key TEXT PRIMARY KEY NOT NULL,payload TEXT,
                        created_at INTEGER NOT NULL,thread_id INTEGER NOT NULL,delivered INTEGER NOT NULL DEFAULT 0,
                        error TEXT NOT NULL DEFAULT '',next_attempt_at INTEGER NOT NULL DEFAULT 0)
            """.trimIndent()
        )
        createForwardingProof(db)
        ensureColumn(db, "ingress_journal", "sim_snapshot", "TEXT")
        ensureColumn(db, "ingress_journal", "routing_digest", "TEXT NOT NULL DEFAULT ''")
        ensureColumn(db, "ingress_journal", "notification_claimed", "INTEGER NOT NULL DEFAULT 0")
        ensureColumn(db, "ingress_execution_sim", "created_at", "INTEGER NOT NULL DEFAULT 0")
    }

    private fun ensureColumn(
        db: SQLiteDatabase,
        table: String,
        column: String,
        definition: String,
    ) {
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

    private fun createJournal(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE ingress_journal(event_key TEXT PRIMARY KEY NOT NULL,
                        pdu_hash TEXT NOT NULL, first_action TEXT, raw_sub INTEGER NOT NULL, confirmed_sub INTEGER NOT NULL,
                        slot INTEGER NOT NULL, evidence TEXT NOT NULL, observed_at INTEGER NOT NULL,
                        received_at INTEGER NOT NULL, payload TEXT, provider_attempted INTEGER NOT NULL DEFAULT 0,
                        provider_id INTEGER NOT NULL DEFAULT -1, done INTEGER NOT NULL DEFAULT 0,
                        reason TEXT NOT NULL DEFAULT '', routing_digest TEXT NOT NULL DEFAULT '', sim_snapshot TEXT, notification_claimed INTEGER NOT NULL DEFAULT 0)
            """
                .trimIndent()
        )
        db.execSQL("CREATE INDEX journal_pending ON ingress_journal(done,received_at)")
        db.execSQL("CREATE INDEX journal_pdu ON ingress_journal(pdu_hash,received_at)")
        db.execSQL(
            "CREATE TABLE ingress_alias(alias TEXT PRIMARY KEY NOT NULL,event_key TEXT NOT NULL)"
        )
    }

    private fun createExecutionSnapshots(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE ingress_execution_sim(request_id TEXT PRIMARY KEY NOT NULL,snapshot TEXT NOT NULL,
                created_at INTEGER NOT NULL DEFAULT 0)""".trimIndent()
        )
    }

    private fun createTiming(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE ingress_timing(event_key TEXT NOT NULL,phase TEXT NOT NULL,at INTEGER NOT
            NULL,PRIMARY KEY(event_key,phase))
            """
                .trimIndent()
        )
    }

    private fun createAlerts(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE ingress_alert(event_key TEXT PRIMARY KEY NOT NULL,payload TEXT,
                        created_at INTEGER NOT NULL,thread_id INTEGER NOT NULL,delivered INTEGER NOT NULL DEFAULT 0,
                        error TEXT NOT NULL DEFAULT '',next_attempt_at INTEGER NOT NULL DEFAULT 0)
            """
                .trimIndent()
        )
    }

    private fun createForwardingProof(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS ingress_forwarding_proof(work_id TEXT PRIMARY KEY NOT NULL, created_at INTEGER NOT NULL)"
        )
    }

    companion object {
        private const val DB_NAME = "sms_ingress_identity.db"
        private const val NOTIFICATION_CLAIMED_FIX_VERSION = 8
        private const val FORWARDING_PROOF_VERSION = 7
        private const val JOURNAL_VERSION = 2
        private const val SNAPSHOTS_VERSION = 3
        private const val ROUTING_VERSION = 4
        private const val TIMING_VERSION = 5
        private const val DELIVERY_VERSION = 6
        private const val DATABASE_VERSION = NOTIFICATION_CLAIMED_FIX_VERSION
        private val instances = mutableMapOf<String, SmsIngressDatabase>()

        @Synchronized
        fun get(context: Context): SmsIngressDatabase {
            val app = context.applicationContext
            val path = app.getDatabasePath(DB_NAME).absolutePath
            return instances.getOrPut(path) { SmsIngressDatabase(app) }
        }
    }
}
