package io.zer0.muse.tools

import android.app.Activity
import android.app.Application
import android.content.Context
import io.mockk.every
import io.mockk.mockk
import io.zer0.memory.ticker.MemoryConfig
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.audit.AuditLogger
import io.zer0.muse.data.plugin.PluginScheduleVisibility
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class SettingsGuardRegistryTest {
    private lateinit var activity: Activity
    private lateinit var settings: SettingsRepository
    private lateinit var registry: ToolRegistry
    private lateinit var toolContext: Context

    @Before
    fun setUp() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        settings = SettingsRepository(app, mockk<AuditLogger>(relaxed = true))
        settings.awaitStartupWork()
        activity = Activity()
        PluginScheduleVisibility.onActivityStarted(activity)
        toolContext = mockk<Context>(relaxed = true)
        every { toolContext.applicationContext } returns toolContext
        every { toolContext.getString(R.string.hana_setting_confirmation_required) } returns "confirm again"
        every { toolContext.getString(R.string.hana_setting_stale) } returns "settings changed"
        every { toolContext.getString(R.string.hana_setting_args_changed) } returns "request changed"
        registry = ToolRegistry(app)
        MemoryConfigTool.register(registry, toolContext, settings)
        AppUiVisibilityTool.register(registry, toolContext, settings)
        settingsChangeProposalLedger.clear()
    }

    @After
    fun tearDown() {
        if (::activity.isInitialized) PluginScheduleVisibility.onActivityStopped(activity)
        settingsChangeProposalLedger.clear()
    }

    @Test
    fun memoryNoChangeCannotAuthorizeLaterWriteButLegacyPatchStillWorks() = runBlocking {
        val before = MemoryConfig(tokenBudget = 2500, hitBonus = 9f)
        settings.saveMemoryConfig(before)
        val caller = caller("memory-no-change")
        assertEquals(SettingsProposalOutcome.NoChange, memoryPreview(caller, "2500"))
        settings.saveMemoryConfig(before.copy(tokenBudget = 2700))

        assertTrue(memoryWrite(caller, "2500").startsWith("Error:"))
        val direct = registry.execute(MemoryConfigTool.NAME_SET, mapOf("token_budget" to "2500"), caller)
        assertTrue(direct.isError)
        assertEquals(before.copy(tokenBudget = 2700), settings.getMemoryConfig())
        assertTrue(MemoryConfigTool.set(mapOf("token_budget" to "2500"), settings).startsWith("OK:"))
        assertEquals(before, settings.getMemoryConfig())
    }

    @Test
    fun memoryEvictionArgChangeAndReplayCannotWrite() = runBlocking {
        val before = MemoryConfig(hitBonus = 9f)
        settings.saveMemoryConfig(before)
        val caller = caller("memory-replay")
        val evicted = memoryPreview(caller, "3000").approved(caller)
        repeat(64) { memoryPreview(caller("extra-$it"), "3000") }
        assertTrue(memoryWrite(evicted, "3000").startsWith("Error:"))

        val mismatched = memoryPreview(caller, "3000").approved(caller)
        assertTrue(memoryWrite(mismatched, "3100").startsWith("Error:"))
        assertTrue(memoryWrite(mismatched, "3000").startsWith("Error:"))
        assertEquals(before, settings.getMemoryConfig())

        val approved = memoryPreview(caller, "3000").approved(caller)
        assertTrue(memoryWrite(approved, "3000").startsWith("OK:"))
        assertEquals(before.copy(tokenBudget = 3000), settings.getMemoryConfig())
        settings.saveMemoryConfig(before)
        assertTrue(memoryWrite(approved, "3000").startsWith("Error:"))
        assertEquals(before, settings.getMemoryConfig())
    }

    @Test
    fun memoryRechecksVersionIncludingOriginallyUnchangedRequestedField() = runBlocking {
        val before = MemoryConfig()
        settings.saveMemoryConfig(before)
        val caller = caller("memory-partial")
        val request = mapOf("token_budget" to "3000", "hit_bonus" to "5")
        val plan = MemoryConfigTool.prepareApproval(toolContext, request, settings, caller.toolCallId, caller)
        val preview = requireNotNull(plan as? SettingsProposalOutcome.Proposal)
        assertEquals(listOf("token_budget"), preview.proposal.compatibilityRows().map { it["field"] })
        settings.saveMemoryConfig(before.copy(hitBonus = 9f))
        val result = registry.executeFromJson(
            MemoryConfigTool.NAME_SET, """{"token_budget":3000,"hit_bonus":5}""", plan.approved(caller),
        )
        assertTrue(result.startsWith("Error:"))
        assertEquals(before.copy(hitBonus = 9f), settings.getMemoryConfig())
    }

    @Test
    fun memoryWritesFromTheSameVersionCannotOverwriteEachOther() = runBlocking {
        val before = MemoryConfig()
        settings.saveMemoryConfig(before)
        val a = caller("memory-race")
        val b = a.copy(assistantId = "fixture-other")
        val approvedA = memoryPreview(a, "3000").approved(a)
        val requestB = mapOf("hit_bonus" to "9")
        val approvedB = MemoryConfigTool.registeredApprovalPreview(requestB, b.toolCallId, b).approved(b)

        val first = async { memoryWrite(approvedA, "3000") }
        val second = async { registry.executeFromJson(MemoryConfigTool.NAME_SET, """{"hit_bonus":9}""", approvedB) }
        val results = listOf(first.await(), second.await())
        assertEquals(1, results.count { it.startsWith("OK:") })
        assertEquals(1, results.count { it.startsWith("Error:") })
        val expected = if (results[0].startsWith("OK:")) before.copy(tokenBudget = 3000) else before.copy(hitBonus = 9f)
        assertEquals(expected, settings.getMemoryConfig())
    }

    @Test
    fun uiNoChangeAndOldVisibilityGrantCannotAuthorizeALaterWrite() = runBlocking {
        val caller = caller("ui-no-change")
        val change = AppUiVisibilityTool.Change("user_avatar", true)
        settings.updateChatPreferences { it.copy(showUserAvatar = true) }
        assertEquals(SettingsProposalOutcome.NoChange, uiPreview(caller, change))
        settings.updateChatPreferences { it.copy(showUserAvatar = false) }

        val oldGrant = caller.copy(appUiVisibility = AppUiVisibilityAccess({ true }, change))
        assertTrue(uiWrite(oldGrant, change).startsWith("Error:"))
        assertFalse(settings.getChatPreferences().showUserAvatar)
    }

    @Test
    fun uiUsesItsOwnApprovalAndRejectsResourceAba() = runBlocking {
        settings.updateChatPreferences { it.copy(showUserAvatar = false, showAssistantName = false) }
        val a = caller("ui-shared")
        val b = a.copy(assistantId = "fixture-other")
        val change = AppUiVisibilityTool.Change("user_avatar", true)
        val grant = AppUiVisibilityAccess({ true }, change)
        val approvalA = uiPreview(a, change)
        val approvalB = uiPreview(b, change)
        assertTrue(uiWrite(approvalA.approved(b).copy(appUiVisibility = grant), change).startsWith("Error:"))
        requireNotNull(approvalB as? SettingsProposalOutcome.Proposal).discard()
        val approved = approvalA.approved(a).copy(appUiVisibility = grant)
        settings.updateChatPreferences { it.copy(showUserAvatar = true) }
        settings.updateChatPreferences { it.copy(showUserAvatar = false) }

        assertTrue(uiWrite(approved, change).startsWith("Error:"))
        assertFalse(settings.getChatPreferences().showUserAvatar)
        val fresh = uiPreview(a, change).approved(a).copy(appUiVisibility = grant)
        assertFalse(uiWrite(fresh, change).startsWith("Error:"))
        assertTrue(settings.getChatPreferences().showUserAvatar)
        assertFalse(settings.getChatPreferences().showAssistantName)
    }

    @Test
    fun glassAvailabilityChangeRequiresAnotherConfirmation() = runBlocking {
        val caller = caller("ui-glass")
        val change = AppUiVisibilityTool.Change("liquid_glass", true)
        settings.saveHighContrast(false)
        settings.appearance.saveLiquidGlassMode("off")
        val approved = uiPreview(caller, change).approved(caller).copy(
            appUiVisibility = AppUiVisibilityAccess({ true }, change),
        )
        settings.saveHighContrast(true)

        assertEquals("Error: settings changed", uiWrite(approved, change))
        assertFalse(settings.liquidGlassFlow.first().enabled)
    }

    @Test
    fun uiCommitBlocksConcurrentSettingsWriteAndRechecksRevokedPermission() = runBlocking {
        withTimeout(5_000L) {
            val caller = caller("ui-race")
            val change = AppUiVisibilityTool.Change("user_avatar", true)
            val grant = AppUiVisibilityAccess({ true }, change)
            settings.updateChatPreferences { it.copy(showUserAvatar = false, showAssistantName = false) }
            val beforeCommit = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            var checks = 0
            val preview = uiPreview(caller, change)
            val ready = preview.approved(caller).copy(
                appUiVisibility = grant,
                mayExecute = {
                    if (++checks == 1) {
                        true
                    } else {
                        beforeCommit.complete(Unit)
                        release.await()
                        false
                    }
                },
            )
            val write = async { uiWrite(ready, change) }
            beforeCommit.await()
            val unrelated = async(start = CoroutineStart.UNDISPATCHED) {
                settings.updateChatPreferences { it.copy(showAssistantName = true) }
            }
            assertFalse(unrelated.isCompleted)
            release.complete(Unit)
            assertTrue(write.await().startsWith("Error:"))
            unrelated.await()
            assertFalse(settings.getChatPreferences().showUserAvatar)
            assertTrue(settings.getChatPreferences().showAssistantName)
        }
    }

    @Test
    fun nestedLocalWriteReusesTheSameStoreLock() = runBlocking {
        withTimeout(5_000L) {
            settings.withExclusiveLocalWrites {
                settings.withExclusiveLocalWrites {
                    settings.saveMemoryConfig(MemoryConfig(tokenBudget = 2500))
                }
            }
            assertEquals(2500, settings.getMemoryConfig().tokenBudget)
        }
    }

    @Test
    fun withdrawalAtTheCommitCheckCannotWrite() = runBlocking {
        val actor = caller("cancel-at-commit")
        val initial = MemoryConfig(tokenBudget = 2500)
        settings.saveMemoryConfig(initial)
        val approved = memoryPreview(actor, "3000").approved(actor)
        val handle = requireNotNull(approved.settingsChangeApproval)
        var checks = 0
        val interrupted = approved.copy(mayExecute = {
            checks++
            settingsChangeProposalLedger.discard(handle)
            true
        })
        val result = MemoryConfigTool.set(toolContext, mapOf("token_budget" to "3000"), settings, interrupted)
        assertTrue(result.startsWith("Error:"))
        assertEquals(1, checks)
        assertEquals(initial, settings.getMemoryConfig())
    }

    private fun caller(callId: String) = ToolExecutionContext(
        "main", "fixture-space", "fixture-assistant", "fixture-session", toolCallId = callId,
        mayExecute = { true },
    )

    private fun SettingsProposalOutcome.approved(caller: ToolExecutionContext): ToolExecutionContext =
        caller.copy(settingsChangeApproval = requireNotNull(this as? SettingsProposalOutcome.Proposal).approval)

    private suspend fun memoryPreview(caller: ToolExecutionContext, value: String): SettingsProposalOutcome =
        MemoryConfigTool.registeredApprovalPreview(mapOf("token_budget" to value), caller.toolCallId, caller)

    private suspend fun memoryWrite(caller: ToolExecutionContext, value: String): String =
        registry.executeFromJson(MemoryConfigTool.NAME_SET, """{"token_budget":$value}""", caller)

    private suspend fun uiPreview(caller: ToolExecutionContext, change: AppUiVisibilityTool.Change): SettingsProposalOutcome =
        AppUiVisibilityTool.registeredApprovalPreview(change, caller.toolCallId, caller)

    private suspend fun uiWrite(caller: ToolExecutionContext, change: AppUiVisibilityTool.Change): String =
        registry.executeFromJson(
            AppUiVisibilityTool.NAME, """{"action":"set","id":"${change.id}","visible":${change.visible}}""", caller,
        )
}
