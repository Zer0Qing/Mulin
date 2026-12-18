package io.zer0.muse.schedule

import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.groupchat.GroupChatEntity
import io.zer0.muse.data.schedule.ScheduledTaskEntity
import io.zer0.muse.data.schedule.explicitScheduledAssistantId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Ui107GroupScheduledTaskTest {
    private val target = GroupTaskBinding("group", 10L, "default", 20L)
    private val task = ScheduledTaskEntity(
        id = "task",
        name = "Task",
        prompt = "Summarize public decisions",
        assistantId = explicitScheduledAssistantId("default"),
        actionType = Ui107GroupScheduledTask.ACTION_TYPE,
        actionConfigJson = target.encode(),
    )

    @Test
    fun bindingRequiresExactGroupAndAssistantIdentity() {
        assertEquals(target, Ui107GroupScheduledTask.binding(task))
        assertNull(Ui107GroupScheduledTask.binding(task.copy(assistantId = "default")))
        assertNull(Ui107GroupScheduledTask.binding(task.copy(actionType = "ai_prompt")))
        val group = GroupChatEntity("group", "Group", memberIdsJson = "[]", createdAt = 10L)
        assertTrue(target.matches(group))
        assertFalse(target.matches(group.copy(createdAt = 11L)))
        val assistant = AssistantEntity("default", "Assistant", createdAt = 20L, allowGroupChat = true)
        assertTrue(target.matches(assistant))
        assertFalse(target.matches(assistant.copy(createdAt = 21L)))
        assertFalse(target.matches(assistant.copy(enabled = false)))
        assertFalse(target.matches(assistant.copy(allowGroupChat = false)))
    }

    @Test
    fun onlyPausedUnchainedModelTasksCanBeBoundAndResultsUseExecutionIdentity() {
        val ordinary = task.copy(actionType = "ai_prompt", enabled = false, actionConfigJson = "", nextTaskIdsJson = "[]")
        assertTrue(Ui107GroupScheduledTask.canBind(ordinary))
        assertFalse(Ui107GroupScheduledTask.canBind(ordinary.copy(enabled = true)))
        assertFalse(Ui107GroupScheduledTask.canBind(ordinary.copy(nextTaskIdsJson = "[\"other\"]")))
        assertFalse(Ui107GroupScheduledTask.canBind(ordinary.copy(dedicatedSessionId = "session")))
        assertFalse(Ui107GroupScheduledTask.canBind(ordinary.copy(conditionJson = """{"type":"contains"}""")))
        assertEquals("group-schedule:execution", Ui107GroupScheduledTask.resultMessageId("execution"))
        assertNotEquals(Ui107GroupScheduledTask.resultMessageId("execution"), Ui107GroupScheduledTask.resultMessageId("other"))
    }
}
