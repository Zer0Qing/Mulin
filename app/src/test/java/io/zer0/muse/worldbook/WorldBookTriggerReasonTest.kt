package io.zer0.muse.worldbook

import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.muse.hook.PromptFinalizeEvent
import io.zer0.muse.transformer.TransformContext
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class WorldBookTriggerReasonTest {
    @Test
    fun entriesUseTheirOwnDepthInTheOriginalConversation() = runTest {
        val base = WorldBookEntryEntity(
            "late",
            "Late",
            """["Harbor"]""",
            "Late world book",
            priority = 90,
            injectTarget = "user",
            injectPosition = "at_depth",
            insertionDepth = 1,
        )
        val early = base.copy(id = "early", name = "Early", content = "Early world book", priority = 80, insertionDepth = 2)
        val dao = mockk<WorldBookDao>()
        coEvery { dao.getEnabled() } returns listOf(base, early)
        val result = WorldBookHook(WorldBookRepository(dao)).beforeFinalizePrompt(
            PromptFinalizeEvent(
                listOf(
                    UIMessage(role = MessageRole.USER, content = "Harbor one"),
                    UIMessage(role = MessageRole.USER, content = "Harbor two"),
                ),
                assistantId = null,
                sessionId = null,
                transformContext = TransformContext(),
            ),
        )
        assertEquals(
            listOf("Early world book", "Harbor one", "Late world book", "Harbor two"),
            result.preparedHistory.map { message ->
                message.content.lineSequence().firstOrNull { it.endsWith("world book") } ?: message.content
            },
        )
    }

    @Test
    fun portableBookPreservesRegexAndReportsInvalidRows() = runTest {
        val regex = WorldBookEntryEntity("regex", "Codes", """["A[0-9]{2,3}/B"]""", "Test note", isRegex = true, wholeWord = true)
        val scoped = regex.copy(id = "scoped", name = "Scoped", assistantId = "fixture")
        val dao = mockk<WorldBookDao>()
        coEvery { dao.getAll() } returns listOf(regex, scoped)
        val repository = WorldBookRepository(dao)
        val exported = repository.exportSillyTavernJson()
        val imported = repository.previewSillyTavernJson(exported)
        assertEquals(0, imported.skipped)
        assertEquals(
            WorldBookRepository.parseKeywords(regex.keywordsJson),
            WorldBookRepository.parseKeywords(imported.entries.first().keywordsJson),
        )
        assertTrue(imported.entries.first().wholeWord)
        assertTrue(imported.entries.first().isRegex)
        assertFalse(imported.entries.last().enabled)
        assertFalse(exported.contains("fixture"))

        val mixed = repository.previewSillyTavernJson(
            """{"entries":[{"key":["/a[0-9]{2,3}/i","Plain"],"content":"entry"},17,{"content":""}]}""",
        )
        assertEquals(2, mixed.skipped)
        val entry = mixed.entries.single()
        assertTrue(entry.isRegex)
        assertEquals(listOf(entry), repository.matchAgainst(listOf(entry), "A12"))
        assertEquals(listOf(entry), repository.matchAgainst(listOf(entry), "plain"))
        assertEquals(listOf("A[0-9]{2,3}", "B"), parseWorldBookKeywordInput("A[0-9]{2,3}\nB", regex = true))
        assertThrows(IllegalArgumentException::class.java) { repository.previewSillyTavernJson("""{"entries":0}""") }
    }

    @Test
    fun recordsOnlyReasonsForEntriesAdmittedByTheBudgetAndTheRoleScope() = runTest {
        val allowed = WorldBookEntryEntity(
            id = "allowed",
            name = "Harbor",
            keywordsJson = """["[Hh]arbor"]""",
            content = "Known reference",
            isRegex = true,
            scanDepth = 2,
            priority = 90,
            updatedAt = 12,
        )
        val overBudget = allowed.copy(id = "big", content = "a".repeat(6001), priority = 80)
        val otherRole = allowed.copy(id = "other", content = "Another role", assistantId = "someone-else")
        val outsideDepth = allowed.copy(id = "shallow", content = "Outside range", scanDepth = 1)
        val dao = mockk<WorldBookDao>()
        coEvery { dao.getEnabled() } returns listOf(otherRole, allowed, overBudget, outsideDepth)
        val repo = WorldBookRepository(dao)
        val result = WorldBookHook(repo).beforeFinalizePrompt(
            PromptFinalizeEvent(
                listOf(
                    UIMessage(role = MessageRole.USER, content = "Harbor in the dark"),
                    UIMessage(role = MessageRole.USER, content = "Tell me more"),
                ),
                assistantId = "selected",
                sessionId = null,
                transformContext = TransformContext(),
            ),
        )
        val text = result.preparedHistory.joinToString("\n") { it.content }
        assertTrue(text.contains("Known reference"))
        assertFalse(text.contains("Another role"))
        assertFalse(text.contains("Outside range"))
        assertEquals(mapOf("allowed" to WorldBookTriggerReason("[Hh]arbor", 2, true, 12)), repo.recentKeywordHits.value)
    }

    @Test
    fun oneFloorKeepsTheRealQuestionAndAllWorldBookRoles() = runTest {
        val settings = mockk<io.zer0.muse.data.SettingsRepository>()
        every { settings.floorLimiterEnabledFlow } returns flowOf(true)
        every { settings.floorLimitFlow } returns flowOf(1)
        val matching = WorldBookEntryEntity(
            "user",
            "User facts",
            """["Harbor"]""",
            "User context",
            injectTarget = "user",
            injectPosition = "append",
        )
        val dao = mockk<WorldBookDao>()
        coEvery { dao.getEnabled() } returns listOf(
            matching,
            matching.copy(id = "system", content = "System context", injectTarget = "system", injectPosition = "at_depth", insertionDepth = 1),
            matching.copy(id = "assistant", content = "Assistant context", injectTarget = "assistant", injectPosition = "append"),
            matching.copy(id = "old", keywordsJson = """["Docks"]""", content = "Trimmed context", scanDepth = 5),
        )
        val repository = WorldBookRepository(dao)
        val hooks = listOf(WorldBookHook(repository), io.zer0.muse.hook.FloorContextLimiterHook(settings))
        val question = UIMessage(role = MessageRole.USER, content = "What happens at the Harbor?")
        var event = PromptFinalizeEvent(
            listOf(UIMessage(role = MessageRole.USER, content = "Old Docks"), question),
            assistantId = null,
            sessionId = null,
            transformContext = TransformContext(),
        )
        for (hook in hooks.sortedByDescending { it.priority }) {
            event = event.copy(preparedHistory = hook.beforeFinalizePrompt(event).preparedHistory)
        }

        assertTrue(question in event.preparedHistory)
        assertTrue(event.preparedHistory.indexOf(question) < event.preparedHistory.indexOfFirst { it.content.contains("User context") })
        assertEquals(MessageRole.SYSTEM, event.preparedHistory.first { it.content.contains("System context") }.role)
        assertEquals(MessageRole.ASSISTANT, event.preparedHistory.first { it.content.contains("Assistant context") }.role)
        assertEquals(setOf("user", "system", "assistant"), repository.recentKeywordHits.value.keys)
    }
}
