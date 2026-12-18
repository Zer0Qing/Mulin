package io.zer0.muse.ui.worldbook

import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.muse.ui.worldbook.WorldBookPreviewStatus.ALWAYS_ACTIVE
import io.zer0.muse.ui.worldbook.WorldBookPreviewStatus.DISABLED
import io.zer0.muse.ui.worldbook.WorldBookPreviewStatus.INVALID_REGEX
import io.zer0.muse.ui.worldbook.WorldBookPreviewStatus.MATCHED
import io.zer0.muse.ui.worldbook.WorldBookPreviewStatus.NEEDS_HISTORY
import io.zer0.muse.ui.worldbook.WorldBookPreviewStatus.NO_CONTENT
import io.zer0.muse.ui.worldbook.WorldBookPreviewStatus.NO_KEYWORDS
import io.zer0.muse.ui.worldbook.WorldBookPreviewStatus.NO_MATCH
import io.zer0.muse.worldbook.WorldBookDao
import io.zer0.muse.worldbook.WorldBookEntryEntity
import io.zer0.muse.worldbook.WorldBookRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WorldBookRulePreviewTest {
    private val dao = FixtureDao()
    private val repository = WorldBookRepository(dao)
    private val preview = WorldBookRulePreview(repository)

    @Test
    fun sampleUsesActualMatcherWithoutRecordingHits() = runBlocking {
        val rules = listOf(
            rule("strict").copy(caseSensitive = true),
            rule("whole", keys = "[\"dock\"]").copy(wholeWord = true),
            rule("cjk", keys = "[\"港口\"]").copy(wholeWord = true),
            rule("regex", keys = "[\"A[0-9]{2,3}/B\"]").copy(isRegex = true),
            rule("always", keys = "[]").copy(alwaysActive = true),
            rule("earlier", keys = "[\"earlier\"]"),
        )
        dao.enabled = rules
        repository.recordKeywordHits(repository.getKeywordHits(listOf(userMessage("earlier")), null))
        val actualPrevious = repository.recentKeywordHits.value
        assertEquals(setOf("earlier"), actualPrevious.keys)
        val readsBefore = dao.enabledReads
        val sample = "HARBOR near docks, 新港口区 and a42/b"
        val statuses = preview.evaluate(rules, null, sample).associate { it.id to it.status }
        assertEquals(
            mapOf(
                "strict" to NO_MATCH,
                "whole" to NO_MATCH,
                "cjk" to MATCHED,
                "regex" to MATCHED,
                "always" to ALWAYS_ACTIVE,
                "earlier" to NO_MATCH,
            ),
            statuses,
        )
        assertEquals(readsBefore, dao.enabledReads)
        assertEquals(actualPrevious, repository.recentKeywordHits.value)
        val liveIds = repository.getKeywordHits(listOf(userMessage(sample)), null).map { it.entry.id }.toSet()
        assertEquals(statuses.filterValues { it == MATCHED }.keys, liveIds)
    }

    @Test
    fun sameNamesStaySeparateAndSwitchingAssistantHidesForeignRules() = runBlocking {
        val rules = listOf(
            rule("global"),
            rule("a", assistantId = "assistant-a").copy(enabled = false),
            rule("b", assistantId = "assistant-b", name = "Private B").copy(content = "Private context"),
            rule("c", assistantId = "assistant-b"),
        )
        dao.enabled = rules.filter { it.enabled }
        val scopeA = preview.evaluate(rules, "assistant-a", "harbor")
        assertEquals(listOf("global", "a"), scopeA.map { it.id })
        assertEquals(listOf("Harbor", "Harbor"), scopeA.map { it.name })
        assertEquals(listOf(MATCHED, DISABLED), scopeA.map { it.status })
        assertFalse(scopeA.toString().contains("Private"))
        val scopeB = preview.evaluate(rules, "assistant-b", "harbor")
        assertEquals(listOf("global", "b", "c"), scopeB.map { it.id })
        assertEquals(listOf(false, true, true), scopeB.map { it.assistantSpecific })
        assertFalse(scopeB.toString().contains("Private context"))
        assertEquals(listOf("global"), preview.evaluate(rules, null, "harbor").map { it.id })
        val liveB = repository.getKeywordHits(listOf(userMessage("harbor")), "assistant-b")
        assertEquals(liveB.map { it.entry.id }.toSet(), scopeB.map { it.id }.toSet())
    }

    @Test
    fun unavailableConditionsGiveSpecificReasonsWhileHistoryStaysUnknown() = runBlocking {
        val rules = listOf(
            rule("disabled").copy(enabled = false, alwaysActive = true),
            rule("empty").copy(alwaysActive = true, content = " "),
            rule("missing-keys", keys = "[]").copy(scanDepth = 4),
            rule("invalid", keys = "[\"[\"]").copy(isRegex = true),
            rule("history", keys = "[\"old port\"]").copy(scanDepth = 2),
            rule("sample").copy(scanDepth = 6),
            rule("shallow", keys = "[\"old port\"]").copy(scanDepth = 0),
        )
        val statuses = preview.evaluate(rules, null, "harbor").associate { it.id to it.status }
        assertEquals(
            mapOf(
                "disabled" to DISABLED,
                "empty" to NO_CONTENT,
                "missing-keys" to NO_KEYWORDS,
                "invalid" to INVALID_REGEX,
                "history" to NEEDS_HISTORY,
                "sample" to MATCHED,
                "shallow" to NO_MATCH,
            ),
            statuses,
        )
        dao.enabled = rules.filter { it.id in setOf("history", "sample", "shallow") }
        val live = repository.getKeywordHits(listOf(userMessage("old port"), userMessage("harbor")), null)
        assertEquals(mapOf("history" to 2, "sample" to 1), live.associate { it.entry.id to it.reason.messageOffset })
        assertTrue(preview.evaluate(rules, null, "   ").isEmpty())
    }

    @Test
    fun sameQuestionReflectsRuleEditsAndComparisonResetsWhenInputChanges() {
        val original = rule("edited", assistantId = "assistant-a")
        val sample = "harbor"
        val before = preview.evaluate(listOf(original), "assistant-a", sample).associate { it.id to it.status }
        val input = WorldBookPreviewInput(sample, "assistant-a", submitted = true, baseline = before)
        val changed = original.copy(keywordsJson = "[\"bridge\"]", updatedAt = original.updatedAt + 1)
        assertEquals(MATCHED, input.baseline?.get(changed.id))
        assertEquals(NO_MATCH, preview.evaluate(listOf(changed), input.assistantId, input.question).single().status)
        assertFalse(input.previousRulesOutsideScope(mapOf(changed.id to NO_MATCH)))
        val reassigned = preview.evaluate(listOf(changed.copy(assistantId = "assistant-b")), input.assistantId, input.question)
        assertTrue(reassigned.isEmpty())
        assertTrue(input.previousRulesOutsideScope(reassigned.associate { it.id to it.status }))
        val switched = input.selectAssistant("assistant-b")
        assertEquals(sample, switched.question)
        assertNull(switched.baseline)
        assertNull(input.editQuestion("bridge").baseline)
        assertFalse(input.editQuestion("bridge").submitted)
    }

    @Test
    fun externalProbabilityIsNotAnActiveConditionInStoredWorldBookRules() = runBlocking {
        val imported = repository.previewSillyTavernJson(
            """{"entries":[
                {"comment":"zero","key":["harbor"],"content":"A","probability":0,"useProbability":true},
                {"comment":"full","key":["harbor"],"content":"B","probability":100,"useProbability":true}
            ]}""",
        )
        assertEquals(0, imported.skipped)
        assertEquals(
            mapOf("zero" to MATCHED, "full" to MATCHED),
            preview.evaluate(imported.entries, null, "harbor").associate { it.name to it.status },
        )
        dao.enabled = imported.entries
        assertEquals(
            setOf("zero", "full"),
            repository.getKeywordHits(listOf(userMessage("harbor")), null).map { it.entry.name }.toSet(),
        )
    }

    private fun userMessage(content: String) = UIMessage(role = MessageRole.USER, content = content)

    private fun rule(id: String, assistantId: String? = null, keys: String = "[\"harbor\"]", name: String = "Harbor") =
        WorldBookEntryEntity(id, name, keywordsJson = keys, content = "Fixture", assistantId = assistantId, scanDepth = 1)

    private class FixtureDao : WorldBookDao {
        var enabled = emptyList<WorldBookEntryEntity>()
        var enabledReads = 0

        override suspend fun getEnabled(): List<WorldBookEntryEntity> {
            enabledReads++
            return enabled
        }

        override fun observeAll(): Flow<List<WorldBookEntryEntity>> = unexpected()
        override fun observeEnabled(): Flow<List<WorldBookEntryEntity>> = unexpected()
        override suspend fun getAlwaysActive(assistantId: String?): List<WorldBookEntryEntity> = unexpected()
        override suspend fun getById(id: String): WorldBookEntryEntity? = unexpected()
        override suspend fun getAll(): List<WorldBookEntryEntity> = unexpected()
        override suspend fun upsert(entity: WorldBookEntryEntity) = unexpected()
        override suspend fun delete(entity: WorldBookEntryEntity) = unexpected()
        override suspend fun deleteById(id: String) = unexpected()
        override suspend fun insertAll(entities: List<WorldBookEntryEntity>): List<Long> = unexpected()
        override suspend fun deleteAll() = unexpected()

        private fun unexpected(): Nothing = error("Unexpected DAO call")
    }
}
