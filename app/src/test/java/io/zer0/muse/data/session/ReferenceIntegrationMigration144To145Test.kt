package io.zer0.muse.data.session

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ReferenceIntegrationMigration144To145Test {

    @Test
    fun migrationAddsNullableIdempotencyKeysAndParentLinks() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val configuration = SupportSQLiteOpenHelper.Configuration.builder(context)
            .callback(object : SupportSQLiteOpenHelper.Callback(144) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL("CREATE TABLE bot_task_runs (runId TEXT NOT NULL PRIMARY KEY)")
                    db.execSQL("CREATE TABLE bot_task_steps (stepId TEXT NOT NULL PRIMARY KEY)")
                    db.execSQL("CREATE TABLE subagent_threads (threadId TEXT NOT NULL PRIMARY KEY)")
                    db.execSQL("CREATE TABLE agent_messages (id TEXT NOT NULL PRIMARY KEY)")
                }

                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            })
            .build()
        FrameworkSQLiteOpenHelperFactory().create(configuration).use { helper ->
            val db = helper.writableDatabase
            MuseDbMigrations.MIGRATION_144_145.migrate(db)

            val runColumns = columnsOf(db, "bot_task_runs").associateBy { it.name }
            assertEquals("", runColumns["parentTaskId"]?.defaultValue?.trim('\''))
            assertEquals("", runColumns["parentRunId"]?.defaultValue?.trim('\''))
            // 可空列显式写 DEFAULT NULL：Room 的 schema 校验比对 dflt_value，
            // 不写默认值会被判成"迁移后结构与实体不一致"。
            assertEquals("NULL", runColumns["delegationRequestId"]?.defaultValue)

            val stepColumns = columnsOf(db, "bot_task_steps").associateBy { it.name }
            assertEquals("", stepColumns["nodeId"]?.defaultValue?.trim('\''))
            assertEquals("", stepColumns["childThreadId"]?.defaultValue?.trim('\''))

            val threadColumns = columnsOf(db, "subagent_threads").associateBy { it.name }
            assertEquals("1", threadColumns["taskRevision"]?.defaultValue)
            assertEquals("", threadColumns["lastRequestId"]?.defaultValue?.trim('\''))

            val messageColumns = columnsOf(db, "agent_messages").associateBy { it.name }
            assertEquals("", messageColumns["taskId"]?.defaultValue?.trim('\''))
            assertEquals("NULL", messageColumns["requestId"]?.defaultValue)
            assertTrue(indexNames(db, "agent_messages").contains("index_agent_messages_requestId"))
            assertTrue(indexNames(db, "bot_task_runs").contains("index_bot_task_runs_delegationRequestId"))
        }
    }

    private data class ColumnInfo(val name: String, val defaultValue: String?)

    private fun columnsOf(db: SupportSQLiteDatabase, table: String): List<ColumnInfo> {
        val columns = mutableListOf<ColumnInfo>()
        db.query("PRAGMA table_info(`$table`)").use { cursor ->
            val nameIndex = cursor.getColumnIndex("name")
            val defaultIndex = cursor.getColumnIndex("dflt_value")
            while (cursor.moveToNext()) {
                val defaultValue = if (cursor.isNull(defaultIndex)) null else cursor.getString(defaultIndex)
                columns += ColumnInfo(cursor.getString(nameIndex), defaultValue)
            }
        }
        return columns
    }

    private fun indexNames(db: SupportSQLiteDatabase, table: String): Set<String> {
        val names = mutableSetOf<String>()
        db.query("PRAGMA index_list(`$table`)").use { cursor ->
            val nameIndex = cursor.getColumnIndex("name")
            while (cursor.moveToNext()) {
                names += cursor.getString(nameIndex)
            }
        }
        return names
    }
}
