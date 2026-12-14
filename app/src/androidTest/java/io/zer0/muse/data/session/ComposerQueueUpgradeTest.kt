package io.zer0.muse.data.session

import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.ui.chat.toPendingComposerMessage
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    fun upgradedOutboxStillRecognizesSubmittedMessages() = checkUpgrade(152)

    @Test
    fun upgradedQueueKeepsItsOrderPayloadAndSeparateDraft() = checkUpgrade(153)

    private fun checkUpgrade(from: Int) = runBlocking {
        val context = instrumentation.targetContext
        val name = "composer-queue-upgrade-$from.db"
        val user = "00000000-0000-4000-8000-000000000001"
        val reply = "00000000-0000-4000-8000-000000000002"
        val first = "00000000-0000-4000-8000-000000000003"
        val second = "00000000-0000-4000-8000-000000000004"
        context.deleteDatabase(name)
        try {
            helper.createDatabase(name, from).use { legacy ->
                legacy.execSQL(
                    "INSERT INTO sessions (id, title, createdAt, updatedAt, lastMessagePreview, input_draft) " +
                        "VALUES ('task', 'Task', 1, 1, '', 'Separate draft')",
                )
                legacy.execSQL(
                    "INSERT INTO message_outbox (id, sessionId, text, userMessageId, assistantMessageId, createdAt) " +
                        "VALUES ('outbox', 'task', 'Submitted earlier', '$user', '$reply', 1)",
                )
                if (from == 153) {
                    // 逆序写入旧格式负载，避免按插入顺序或创建时间读取也能通过。
                    for ((id, text, order) in listOf(Triple(second, "Later", 20), Triple(first, "Earlier", 10))) {
                        legacy.execSQL(
                            "INSERT INTO message_outbox (id, sessionId, text, userMessageId, assistantMessageId, " +
                                "createdAt, payloadJson, queueOrder) VALUES (?, 'task', ?, ?, '', ${30 - order}, ?, $order)",
                            arrayOf(id, text, id, """{"composer":{"text":"$text"}}"""),
                        )
                    }
                }
            }
            repeat(2) {
                val db = Room.databaseBuilder(context, MuseDb::class.java, name)
                    .addMigrations(*MuseDb.migrations(context).toTypedArray())
                    .build()
                try {
                    assertEquals(MuseDb.LATEST_SCHEMA_VERSION, db.openHelper.writableDatabase.version)
                    val dao = db.messageOutboxDao()
                    val row = dao.getBySessionId("task").single()
                    assertEquals(listOf(row), dao.getSubmitted())
                    assertEquals("outbox", row.id)
                    assertEquals("Submitted earlier", row.text)
                    assertEquals(user, row.readUserMessage().id.toString())
                    assertEquals(reply, row.assistantMessageId)
                    assertNull(row.payloadJson)
                    assertNull(row.queueOrder)
                    assertEquals("Separate draft", db.sessionDao().getById("task")?.inputDraft)
                    val queue = dao.getQueued("task")
                    if (from == 152) {
                        assertTrue(queue.isEmpty())
                    } else {
                        assertEquals(listOf(first, second), queue.map { it.id })
                        assertEquals(listOf(10L, 20L), queue.map { it.queueOrder })
                        val sessions = SessionRepository(
                            db.sessionDao(),
                            db.messageDao(),
                            db,
                            context,
                            MessageImageStore(context.cacheDir.resolve("composer-upgrade-images")),
                        )
                        val restored = queue.map { it.toPendingComposerMessage(sessions, ProcessWriteGate.generation) }
                        assertEquals(listOf("Earlier", "Later"), restored.map { it.text })
                        assertFalse(restored.any { it.autoSteer })
                    }
                } finally {
                    db.close()
                }
            }
        } finally {
            context.deleteDatabase(name)
        }
    }
}
