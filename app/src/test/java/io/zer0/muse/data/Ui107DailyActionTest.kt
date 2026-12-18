package io.zer0.muse.data

import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.zer0.common.AppJson
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.agentbot.BotTaskEntity
import io.zer0.muse.data.agentbot.storedTaskSpace
import io.zer0.muse.tools.TodoTool
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Ui107DailyActionTest {
    private val userStatusSource = TodoTool.TodoStatusSource(TodoTool.TodoStatusSourceKind.USER)
    private val source = BriefingSource("session-a", "message-a", "space-a", "digest-a")
    private val entry = DailyBriefingRecord(
        date = "2026-12-14",
        text = "Check the third reading",
        feedKey = "entry-a",
        assistantId = "assistant-a",
        source = source,
    )

    @Test
    fun sameFeedActionSurvivesReadArchiveAndIssuePromotion() {
        val promoted = entry.copy(read = true, placement = BriefingPlacement.ARCHIVED, slotKey = "2026-12-14#1030")
        assertEquals(entry.ui107DailyActionId(), promoted.ui107DailyActionId())
        val firstIssue = entry.copy(feedKey = null, slotKey = "2026-12-14#1030")
        assertNotEquals(firstIssue.ui107DailyActionId(), firstIssue.copy(slotKey = "2026-12-14#1400").ui107DailyActionId())
    }

    @Test
    fun contentRevisionAndScopeCannotReuseTaskReceipt() {
        val task = BotTaskEntity(
            taskId = requireNotNull(entry.ui107DailyActionId()),
            botId = "assistant-a",
            originSessionId = source.sessionId,
            requestMessageId = source.messageId,
            scopedSkillSpaceId = storedTaskSpace(source.spaceId),
        )
        assertTrue(task.matchesUi107DailyAction(entry))
        assertFalse(task.matchesUi107DailyAction(entry.copy(assistantId = "assistant-b")))
        assertFalse(task.matchesUi107DailyAction(entry.copy(source = source.copy(contentDigest = "edited"))))
        assertFalse(task.matchesUi107DailyAction(entry.copy(source = source.copy(spaceId = "space-b"))))
        assertFalse(task.matchesUi107DailyAction(entry.copy(source = source.copy(sessionId = "session-b"))))
        assertFalse(task.matchesUi107DailyAction(entry.copy(text = "Check another reading")))
        assertNull(entry.copy(source = null).ui107DailyActionId())
    }

    @Test
    fun switchingSecondaryEvidenceInvalidatesThePlanIdentity() {
        val supporting = source.copy(messageId = "message-b")
        val article = BriefingArticle("Third reading", "Check the notes", supportingSources = listOf(supporting))
        val first = entry.copy(article = article)
        val second = first.copy(article = article.copy(supportingSources = listOf(supporting.copy(contentDigest = "new"))))
        assertNotEquals(first.ui107DailyActionId(), second.ui107DailyActionId())
    }

    @Test
    fun checkUpdatesTheChosenDuplicateWithoutLosingOtherItems() {
        val common = TodoTool.TodoItem("Measure", activeForm = "Measuring", status = "in_progress")
        val original = TodoTool.TodoList(listOf(common, common, TodoTool.TodoItem("Log")))
        val completed = requireNotNull(updateUi107DailyTodoList(original, original, 1, true))
        assertEquals(
            listOf(
                common,
                common.copy(status = "completed", statusSource = userStatusSource),
                original.todos.last(),
            ),
            completed.todos,
        )
        assertEquals(completed, updateUi107DailyTodoList(completed, completed, 1, true))
        assertEquals(
            common.copy(status = "pending", statusSource = userStatusSource),
            updateUi107DailyTodoList(completed, completed, 1, false)?.todos?.get(1),
        )
    }

    @Test
    fun statusChangeUsesUserSourceWithoutTouchingDuplicateTitleOrLegacyItems() {
        val taskSource = TodoTool.TodoStatusSource(
            kind = TodoTool.TodoStatusSourceKind.ASYNC_TASK,
            subjectId = "task-a",
            executionId = "run-a",
            eventId = "event-a",
        )
        val changed = TodoTool.TodoItem("Measure", "Measuring", "completed", taskSource)
        val duplicate = TodoTool.TodoItem(
            "Measure",
            "Measuring",
            "in_progress",
            TodoTool.TodoStatusSource(kind = TodoTool.TodoStatusSourceKind.ASYNC_JOB, subjectId = "job-b"),
        )
        val legacy = TodoTool.TodoItem("Log")
        val original = TodoTool.TodoList(listOf(changed, duplicate, legacy))

        val updated = requireNotNull(updateUi107DailyTodoList(original, original, 0, false))

        assertEquals(legacy, updated.todos[2])
        assertNull(updated.todos[2].statusSource)
        assertEquals(duplicate, updated.todos[1])
        assertEquals(
            changed.copy(status = "pending", statusSource = userStatusSource),
            updated.todos[0],
        )
    }

    @Test
    fun sameStatusCallbackDoesNotReplaceAsyncSource() {
        val taskSource = TodoTool.TodoStatusSource(
            kind = TodoTool.TodoStatusSourceKind.ASYNC_TASK,
            subjectId = "task-a",
            executionId = "run-a",
        )
        val original = TodoTool.TodoList(
            listOf(TodoTool.TodoItem("Measure", status = "pending", statusSource = taskSource)),
        )

        val unchanged = requireNotNull(updateUi107DailyTodoList(original, original, 0, false))

        assertEquals(original, unchanged)
        assertEquals(taskSource, unchanged.todos.single().statusSource)
    }

    @Test
    fun changedOrRemovedTodoCannotBeUpdatedFromAnOldSheet() {
        val old = TodoTool.TodoList(listOf(TodoTool.TodoItem("Measure"), TodoTool.TodoItem("Log")))
        assertNull(updateUi107DailyTodoList(TodoTool.TodoList(old.todos.reversed()), old, 0, true))
        assertNull(updateUi107DailyTodoList(TodoTool.TodoList(), old, 0, true))
        assertNull(updateUi107DailyTodoList(old, old, 9, true))
        val currentWithAsyncSource = old.copy(
            todos = listOf(
                old.todos[0].copy(
                    statusSource = TodoTool.TodoStatusSource(
                        kind = TodoTool.TodoStatusSourceKind.ASYNC_TASK,
                        subjectId = "task-a",
                    ),
                ),
                old.todos[1],
            ),
        )
        assertNull(updateUi107DailyTodoList(currentWithAsyncSource, old, 0, true))
    }

    @Test
    fun userSourceAdditionSerializesWithLegacyItemsUnchanged() {
        val legacy = TodoTool.TodoList(listOf(TodoTool.TodoItem("Measure"), TodoTool.TodoItem("Log")))
        val updated = requireNotNull(updateUi107DailyTodoList(legacy, legacy, 0, true))

        val restored = AppJson.decodeFromString(
            TodoTool.TodoList.serializer(),
            AppJson.encodeToString(TodoTool.TodoList.serializer(), updated),
        )

        assertEquals(updated, restored)
        assertEquals(userStatusSource, restored.todos[0].statusSource)
        assertNull(restored.todos[1].statusSource)
    }

    @Test
    fun authorizationRejectsHiddenDeletedReplacedOrCrossSpaceRecords() = runTest {
        val records = MutableStateFlow(listOf(entry))
        val space = MutableStateFlow(source.spaceId)
        val settings = mockk<SettingsRepository>()
        val conversations = mockk<BriefingConversations>()
        every { settings.dailyBriefingsFlow } returns records
        every { settings.currentSpaceIdFlow } returns space
        coEvery { conversations.canOpenSource(any()) } returns true
        val sources = Ui107DailyActionSources(settings, conversations)
        val generation = ProcessWriteGate.generation
        assertTrue(sources.isCurrent(entry, generation))
        records.value = listOf(entry.copy(placement = BriefingPlacement.HIDDEN))
        assertFalse(sources.isCurrent(entry, generation))
        records.value = emptyList()
        assertFalse(sources.isCurrent(entry, generation))
        records.value = listOf(entry.copy(source = source.copy(contentDigest = "edited")))
        assertFalse(sources.isCurrent(entry, generation))
        records.value = listOf(entry)
        space.value = "space-b"
        assertFalse(sources.isCurrent(entry, generation))
        space.value = source.spaceId
        coEvery { conversations.canOpenSource(any()) } returns false
        assertFalse(sources.isCurrent(entry, generation))
    }

    @Test
    fun confirmationRequiresACompleteBoundedPlan() {
        val plan = Ui107DailyActionPlan("Review readings", "Identify the gap", listOf("Check the latest note"), "Checklist")
        assertTrue(plan.isValid())
        assertFalse(plan.copy(steps = emptyList()).isValid())
        assertFalse(plan.copy(steps = List(13) { "Step" }).isValid())
        assertFalse(plan.copy(steps = listOf("x".repeat(DAILY_ACTION_STEP_LIMIT + 1))).isValid())
        assertFalse(plan.copy(deliverable = " ").isValid())
    }
}
