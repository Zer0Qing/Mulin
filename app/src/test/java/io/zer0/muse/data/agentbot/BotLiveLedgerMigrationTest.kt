package io.zer0.muse.data.agentbot

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.MuseDbMigrations
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class BotLiveLedgerMigrationTest {
    @Test
    fun migrateRoom159WithARealLegacyTask() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "live-task-migration-${UUID.randomUUID()}.db"
        try {
            val config = SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(name)
                .callback(object : SupportSQLiteOpenHelper.Callback(159) {
                    override fun onCreate(db: SupportSQLiteDatabase) = createLegacyDatabase(db)
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build()
            FrameworkSQLiteOpenHelperFactory().create(config).use { legacy ->
                legacy.writableDatabase.execSQL(
                    """
                    INSERT INTO bot_tasks(taskId, botId, originSessionId, requestMessageId, goal, status, revision)
                    VALUES ('old-task', 'fixture-bot', 'own-session', 'old-message', 'Fixture report', 'NEEDS_USER', 3)
                    """.trimIndent(),
                )
            }
            val db = Room.databaseBuilder(context, MuseDb::class.java, name)
                .addMigrations(MuseDbMigrations.MIGRATION_159_160, MuseDbMigrations.MIGRATION_160_161)
                .allowMainThreadQueries()
                .build()
            try {
                val oldTask = requireNotNull(db.botTaskDao().getById("old-task"))
                assertEquals(3, oldTask.revision)
                assertEquals(BotTaskStatus.NEEDS_USER, oldTask.status)
                assertEquals("own-session", oldTask.originSessionId)
                assertEquals("Fixture report", oldTask.goal)
                assertFalse(oldTask.nativeLive)
                assertNull(db.botLiveLedgerDao().state("old-task"))
                assertNull(db.botLiveLedgerDao().input("old-message"))
                assertNull(db.botLiveLedgerDao().terminalReceipt("old-task"))
                assertEquals(161, db.openHelper.writableDatabase.version)
            } finally {
                db.close()
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    private fun createLegacyDatabase(db: SupportSQLiteDatabase) {
        val database = JSONObject(File("schemas/io.zer0.muse.data.session.MuseDb/159.json").readText())
            .getJSONObject("database")
        val entities = database.getJSONArray("entities")
        for (index in 0 until entities.length()) {
            val entity = entities.getJSONObject(index)
            val tableName = entity.getString("tableName")
            db.execSQL(entity.getString("createSql").replace("${'$'}{TABLE_NAME}", tableName))
            val indices = entity.optJSONArray("indices") ?: continue
            for (indexIndex in 0 until indices.length()) {
                db.execSQL(indices.getJSONObject(indexIndex).getString("createSql").replace("${'$'}{TABLE_NAME}", tableName))
            }
        }
        val setup = database.getJSONArray("setupQueries")
        for (index in 0 until setup.length()) db.execSQL(setup.getString(index))
    }
}
