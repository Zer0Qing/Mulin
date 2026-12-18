package io.zer0.muse.data.plugin

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.core.content.contentValuesOf
import io.zer0.common.AppJson
import java.io.File
import java.util.UUID

internal data class ToolPkgMemoryVersion(
    val revision: String?,
    val records: ToolPkgMemoryRecords = ToolPkgMemoryRecords(),
    val clearRevision: String? = null,
)

internal interface ToolPkgMemoryStore {
    fun read(scope: ToolPkgMemoryScope): ToolPkgMemoryVersion
    fun commit(scope: ToolPkgMemoryScope, expected: ToolPkgMemoryVersion, change: ToolPkgMemoryChange, authorize: () -> Unit)
    fun clear(pluginId: String)
}

internal class ToolPkgMemorySqliteStore(context: Context, file: File = File(context.noBackupFilesDir, "toolpkg-memory.db")) :
    SQLiteOpenHelper(context.applicationContext, file.absolutePath, null, 1), ToolPkgMemoryStore {

    override fun onConfigure(db: SQLiteDatabase) {
        db.rawQuery("PRAGMA secure_delete = ON", null).use { result ->
            check(result.moveToFirst() && result.getInt(0) == 1)
        }
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE libraries (
                plugin_id TEXT NOT NULL,
                package_id TEXT NOT NULL,
                publisher TEXT NOT NULL,
                assistant_id TEXT NOT NULL,
                space_id TEXT NOT NULL,
                revision TEXT NOT NULL,
                records TEXT NOT NULL,
                PRIMARY KEY (plugin_id, package_id, publisher, assistant_id, space_id)
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE TABLE link_sequence (last_id INTEGER NOT NULL)")
        db.execSQL("INSERT INTO link_sequence (last_id) VALUES (0)")
        db.execSQL("CREATE TABLE cleared_libraries (plugin_id TEXT PRIMARY KEY, revision TEXT NOT NULL)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        error("Unsupported ToolPkg memory schema upgrade")
    }

    override fun read(scope: ToolPkgMemoryScope): ToolPkgMemoryVersion = read(writableDatabase, scope)

    private fun read(db: SQLiteDatabase, scope: ToolPkgMemoryScope): ToolPkgMemoryVersion {
        val clearRevision = db.query(
            "cleared_libraries",
            arrayOf("revision"),
            "plugin_id = ?",
            arrayOf(scope.pluginId),
            null,
            null,
            null,
        ).use { if (it.moveToFirst()) it.getString(0) else null }
        return db.query("libraries", arrayOf("revision", "records"), SCOPE_WHERE, scope.keys(), null, null, null).use {
            if (!it.moveToFirst()) {
                ToolPkgMemoryVersion(null, clearRevision = clearRevision)
            } else {
                ToolPkgMemoryVersion(
                    it.getString(0),
                    AppJson.decodeFromString(ToolPkgMemoryRecords.serializer(), it.getString(1)),
                    clearRevision,
                )
            }
        }
    }

    override fun commit(scope: ToolPkgMemoryScope, expected: ToolPkgMemoryVersion, change: ToolPkgMemoryChange, authorize: () -> Unit) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val current = read(db, scope)
            check(current.revision == expected.revision && current.clearRevision == expected.clearRevision) {
                "Memory changed during confirmation. Review the new request."
            }
            val records = if (change.needsLinkId) change.finalizeLinkId(nextId(db)) else change.records
            val payload = AppJson.encodeToString(ToolPkgMemoryRecords.serializer(), records)
            require(payload.toByteArray(Charsets.UTF_8).size <= MAX_PAYLOAD_BYTES) { "Memory library is full" }
            val update = contentValuesOf("revision" to UUID.randomUUID().toString(), "records" to payload)
            if (current.revision == null) {
                val row = ContentValues(update).apply {
                    put("plugin_id", scope.pluginId)
                    put("package_id", scope.packageId)
                    put("publisher", scope.publisher)
                    put("assistant_id", scope.assistantId)
                    put("space_id", scope.spaceId)
                }
                db.insertOrThrow("libraries", null, row)
            } else {
                check(db.update("libraries", update, SCOPE_WHERE, scope.keys()) == 1)
            }
            authorize()
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    private fun nextId(db: SQLiteDatabase): Long {
        val id = db.rawQuery("SELECT last_id FROM link_sequence", null).use {
            check(it.moveToFirst())
            it.getLong(0) + 1
        }
        check(id in 1..ToolPkgMemoryArgs.MAX_LINK_ID) { "Memory link ID limit reached" }
        db.execSQL("UPDATE link_sequence SET last_id = ?", arrayOf(id))
        return id
    }

    override fun clear(pluginId: String) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete("libraries", "plugin_id = ?", arrayOf(pluginId))
            check(
                db.insertWithOnConflict(
                    "cleared_libraries", null,
                    contentValuesOf("plugin_id" to pluginId, "revision" to UUID.randomUUID().toString()),
                    SQLiteDatabase.CONFLICT_REPLACE,
                ) != -1L,
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    private fun ToolPkgMemoryScope.keys() = arrayOf(pluginId, packageId, publisher, assistantId, spaceId)

    companion object {
        private const val SCOPE_WHERE = "plugin_id = ? AND package_id = ? AND publisher = ? AND assistant_id = ? AND space_id = ?"
        private const val MAX_PAYLOAD_BYTES = 768 * 1024
    }
}
