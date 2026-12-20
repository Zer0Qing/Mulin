package io.zer0.muse.data.assistant

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.zer0.ai.core.MessageRole
import io.zer0.common.ProcessWriteGate
import io.zer0.memory.runtime.ConversationMemoryAuthorization
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.tools.AgentCapability
import io.zer0.muse.transformer.RegexTransformer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class AssistantRoleRevisionTest {
    private lateinit var db: MuseDb
    private lateinit var repo: AssistantRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val directExecutor = Executor(Runnable::run)
        db = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java)
            .setQueryExecutor(directExecutor)
            .setTransactionExecutor(directExecutor)
            .allowMainThreadQueries()
            .build()
        repo = AssistantRepository(db.assistantDao(), context, database = db)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun restoresOnlyProfileAndKeepsUndoVersion() = runBlocking {
        repo.upsert(AssistantEntity(id = "role", name = "Old", personaDefinition = "Cartographer"))
        repo.update("role") { it.copy(name = "New", personaDefinition = "Explorer") }
        repo.update("role") { it.copy(modelId = "model", toolIdsJson = "[\"keep\"]") }
        val revision = repo.observeRoleRevisions("role").first().single()
        val current = requireNotNull(repo.getById("role"))
        assertTrue(repo.restoreRoleRevision("role", revision.id, current.roleProfile(), ProcessWriteGate.generation))
        val restored = requireNotNull(repo.getById("role"))
        assertEquals("Old", restored.name)
        assertEquals("Cartographer", restored.personaDefinition)
        assertEquals("model", restored.modelId)
        assertEquals("[\"keep\"]", restored.toolIdsJson)
        assertEquals(2, repo.observeRoleRevisions("role").first().size)
        db.assistantDao().insertAll(listOf(restored.copy(modelId = "imported")))
        assertEquals(2, repo.observeRoleRevisions("role").first().size)
        db.assistantDao().deleteById("role")
        assertTrue(repo.observeRoleRevisions("role").first().isEmpty())
    }

    @Test
    fun rejectsStaleSelectionAndOtherAssistantsRevision() = runBlocking {
        repo.upsert(AssistantEntity(id = "first", name = "Original"))
        repo.update("first") { it.copy(name = "Edited") }
        val revision = repo.observeRoleRevisions("first").first().single()
        val expected = requireNotNull(repo.getById("first")).roleProfile()
        val generation = ProcessWriteGate.generation
        repo.update("first") { it.copy(personaDefinition = "Concurrent edit") }
        assertFalse(repo.restoreRoleRevision("first", revision.id, expected, generation))
        repo.upsert(AssistantEntity(id = "other", name = "Other"))
        val other = requireNotNull(repo.getById("other"))
        assertFalse(repo.restoreRoleRevision("other", revision.id, other.roleProfile(), generation))
        assertEquals("Concurrent edit", repo.getById("first")?.personaDefinition)
    }

    @Test
    fun replacingAvatarPreservesSharedFileAndRejectsAStaleSelection() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val directory = File(context.filesDir, "avatars").apply { mkdirs() }
        val image = File(directory, "assistant_shared_fixture.png").apply { writeText("shared image fixture") }
        try {
            val generation = ProcessWriteGate.generation
            val source = AssistantEntity(id = "source", name = "Source", avatarImageUrl = image.absolutePath)
            repo.upsert(source)
            repo.cloneAssistant("source", "clone") { "$it copy" }
            assertEquals(image.absolutePath, repo.getById("clone")?.avatarImageUrl)
            repo.update("clone") { it.copy(avatarImageUrl = Uri.fromFile(image).toString()) }
            repo.update("source") { it.copy(modelId = "chosen-model") }

            assertTrue(repo.setAvatarIfCurrent("source", image.absolutePath, "", generation))
            assertFalse(repo.setAvatarIfCurrent("source", image.absolutePath, "/obsolete.png", generation))
            assertEquals("chosen-model", repo.getById("source")?.modelId)
            repo.discardUnreferencedAvatar(image.absolutePath)
            assertTrue(image.isFile)

            val clone = requireNotNull(repo.getById("clone"))
            assertTrue(repo.setAvatarIfCurrent("clone", clone.avatarImageUrl, "", generation))
            repo.discardUnreferencedAvatar(image.absolutePath)
            assertFalse(image.exists())
        } finally {
            image.delete()
        }
    }

    @Test
    fun savesEditedFieldsTogetherAndKeepsConcurrentModelSelection() = runBlocking {
        repo.upsert(AssistantEntity(id = "role", name = "Original", systemPrompt = "Original system prompt"))
        repo.update("role") { it.copy(modelId = "chosen-model") }
        val changes = listOf(
            AssistantTextChange(AssistantTextField.NAME, "Original", "New name"),
            AssistantTextChange(AssistantTextField.SYSTEM_PROMPT, "Original system prompt", "New system prompt"),
            AssistantTextChange(AssistantTextField.TOP_P, "", "0,8"),
        )

        assertTrue(repo.saveTextChanges("role", changes, ProcessWriteGate.generation))
        val saved = requireNotNull(repo.getById("role"))
        assertEquals("New name", saved.name)
        assertEquals("New system prompt", saved.systemPrompt)
        assertEquals(0.8f, saved.topP)
        assertEquals("chosen-model", saved.modelId)
        assertEquals(1, repo.observeRoleRevisions("role").first().size)
    }

    @Test
    fun rejectsAnInvalidFieldWithoutApplyingTheRestOfTheDraft() = runBlocking {
        val original = AssistantEntity(id = "role", name = "Original")
        repo.upsert(original)
        val changes = listOf(
            AssistantTextChange(AssistantTextField.NAME, original.name, "New name"),
            AssistantTextChange(AssistantTextField.MAX_TOKENS, "", "-20"),
        )

        assertFalse(repo.saveTextChanges(original.id, changes, ProcessWriteGate.generation))
        assertEquals(original, repo.getById(original.id))
        assertTrue(repo.observeRoleRevisions(original.id).first().isEmpty())
    }

    @Test
    fun rejectsStaleTextDraftsAfterAFieldChangeOrRestore() = runBlocking {
        val original = AssistantEntity(id = "role", name = "Original")
        repo.upsert(original)
        val generation = ProcessWriteGate.generation
        repo.update(original.id) { it.copy(name = "Other name") }
        val oldName = AssistantTextChange(AssistantTextField.NAME, original.name, "Draft name")
        assertFalse(repo.saveTextChanges(original.id, listOf(oldName), generation))
        assertEquals("Other name", repo.getById(original.id)?.name)

        assertTrue(ProcessWriteGate.begin())
        ProcessWriteGate.end()
        val summary = AssistantTextChange(AssistantTextField.SUMMARY, "", "Old draft")
        assertFalse(repo.saveTextChanges(original.id, listOf(summary), generation))
        assertEquals(original.summary, repo.getById(original.id)?.summary)
    }

    @Test
    fun savesPresetMessagesWithLowercaseRolesAndReadsThemInChat() = runBlocking {
        val original = AssistantEntity(id = "role", name = "Original")
        repo.upsert(original)
        val invalid = AssistantTextChange(AssistantTextField.PRESET_MESSAGES, original.presetMessagesJson, "{}")
        val draft = """[{"role":"user","content":"Open the conversation"}]"""
        assertFalse(repo.saveTextChanges(original.id, listOf(invalid), ProcessWriteGate.generation))
        assertTrue(repo.saveTextChanges(original.id, listOf(invalid.copy(draft = draft)), ProcessWriteGate.generation))
        val saved = requireNotNull(repo.getById(original.id))
        assertEquals(draft, saved.presetMessagesJson)
        val message = repo.parsePresetMessages(saved).single()
        assertEquals(MessageRole.USER, message.role)
        assertEquals("Open the conversation", message.content)
    }

    @Test
    fun validatesCustomRequestFieldsAndEscapesTags() = runBlocking {
        val original = AssistantEntity(id = "role", name = "Original")
        repo.upsert(original)
        val headers = AssistantTextChange(AssistantTextField.HEADERS, original.customHeadersJson, """{"X-Trace":123}""")
        val body = AssistantTextChange(AssistantTextField.BODY, original.customBodiesJson, "[]")
        val tags = AssistantTextChange(AssistantTextField.TAGS, original.tagsJson, "quoted \"tag\"，slash\\tag")
        val generation = ProcessWriteGate.generation
        assertFalse(repo.saveTextChanges(original.id, listOf(headers), generation))
        assertFalse(repo.saveTextChanges(original.id, listOf(body), generation))
        assertTrue(repo.saveTextChanges(original.id, listOf(tags), generation))
        val saved = requireNotNull(repo.getById(original.id))
        assertEquals(listOf("quoted \"tag\"", "slash\\tag"), repo.parseTags(saved))
    }

    @Test
    fun savesConcurrentRegexEditsAgainstTheCurrentRuleList() = runBlocking {
        val original = AssistantEntity(id = "role", name = "Original")
        repo.upsert(original)
        val generation = ProcessWriteGate.generation
        val first = AssistantRegex(id = "first", findRegex = "first")
        val second = AssistantRegex(id = "second", findRegex = "second")
        val outcomes = listOf(first, second).map { rule ->
            async(Dispatchers.Default) { repo.editRegexRule(original.id, AssistantRegexEdit.Add(rule), generation) }
        }.awaitAll()

        assertEquals(listOf(AssistantRegexWrite.SAVED, AssistantRegexWrite.SAVED), outcomes)
        assertEquals(setOf(first, second), RegexTransformer.parseRules(requireNotNull(repo.getById(original.id))).toSet())
        assertTrue(ProcessWriteGate.begin())
        ProcessWriteGate.end()
        assertEquals(AssistantRegexWrite.STALE, repo.editRegexRule(original.id, AssistantRegexEdit.Delete(first), generation))
        assertEquals(setOf(first, second), RegexTransformer.parseRules(requireNotNull(repo.getById(original.id))).toSet())
    }

    @Test
    fun capabilityEditsMergeAgainstTheCurrentRowAndRejectAStaleRestoreGeneration() = runBlocking {
        val original = AssistantEntity("role", "Original", capabilitiesJson = AgentCapability.toJson(listOf("code")))
        repo.upsert(original)
        val generation = ProcessWriteGate.generation
        val before = AgentCapability.fromEntity(original)
        val save = listOf(listOf("海图校核"), listOf("code", "合同归档")).map { draft ->
            async(Dispatchers.Default) { repo.saveCapabilityLabels(original.id, before, draft, generation) }
        }.awaitAll()

        assertEquals(listOf(true, true), save)
        assertEquals(setOf("海图校核", "合同归档"), AgentCapability.fromEntity(requireNotNull(repo.getById(original.id))).toSet())
        assertTrue(ProcessWriteGate.begin())
        ProcessWriteGate.end()
        assertFalse(repo.saveCapabilityLabels(original.id, before, listOf("code", "legacy"), generation))
        repo.update(original.id) { it.copy(capabilitiesJson = "{}") }
        assertFalse(repo.saveCapabilityLabels(original.id, before, listOf("code", "unsafe"), ProcessWriteGate.generation))
        assertEquals("{}", repo.getById(original.id)?.capabilitiesJson)
    }

    @Test
    fun targetTicketsExpireOnAvailabilityAndIdentityChangesOnly() = runBlocking {
        val initial = AssistantEntity(id = "briefing-owner", name = "Fixture", createdAt = 100L, memoryPolicyChangedAt = 7L)
        repo.upsert(initial)
        val unrelated = checkNotNull(ConversationMemoryAuthorization.capture("other-assistant"))
        val first = checkNotNull(ConversationMemoryAuthorization.capture(initial.id))
        repo.setEnabled(initial.id, false)
        repo.setEnabled(initial.id, true)
        assertFalse(first.isCurrent())
        val second = checkNotNull(ConversationMemoryAuthorization.capture(initial.id))
        repo.upsert(initial.copy(enabled = false))
        repo.upsert(initial)
        assertFalse(second.isCurrent())
        val third = checkNotNull(ConversationMemoryAuthorization.capture(initial.id))
        repo.upsert(initial.copy(createdAt = 200L))
        assertFalse(third.isCurrent())
        val fourth = checkNotNull(ConversationMemoryAuthorization.capture(initial.id))
        repo.update(initial.id) { it.copy(sortIndex = 9) }
        assertTrue(fourth.isCurrent())
        assertTrue(unrelated.isCurrent())
        assertEquals(7L, checkNotNull(repo.getById(initial.id)).memoryPolicyChangedAt)
    }
}
