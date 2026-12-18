package io.zer0.muse.data.session

import android.content.Context
import androidx.room.util.TableInfo
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class DelegationDefaultsMigrationTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun fresh145AndUpgraded144ConvergeTo154WithoutLosingDelegationHistory() {
        openSchema(154).use { expected ->
            for (start in listOf(144, 145)) {
                openSchema(start).use { legacy ->
                    val db = legacy.writableDatabase
                    val chain = MuseDb.migrations(context).filter { it.startVersion in start until 154 }
                    if (start == 144) chain.first().migrate(db)
                    db.execSQL(
                        "INSERT INTO agent_messages (id, from_agent_id, to_agent_id, content, created_at, taskId, requestId) " +
                            "VALUES ('first', 'a', 'b', 'message', 42, 'task', 'request'), " +
                            "('second', 'b', 'a', 'reply', 43, '', NULL)",
                    )
                    db.execSQL(
                        "INSERT INTO subagent_threads (threadId, parentSessionId, childSessionPath, assistantId, " +
                            "access, status, runCount, createdAt, updatedAt, parentTaskId, parentRunId, " +
                            "parentRequestId, taskRevision, lastRequestId) " +
                            "VALUES ('thread', 'session', 'history', 'b', 'read', 'open', 2, 42, 43, 'task', 'run', 'request', 3, 'last')",
                    )
                    val tables = mapOf("agent_messages" to "id", "subagent_threads" to "threadId")
                    val before = tables.mapValues { (table, key) -> readRows(db, table, key) }
                    db.beginTransaction()
                    try {
                        chain.filter { it.startVersion >= 145 }.forEach { it.migrate(db) }
                        db.setTransactionSuccessful()
                    } finally {
                        db.endTransaction()
                    }

                    for ((table, key) in tables) {
                        assertEquals("v$start $table schema", TableInfo.read(expected.writableDatabase, table), TableInfo.read(db, table))
                        val beforeRows = before.getValue(table)
                        assertEquals("v$start $table rows", beforeRows, readRows(db, table, key))
                    }
                    db.query("PRAGMA foreign_key_check").use { assertTrue(!it.moveToFirst()) }
                }
            }
        }
    }

    private fun readRows(db: SupportSQLiteDatabase, table: String, key: String): List<Map<String, String?>> =
        db.query("SELECT * FROM $table ORDER BY $key").use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    add(cursor.columnNames.mapIndexed { index, column -> column to cursor.getString(index) }.toMap())
                }
            }
        }

    private fun openSchema(version: Int): SupportSQLiteOpenHelper {
        val entities = JSONObject(File("schemas/io.zer0.muse.data.session.MuseDb/$version.json").readText())
            .getJSONObject("database").getJSONArray("entities")
        return FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .callback(object : SupportSQLiteOpenHelper.Callback(version) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        for (i in 0 until entities.length()) {
                            val entity = entities.getJSONObject(i)
                            val table = entity.getString("tableName")
                            db.execSQL(entity.getString("createSql").replace("\${TABLE_NAME}", table))
                            val indexes = entity.optJSONArray("indices")
                            for (j in 0 until (indexes?.length() ?: 0)) {
                                val sql = indexes?.getJSONObject(j)?.getString("createSql") ?: error("Missing index for $table")
                                db.execSQL(sql.replace("\${TABLE_NAME}", table))
                            }
                        }
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build(),
        )
    }
}
