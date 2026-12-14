package io.zer0.memory.db

import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory

/** Closing only the helper must not strand DAOs on the pre-restore connection. */
object SnapshotOpenHelperFactory : SupportSQLiteOpenHelper.Factory {
    override fun create(configuration: SupportSQLiteOpenHelper.Configuration): SupportSQLiteOpenHelper =
        SwappableHelper(FrameworkSQLiteOpenHelperFactory().create(configuration))

    fun detach(helper: SupportSQLiteOpenHelper) {
        require(helper is SwappableHelper) { "Snapshot helper is not installed" }
        helper.detachForRestore()
    }

    fun reopen(helper: SupportSQLiteOpenHelper) {
        require(helper is SwappableHelper) { "Snapshot helper is not installed" }
        helper.reopenAfterRestore()
    }
}

private class SwappableHelper(
    private val delegate: SupportSQLiteOpenHelper,
) : SupportSQLiteOpenHelper by delegate {
    private val handle = SnapshotDatabaseHandle()
    private var replacing = false
    private var activeTriggers: List<Pair<Int, String>> = emptyList()

    override val writableDatabase: SupportSQLiteDatabase
        @Synchronized get() {
            check(!replacing) { "Database replacement is in progress" }
            if (!handle.isOpen) handle.bind(delegate.writableDatabase)
            return handle
        }

    override val readableDatabase: SupportSQLiteDatabase
        @Synchronized get() {
            check(!replacing) { "Database replacement is in progress" }
            if (handle.isOpen) return handle
            val db = delegate.readableDatabase
            if (db.isReadOnly) return db
            handle.bind(db)
            return handle
        }

    @Synchronized
    fun detachForRestore() {
        if (!replacing && handle.isOpen) {
            // A WAL reader has a separate TEMP schema. Only the writer can see Room's
            // observer triggers and modification log, even when all readers are idle.
            handle.beginTransactionNonExclusive()
            try {
                activeTriggers = captureObservers(handle)
                handle.setTransactionSuccessful()
            } finally {
                handle.endTransaction()
            }
        }
        replacing = true
        handle.bind(null)
        delegate.close()
    }

    @Synchronized
    fun reopenAfterRestore() {
        if (!replacing) return
        val db = delegate.writableDatabase
        // Room keeps its observer counts, but TEMP tables and triggers belong to the closed connection.
        // Only restore the Room triggers from the old live connection, never SQL from the imported file.
        activeTriggers.forEach { (tableId, sql) ->
            db.execSQL("INSERT OR IGNORE INTO room_table_modification_log(table_id, invalidated) VALUES (?, 0)", arrayOf(tableId))
            db.execSQL(sql)
        }
        handle.bind(db)
        activeTriggers = emptyList()
        replacing = false
    }

    @Synchronized
    override fun close() {
        handle.bind(null)
        delegate.close()
    }

    private fun captureObservers(db: SupportSQLiteDatabase): List<Pair<Int, String>> = buildList {
        db.query(
            "SELECT sql FROM sqlite_temp_master WHERE type='trigger' AND name GLOB 'room_table_modification_trigger_*'",
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val sql = cursor.getString(0) ?: continue
                val tableId = requireNotNull(tableNumber.find(sql)?.groupValues?.get(1)?.toIntOrNull())
                check(sql.startsWith("CREATE TRIGGER ", ignoreCase = true))
                add(tableId to sql.replaceFirst("CREATE TRIGGER ", "CREATE TEMP TRIGGER IF NOT EXISTS ", ignoreCase = true))
            }
        }
    }

    private companion object {
        val tableNumber = Regex("""\btable_id\s*=\s*(\d+)\b""", RegexOption.IGNORE_CASE)
    }
}
