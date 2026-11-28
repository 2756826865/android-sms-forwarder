package org.fossify.messages.forwarding

import android.content.Context
import android.database.DefaultDatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteOpenHelper
import android.util.Log

/** Separate history database: updating delivery logs never migrates the SMS database. */
internal class ForwardingHistoryDatabase(context: Context) :
    SQLiteOpenHelper(
        context.applicationContext,
        DB_NAME,
        null,
        4,
        DefaultDatabaseErrorHandler(),
    ) {
    private val appContext = context.applicationContext
    @Volatile var legacyChecked = false
    init { setWriteAheadLoggingEnabled(true) }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(CREATE_HISTORY)
        db.execSQL("CREATE TABLE group_execution (record_id TEXT PRIMARY KEY NOT NULL, status TEXT NOT NULL)")
        db.execSQL("CREATE INDEX history_updated ON history(updated_at DESC, record_id DESC)")
        db.execSQL("CREATE INDEX history_received ON history(is_test, received_at, status)")
        db.execSQL("CREATE TABLE history_metadata (key TEXT PRIMARY KEY NOT NULL, value TEXT NOT NULL)")
        db.execSQL(CREATE_REPAIR_GUARD)
        db.execSQL(CREATE_MANUAL_RETRY_GUARD)
        db.execSQL(CREATE_SUBMISSIONS)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE history ADD COLUMN queue_checked_at INTEGER NOT NULL DEFAULT 0")
            db.execSQL(CREATE_REPAIR_GUARD)
        }
        if (oldVersion < 3) {
            db.execSQL("ALTER TABLE history ADD COLUMN queue_detail TEXT NOT NULL DEFAULT ''")
            db.execSQL(CREATE_MANUAL_RETRY_GUARD)
        }
        if (oldVersion < 4) {
            db.execSQL("ALTER TABLE history ADD COLUMN sms_phase TEXT NOT NULL DEFAULT ''")
            db.execSQL(CREATE_SUBMISSIONS)
        }
        ensureSchema(db)
    }

    override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        Log.w("ForwardingHistoryDB", "Database downgrade $oldVersion -> $newVersion; preserving history & guards")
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
        Log.e("ForwardingHistoryDB", "Recovering unreadable/corrupt $DB_NAME", error)
        runCatching { close() }
        runCatching { appContext.deleteDatabase(DB_NAME) }
        legacyChecked = false
    }

    private fun ensureSchema(db: SQLiteDatabase) {
        db.execSQL(CREATE_HISTORY.replace("CREATE TABLE history", "CREATE TABLE IF NOT EXISTS history"))
        db.execSQL("CREATE TABLE IF NOT EXISTS group_execution (record_id TEXT PRIMARY KEY NOT NULL, status TEXT NOT NULL)")
        db.execSQL("CREATE INDEX IF NOT EXISTS history_updated ON history(updated_at DESC, record_id DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS history_received ON history(is_test, received_at, status)")
        db.execSQL("CREATE TABLE IF NOT EXISTS history_metadata (key TEXT PRIMARY KEY NOT NULL, value TEXT NOT NULL)")
        db.execSQL(CREATE_REPAIR_GUARD.replace("CREATE TABLE ", "CREATE TABLE IF NOT EXISTS "))
        db.execSQL(CREATE_MANUAL_RETRY_GUARD.replace("CREATE TABLE ", "CREATE TABLE IF NOT EXISTS "))
        db.execSQL(CREATE_SUBMISSIONS.replace("CREATE TABLE ", "CREATE TABLE IF NOT EXISTS "))
        ensureColumn(db, "history", "queue_checked_at", "INTEGER NOT NULL DEFAULT 0")
        ensureColumn(db, "history", "queue_detail", "TEXT NOT NULL DEFAULT ''")
        ensureColumn(db, "history", "sms_phase", "TEXT NOT NULL DEFAULT ''")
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

    companion object {
        private const val DB_NAME = "forwarding_history.db"
        const val CREATE_HISTORY = "CREATE TABLE history (record_id TEXT PRIMARY KEY NOT NULL, work_id TEXT NOT NULL, payload TEXT NOT NULL, status TEXT NOT NULL, received_at INTEGER NOT NULL, updated_at INTEGER NOT NULL, is_test INTEGER NOT NULL, retry_payload TEXT, queue_checked_at INTEGER NOT NULL DEFAULT 0, queue_detail TEXT NOT NULL DEFAULT '', sms_phase TEXT NOT NULL DEFAULT '')"
        const val CREATE_SUBMISSIONS = "CREATE TABLE queue_submissions (parent_id TEXT NOT NULL, kind TEXT NOT NULL, request_id TEXT UNIQUE NOT NULL, record_id TEXT NOT NULL, payload TEXT NOT NULL, accepted INTEGER NOT NULL DEFAULT 0, worker_started INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(parent_id,kind))"
        const val CREATE_REPAIR_GUARD = "CREATE TABLE queue_repair_guard (record_id TEXT PRIMARY KEY NOT NULL)"
        const val CREATE_MANUAL_RETRY_GUARD = "CREATE TABLE queue_manual_retry_guard (record_id TEXT PRIMARY KEY NOT NULL)"
        // Separate storage contexts (including isolated regression contexts) must not share a handle.
        private val instances = java.util.concurrent.ConcurrentHashMap<String, ForwardingHistoryDatabase>()
        fun get(context: Context): ForwardingHistoryDatabase = instances.computeIfAbsent(
            context.getDatabasePath(DB_NAME).absolutePath
        ) { ForwardingHistoryDatabase(context) }
    }
}
