package io.zer0.muse.data.session

import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ComposerQueueUpgradeTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @get:Rule val helper = MigrationTestHelper(instrumentation, MuseDb::class.java)

    @Test
    fun upgradedOutboxStillRecognizesSubmittedMessages() = runBlocking {
        val context = instrumentation.targetContext
        val name = "composer-queue-upgrade.db"
        context.deleteDatabase(name)
        try {
            helper.createDatabase(name, 152).use { legacy ->
                legacy.execSQL(
                    "INSERT INTO sessions (id, title, createdAt, updatedAt, lastMessagePreview) VALUES ('task', 'Task', 1, 1, '')",
                )
                legacy.execSQL(
                    "INSERT INTO message_outbox (id, sessionId, text, userMessageId, assistantMessageId, createdAt) " +
                        "VALUES ('outbox', 'task', 'Submitted earlier', 'user', 'reply', 1)",
                )
            }
            val db = Room.databaseBuilder(context, MuseDb::class.java, name)
                .addMigrations(MuseDbMigrations.MIGRATION_152_153)
                .build()
            try {
                assertEquals(153, db.openHelper.writableDatabase.version)
                assertTrue(db.messageOutboxDao().getQueued("task").isEmpty())
                val row = db.messageOutboxDao().getBySessionId("task").single()
                assertEquals("Submitted earlier", row.text)
                assertNull(row.queueOrder)
            } finally {
                db.close()
            }
        } finally {
            context.deleteDatabase(name)
        }
    }
}
