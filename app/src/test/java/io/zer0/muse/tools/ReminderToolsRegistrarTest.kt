package io.zer0.muse.tools

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ReminderToolsRegistrarTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test
    fun register_registersReminderTools() {
        val registry = ToolRegistry(context)
        ReminderToolsRegistrar(context, registry)
        val names = registry.listTools().map { it.name }
        listOf("schedule_reminder", "cancel_reminder", "list_reminders").forEach { name ->
            assertTrue("missing $name", name in names)
        }
    }

    @Test
    fun scheduleUsesHostContextInsteadOfModelSuppliedIdentity() = runBlocking {
        val registry = ToolRegistry(context)
        val store = io.zer0.muse.tools.reminder.ReminderStore(
            context,
            originResolver = io.zer0.muse.tools.reminder.ReminderOriginResolver { session ->
                io.zer0.muse.tools.reminder.ReminderOriginRead.Found(
                    io.zer0.muse.tools.reminder.ReminderChatOwner("owner-$session", canOpen = true),
                )
            },
            scheduleAgreementAlarm = { io.zer0.muse.tools.reminder.ReminderAlarmScheduler.ScheduleResult(true, true, false) },
        )
        ReminderToolsRegistrar(context, registry, store)
        val day = java.time.Instant.now().plusSeconds(3_600).toString()
        val marker = "fixture-" + java.util.UUID.randomUUID()
        val args = mapOf("title" to marker, "message" to marker, "time" to day)
        try {
            registry.execute("schedule_reminder", args, ToolExecutionContext("chat", "", sessionId = "chat-one"))
            registry.execute("schedule_reminder", args, ToolExecutionContext("chat", "", sessionId = "chat-two"))
            val created = store.list().filter { it.title == marker }
            assertTrue(created.size == 2)
            assertTrue(created.mapNotNull { it.origin?.assistantId }.toSet() == setOf("owner-chat-one", "owner-chat-two"))
        } finally {
            store.list().filter { it.title == marker }.forEach { store.remove(it.id) }
        }
    }

    @Test
    fun execute_listRemindersEmptyReturnsFriendlyMessage() = runBlocking {
        val registry = ToolRegistry(context)
        ReminderToolsRegistrar(context, registry)
        val outcome = registry.execute("list_reminders", emptyMap())
        assertFalse(outcome.isError)
        assertTrue(outcome.content.isNotBlank())
    }

    @Test
    fun execute_cancelUnknownReminderReturnsNotFound() = runBlocking {
        val registry = ToolRegistry(context)
        ReminderToolsRegistrar(context, registry)
        val outcome = registry.execute("cancel_reminder", mapOf("id" to "missing-123"))
        assertFalse(outcome.isError)
        assertTrue(outcome.content.contains("missing-123"))
    }
}
