package io.zer0.muse.tools

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.data.assistant.AssistantDao
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class AssistantManagePersonaApprovalTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext<Context>()
        settingsChangeProposalLedger.clear()
    }

    @Test
    fun previewIsReadOnlyAndSafeThenApplyIsIdempotent() = runBlocking {
        val oldPrompt = "synthetic-persona-alpha"
        val newPrompt = "synthetic-persona-beta"
        val assistantId = "synthetic-assistant"
        val store = FakeAssistantStore(
            AssistantEntity(id = assistantId, name = "Synthetic Assistant", systemPrompt = oldPrompt),
        )
        val repository = AssistantRepository(store.dao, context)
        val registry = ToolRegistry(context)
        AssistantManageTools(repository).register(registry)
        val callId = "call-persona-apply"
        val execution = execution(callId = callId)

        val outcome = AssistantManageTools.preparePersonaUpdateApproval(
            repository,
            personaArgs(assistantId, newPrompt),
            callId,
            execution,
        )
        val proposal = requireNotNull(outcome as? SettingsProposalOutcome.Proposal)
        assertEquals(0, store.writes)
        assertEquals(oldPrompt, store.rows.getValue(assistantId).systemPrompt)
        assertTrue(proposal.summary.contains("Synthetic Assistant"))
        assertTrue(proposal.summary.contains(assistantId))
        assertFalse(proposal.summary.contains(oldPrompt))
        assertFalse(proposal.summary.contains(newPrompt))
        assertEquals(assistantId, proposal.proposal.requested["assistant_id"])
        assertFalse(proposal.proposal.changes.joinToString().contains(oldPrompt))
        assertFalse(proposal.proposal.changes.joinToString().contains(newPrompt))

        val redacted = AssistantManageTools.redactedApprovalArguments(
            mapOf("assistant_id" to assistantId, "system_prompt" to newPrompt),
        )
        assertEquals(assistantId, redacted["assistant_id"])
        assertFalse(redacted.toString().contains(newPrompt))
        val storedArguments = AssistantManageTools.redactedPersonaArgumentsForStorage(
            personaJson(assistantId, newPrompt),
        )
        assertTrue(storedArguments.contains(assistantId))
        assertFalse(storedArguments.contains(newPrompt))

        val first = registry.executeFromJson(
            AssistantManageTools.NAME_UPDATE_PERSONA,
            personaJson(assistantId, newPrompt),
            execution.copy(settingsChangeApproval = proposal.approval),
        )
        assertTrue(first.contains("\"ok\":true"))
        assertEquals(1, store.writes)
        assertEquals(newPrompt, store.rows.getValue(assistantId).systemPrompt)
        assertFalse(first.contains(newPrompt))

        val duplicate = registry.executeFromJson(
            AssistantManageTools.NAME_UPDATE_PERSONA,
            personaJson(assistantId, newPrompt),
            execution.copy(settingsChangeApproval = proposal.approval),
        )
        assertTrue(duplicate.contains("\"ok\":true"))
        assertEquals(1, store.writes)
        assertEquals(newPrompt, store.rows.getValue(assistantId).systemPrompt)

        store.rows[assistantId] = store.rows.getValue(assistantId).copy(systemPrompt = oldPrompt)
        val replay = registry.executeFromJson(
            AssistantManageTools.NAME_UPDATE_PERSONA,
            personaJson(assistantId, newPrompt),
            execution.copy(settingsChangeApproval = proposal.approval),
        )
        assertTrue(replay.contains("\"ok\":false"))
        assertEquals(oldPrompt, store.rows.getValue(assistantId).systemPrompt)
        assertEquals(1, store.writes)
    }

    @Test
    fun versionChangeInvalidatesTheOldConfirmation() = runBlocking {
        val oldPrompt = "synthetic-persona-alpha"
        val newPrompt = "synthetic-persona-beta"
        val changedPrompt = "synthetic-persona-gamma"
        val assistantId = "synthetic-assistant"
        val store = FakeAssistantStore(
            AssistantEntity(id = assistantId, name = "Synthetic Assistant", systemPrompt = oldPrompt),
        )
        val repository = AssistantRepository(store.dao, context)
        val registry = registeredRegistry(repository)
        val callId = "call-persona-stale"
        val execution = execution(callId = callId)
        val approved1 = approved(
            AssistantManageTools.preparePersonaUpdateApproval(
                repository,
                personaArgs(assistantId, newPrompt),
                callId,
                execution,
            ),
            execution,
        )
        store.rows[assistantId] = store.rows.getValue(assistantId).copy(systemPrompt = changedPrompt)

        val result = registry.executeFromJson(
            AssistantManageTools.NAME_UPDATE_PERSONA,
            personaJson(assistantId, newPrompt),
            approved1,
        )
        assertTrue(result.contains("\"ok\":false"))
        assertEquals(changedPrompt, store.rows.getValue(assistantId).systemPrompt)
        assertEquals(0, store.writes)
    }

    @Test
    fun targetChangeInvalidatesTheOldConfirmation() = runBlocking {
        val oldPrompt = "synthetic-persona-alpha"
        val newPrompt = "synthetic-persona-beta"
        val firstId = "synthetic-assistant-a"
        val secondId = "synthetic-assistant-b"
        val store = FakeAssistantStore(
            AssistantEntity(id = firstId, name = "Synthetic A", systemPrompt = oldPrompt),
        )
        store.rows[secondId] = AssistantEntity(id = secondId, name = "Synthetic B", systemPrompt = oldPrompt)
        val repository = AssistantRepository(store.dao, context)
        val registry = registeredRegistry(repository)
        val callId = "call-persona-target"
        val execution = execution(callId = callId)
        val approved1 = approved(
            AssistantManageTools.preparePersonaUpdateApproval(
                repository,
                personaArgs(firstId, newPrompt),
                callId,
                execution,
            ),
            execution,
        )

        val result = registry.executeFromJson(
            AssistantManageTools.NAME_UPDATE_PERSONA,
            personaJson(secondId, newPrompt),
            approved1,
        )
        assertTrue(result.contains("\"ok\":false"))
        assertEquals(oldPrompt, store.rows.getValue(secondId).systemPrompt)
        assertEquals(0, store.writes)
    }

    @Test
    fun targetRenameInvalidatesTheOldConfirmation() = runBlocking {
        val oldPrompt = "synthetic-persona-alpha"
        val newPrompt = "synthetic-persona-beta"
        val assistantId = "synthetic-assistant"
        val store = FakeAssistantStore(
            AssistantEntity(id = assistantId, name = "Synthetic Before", systemPrompt = oldPrompt),
        )
        val repository = AssistantRepository(store.dao, context)
        val registry = registeredRegistry(repository)
        val callId = "call-persona-rename"
        val execution = execution(callId = callId)
        val approved1 = approved(
            AssistantManageTools.preparePersonaUpdateApproval(
                repository,
                personaArgs(assistantId, newPrompt),
                callId,
                execution,
            ),
            execution,
        )
        store.rows[assistantId] = store.rows.getValue(assistantId).copy(name = "Synthetic After")

        val result = registry.executeFromJson(
            AssistantManageTools.NAME_UPDATE_PERSONA,
            personaJson(assistantId, newPrompt),
            approved1,
        )
        assertTrue(result.contains("\"ok\":false"))
        assertEquals(oldPrompt, store.rows.getValue(assistantId).systemPrompt)
        assertEquals(0, store.writes)
    }

    @Test
    fun sourceScopeAndPermissionChangesInvalidateTheOldConfirmation() = runBlocking {
        val oldPrompt = "synthetic-persona-alpha"
        val newPrompt = "synthetic-persona-beta"
        val assistantId = "synthetic-assistant"

        val store = FakeAssistantStore(
            AssistantEntity(id = assistantId, name = "Synthetic Assistant", systemPrompt = oldPrompt),
        )
        val repository = AssistantRepository(store.dao, context)
        val registry = registeredRegistry(repository)
        var permitted = true
        val callId = "call-persona-source"
        val execution = execution(callId = callId, mayExecute = { permitted })
        val approved1 = approved(
            AssistantManageTools.preparePersonaUpdateApproval(
                repository,
                personaArgs(assistantId, newPrompt),
                callId,
                execution,
            ),
            execution,
        )

        val changedSession = registry.executeFromJson(
            AssistantManageTools.NAME_UPDATE_PERSONA,
            personaJson(assistantId, newPrompt),
            approved1.copy(sessionId = "synthetic-session-other"),
        )
        assertTrue(changedSession.contains("\"ok\":false"))
        assertEquals(0, store.writes)

        val approved2 = approved(
            AssistantManageTools.preparePersonaUpdateApproval(
                repository,
                personaArgs(assistantId, newPrompt),
                callId,
                execution,
            ),
            execution,
        )
        val changedScope = registry.executeFromJson(
            AssistantManageTools.NAME_UPDATE_PERSONA,
            personaJson(assistantId, newPrompt),
            approved2.copy(scope = "main"),
        )
        assertTrue(changedScope.contains("\"ok\":false"))
        assertEquals(0, store.writes)

        val approved3 = approved(
            AssistantManageTools.preparePersonaUpdateApproval(
                repository,
                personaArgs(assistantId, newPrompt),
                callId,
                execution,
            ),
            execution,
        )
        permitted = false
        val revoked = registry.executeFromJson(
            AssistantManageTools.NAME_UPDATE_PERSONA,
            personaJson(assistantId, newPrompt),
            approved3,
        )
        assertTrue(revoked.contains("\"ok\":false"))
        assertEquals(oldPrompt, store.rows.getValue(assistantId).systemPrompt)
        assertEquals(0, store.writes)
    }

    @Test
    fun missingProposalCannotWriteAndNoChangeDoesNotWrite() = runBlocking {
        val oldPrompt = "synthetic-persona-alpha"
        val newPrompt = "synthetic-persona-beta"
        val assistantId = "synthetic-assistant"
        val store = FakeAssistantStore(
            AssistantEntity(id = assistantId, name = "Synthetic Assistant", systemPrompt = oldPrompt),
        )
        val repository = AssistantRepository(store.dao, context)
        val registry = registeredRegistry(repository)
        val execution = execution(callId = "call-persona-missing")

        val unconfirmed = registry.executeFromJson(
            AssistantManageTools.NAME_UPDATE_PERSONA,
            personaJson(assistantId, newPrompt),
            execution,
        )
        assertTrue(unconfirmed.startsWith("Error:"))
        assertTrue(unconfirmed.contains("\"ok\":false"))
        assertEquals(oldPrompt, store.rows.getValue(assistantId).systemPrompt)
        assertEquals(0, store.writes)

        val redactedPrompt = AssistantManageTools.redactedApprovalArguments(
            mapOf("system_prompt" to newPrompt),
        ).getValue("system_prompt").toString()
        val placeholderPreview = AssistantManageTools.preparePersonaUpdateApproval(
            repository,
            personaArgs(assistantId, redactedPrompt),
            "call-persona-placeholder",
            execution.copy(toolCallId = "call-persona-placeholder"),
        )
        assertTrue(placeholderPreview is SettingsProposalOutcome.Denied)
        val placeholder = registry.executeFromJson(
            AssistantManageTools.NAME_UPDATE_PERSONA,
            personaJson(assistantId, redactedPrompt),
            execution.copy(toolCallId = "call-persona-placeholder"),
        )
        assertTrue(placeholder.contains("\"ok\":false"))
        assertEquals(oldPrompt, store.rows.getValue(assistantId).systemPrompt)
        assertEquals(0, store.writes)

        val noChange = AssistantManageTools.preparePersonaUpdateApproval(
            repository,
            personaArgs(assistantId, oldPrompt),
            "call-persona-nochange",
            execution.copy(toolCallId = "call-persona-nochange"),
        )
        assertEquals(SettingsProposalOutcome.NoChange, noChange)
        val unchanged = registry.executeFromJson(
            AssistantManageTools.NAME_UPDATE_PERSONA,
            personaJson(assistantId, oldPrompt),
            execution.copy(toolCallId = "call-persona-nochange"),
        )
        assertTrue(unchanged.contains("\"ok\":true"))
        assertEquals(0, store.writes)
    }

    @Test
    fun conditionalWritePreservesUnrelatedFieldsAndRejectsLaterPersonaChanges() = runBlocking {
        val id = "fixture-assistant"
        val before = "fixture-before"
        val after = "fixture-after"
        val store = FakeAssistantStore(AssistantEntity(id = id, name = "Fixture", systemPrompt = before))
        val repository = AssistantRepository(store.dao, context)
        val registry = registeredRegistry(repository)
        val execution = execution("fixture-call")
        suspend fun preview(prompt: String): ToolExecutionContext = approved(
            AssistantManageTools.preparePersonaUpdateApproval(
                repository, personaArgs(id, prompt), execution.toolCallId, execution,
            ),
            execution,
        )
        val first = preview(after)
        store.beforeConditionalUpdate = {
            store.rows[id] = store.rows.getValue(id).copy(toolIdsJson = """["fixture-tool"]""")
        }
        val applied = registry.executeFromJson(AssistantManageTools.NAME_UPDATE_PERSONA, personaJson(id, after), first)
        assertTrue(applied.contains("\"ok\":true"))
        assertEquals("""["fixture-tool"]""", store.rows.getValue(id).toolIdsJson)
        val second = preview(before)
        store.beforeConditionalUpdate = {
            store.rows[id] = store.rows.getValue(id).copy(systemPrompt = "fixture-newer")
        }
        val rejected = registry.executeFromJson(AssistantManageTools.NAME_UPDATE_PERSONA, personaJson(id, before), second)
        assertTrue(rejected.contains("\"ok\":false"))
        assertEquals("fixture-newer", store.rows.getValue(id).systemPrompt)
        assertEquals(1, store.writes)
    }

    private fun approved(outcome: SettingsProposalOutcome, execution: ToolExecutionContext): ToolExecutionContext =
        execution.copy(settingsChangeApproval = requireNotNull(outcome as? SettingsProposalOutcome.Proposal).approval)

    private fun registeredRegistry(repository: AssistantRepository): ToolRegistry =
        ToolRegistry(context).also { AssistantManageTools(repository).register(it) }

    private fun execution(
        callId: String,
        mayExecute: (suspend () -> Boolean)? = null,
    ): ToolExecutionContext = ToolExecutionContext(
        scope = "assistant",
        spaceId = "synthetic-space",
        assistantId = "synthetic-caller",
        sessionId = "synthetic-session",
        toolCallId = callId,
        mayExecute = mayExecute,
    )

    private fun personaArgs(assistantId: String, prompt: String): Map<String, String> =
        mapOf("assistant_id" to assistantId, "system_prompt" to prompt)

    private fun personaJson(assistantId: String, prompt: String): String = buildJsonObject {
        put("assistant_id", assistantId)
        put("system_prompt", prompt)
    }.toString()

    private class FakeAssistantStore(initial: AssistantEntity) {
        val rows = linkedMapOf(initial.id to initial)
        var writes = 0
        var beforeConditionalUpdate: () -> Unit = {}

        val dao: AssistantDao = requireNotNull(
            Proxy.newProxyInstance(
                AssistantDao::class.java.classLoader,
                arrayOf(AssistantDao::class.java),
            ) { proxy, method, args ->
                when (method.name) {
                    "observeAll" -> flowOf(rows.values.toList())
                    "getById" -> rows[args?.get(0) as? String]
                    "upsert" -> {
                        val assistant = args?.get(0) as? AssistantEntity
                            ?: throw UnsupportedOperationException("AssistantDao.upsert requires an entity")
                        writes++
                        rows[assistant.id] = assistant
                        Unit
                    }
                    "updatePersonaIfCurrent" -> {
                        beforeConditionalUpdate()
                        val id = args?.get(0) as? String
                        val row = rows[id]
                        val replacement = args?.get(4) as? String
                        if (row == null || replacement == null || row.createdAt != args[1] ||
                            row.name != args[2] || row.systemPrompt != args[3] || row.updatedAt != args[5]
                        ) {
                            0
                        } else {
                            writes++
                            rows[row.id] = row.copy(systemPrompt = replacement, updatedAt = checkNotNull(args[6] as? Long))
                            1
                        }
                    }
                    "delete" -> Unit
                    "deleteById" -> Unit
                    "toString" -> "FakeAssistantDao"
                    "hashCode" -> System.identityHashCode(proxy)
                    "equals" -> proxy === args?.get(0)
                    else -> throw UnsupportedOperationException("Unexpected AssistantDao.${method.name}")
                }
            } as? AssistantDao,
        ) { "AssistantDao proxy was not created" }
    }
}
