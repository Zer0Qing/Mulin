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
class ConversationMemoryPolicyMigrationTest {
    @Test
    fun portableGroupBackupsKeepExplicitSpaceAndReadOldRows() {
        val serializer = io.zer0.muse.data.groupchat.GroupChatMemoryEntity.serializer()
        val legacy = io.zer0.common.AppJson.decodeFromString(
            serializer,
            """{"id":"m","groupChatId":"g","assistantId":"a","summary":"existing summary"}""",
        )
        assertEquals("default", legacy.spaceId)
        val scoped = legacy.copy(spaceId = "work")
        val backup = io.zer0.common.AppJson.encodeToString(serializer, scoped)
        assertEquals(scoped, io.zer0.common.AppJson.decodeFromString(serializer, backup))
    }

    @Test
    fun oldRowsKeepTheirContentAndReceiveTheDefaultScopeAndPolicy() {
        val configuration = SupportSQLiteOpenHelper.Configuration.builder(ApplicationProvider.getApplicationContext<Context>())
            .callback(object : SupportSQLiteOpenHelper.Callback(155) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL("CREATE TABLE sessions (id TEXT PRIMARY KEY, ignoreMemory INTEGER NOT NULL)")
                    db.execSQL("CREATE TABLE assistants (id TEXT PRIMARY KEY)")
                    db.execSQL("CREATE TABLE group_chats (id TEXT PRIMARY KEY)")
                    db.execSQL("CREATE TABLE group_chat_memories (id TEXT PRIMARY KEY, groupChatId TEXT, assistantId TEXT, summary TEXT)")
                }

                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            }).build()
        FrameworkSQLiteOpenHelperFactory().create(configuration).use { helper ->
            val db = helper.writableDatabase
            db.execSQL("INSERT INTO sessions VALUES ('s', 1)")
            db.execSQL("INSERT INTO assistants VALUES ('a')")
            db.execSQL("INSERT INTO group_chats VALUES ('g')")
            db.execSQL("INSERT INTO group_chat_memories VALUES ('m', 'g', 'a', 'existing summary')")

            MuseDbMigrations.MIGRATION_155_156.migrate(db)

            db.query("SELECT ignoreMemory, memoryPolicyChangedAt FROM sessions").use {
                assertTrue(it.moveToFirst())
                assertEquals(1, it.getInt(0))
                assertEquals(0L, it.getLong(1))
            }
            db.query("SELECT ignoreMemory FROM group_chats").use {
                assertTrue(it.moveToFirst())
                assertEquals(0, it.getInt(0))
            }
            db.query("SELECT summary, spaceId FROM group_chat_memories").use {
                assertTrue(it.moveToFirst())
                assertEquals("existing summary", it.getString(0))
                assertEquals("default", it.getString(1))
            }
        }
    }
}
