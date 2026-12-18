package io.zer0.muse.tools

import io.zer0.common.ProcessWriteGate
import io.zer0.memory.ticker.MemoryConfig
import io.zer0.muse.data.SettingsStoreVersion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class SettingsChangeProposalTest {

    private fun proposal(
        changes: List<SettingChange>,
    ) = SettingsChangeProposal(
        toolName = "test_setting",
        subject = "test",
        scope = "test scope",
        changes = changes,
        requested = changes.associate { it.field to it.after },
    )

    @Test
    fun recheckAppliesOnlyWhenCurrentValuesStillMatchProposal() {
        val target = proposal(listOf(SettingChange("a", "A", "1", "2")))

        assertEquals(SettingsChangeCheck.Apply, target.recheck(mapOf("a" to "1")))
        assertEquals(SettingsChangeCheck.AlreadyAtTarget, target.recheck(mapOf("a" to "2")))
        assertEquals(SettingsChangeCheck.Stale(listOf("a")), target.recheck(mapOf("a" to "3")))
        assertEquals(SettingsChangeCheck.Stale(listOf("a")), target.recheck(emptyMap()))
    }

    @Test
    fun recheckRejectsDriftInAFieldThatWasAlreadyAtTargetInThePreview() {
        val target = proposal(listOf(SettingChange("a", "A", "1", "2"), SettingChange("b", "B", "5", "5")))

        assertEquals(
            SettingsChangeCheck.Stale(listOf("b")),
            target.recheck(mapOf("a" to "1", "b" to "8")),
        )
    }

    @Test
    fun recheckPartiallyAppliedProposalOnlyWritesMissingField() {
        val target = proposal(
            listOf(
                SettingChange("a", "A", "1", "2"),
                SettingChange("b", "B", "10", "20"),
            ),
        )

        assertEquals(
            SettingsChangeCheck.Apply,
            target.recheck(mapOf("a" to "2", "b" to "10")),
        )
    }

    @Test
    fun compatibilityRowsContainOnlyChangedDisplayValues() {
        val target = proposal(
            listOf(
                SettingChange("a", "A", "1", "2", beforeDisplay = "关闭", afterDisplay = "开启"),
                SettingChange("b", "B", "same", "same"),
            ),
        )

        assertEquals(
            listOf(
                mapOf(
                    "field" to "a",
                    "label" to "A",
                    "current" to "关闭",
                    "proposed" to "开启",
                ),
            ),
            target.compatibilityRows(),
        )
    }

    @Test
    fun ledgerConsumesOnceExpiresAndEvictsOldest() {
        var now = 1_000L
        val ledger = SettingsChangeProposalLedger(nowMs = { now }, ttlMs = 100L, maxEntries = 2)
        val target = proposal(listOf(SettingChange("a", "A", "1", "2")))
        val caller = ToolExecutionContext("main", "space-a", "assistant-a", "session-a", toolCallId = "same-call")

        fun preview() = caller.copy(settingsChangeApproval = ledger.record(caller, target))

        val first = preview()
        assertNull(ledger.take("other_tool", first))
        assertEquals(target, ledger.take("test_setting", first)?.proposal)
        assertNull(ledger.take("test_setting", first))

        val evicted = preview()
        val neighbor = preview()
        val expired = preview()
        assertNull(ledger.take("test_setting", evicted))
        assertEquals(target, ledger.take("test_setting", neighbor)?.proposal)
        now += 100L
        assertNull(ledger.take("test_setting", expired))
    }

    @Test
    fun overlappingCallIdsCannotClaimOrDiscardAnotherApproval() {
        val ledger = SettingsChangeProposalLedger()
        val target = proposal(listOf(SettingChange("a", "A", "1", "2")))
        val a = ToolExecutionContext("main", "space-a", "assistant-a", "session-a", toolCallId = "same-call")
        val b = a.copy(assistantId = "assistant-b")
        val handleA = ledger.record(a, target)
        val handleB = ledger.record(b, target)
        val newerHandleA = ledger.record(a, target)

        assertNull(ledger.take("test_setting", b.copy(settingsChangeApproval = handleA)))
        assertNull(ledger.take("test_setting", a.copy(settingsChangeApproval = handleB)))
        assertNull(ledger.take("test_setting", a.copy(sessionId = "other", settingsChangeApproval = handleA)))
        assertNull(ledger.take("test_setting", a.copy(spaceId = "other", settingsChangeApproval = handleA)))
        assertNull(ledger.take("test_setting", a.copy(scope = "other", settingsChangeApproval = handleA)))
        assertNull(ledger.take("test_setting", a.copy(requestUserMessageId = "other", settingsChangeApproval = handleA)))
        ledger.discard(handleB)
        assertNull(ledger.take("test_setting", b.copy(settingsChangeApproval = handleB)))
        assertEquals(target, ledger.take("test_setting", a.copy(settingsChangeApproval = handleA))?.proposal)
        assertEquals(target, ledger.take("test_setting", a.copy(settingsChangeApproval = newerHandleA))?.proposal)
    }

    @Test
    fun aTakenClaimStillExpiresAndObservesWithdrawalAndReset() {
        var now = 0L
        val ledger = SettingsChangeProposalLedger(nowMs = { now }, ttlMs = 50L)
        val caller = ToolExecutionContext("main", "space", "assistant", "session", toolCallId = "call")
        val target = proposal(listOf(SettingChange("a", "A", "1", "2")))
        fun preview() = caller.copy(settingsChangeApproval = ledger.record(caller, target))
        val first = preview()
        val withdrawn = requireNotNull(ledger.take("test_setting", first))
        val neighbor = requireNotNull(ledger.take("test_setting", preview()))
        ledger.discard(requireNotNull(first.settingsChangeApproval))
        assertFalse(withdrawn.isCurrent())
        assertTrue(neighbor.isCurrent())
        ledger.clear()
        assertFalse(neighbor.isCurrent())
        val last = preview()
        assertNull(SettingsChangeProposalLedger().take("test_setting", last))
        val expired = requireNotNull(ledger.take("test_setting", last))
        now += 50L
        assertFalse(expired.isCurrent())
    }

    private fun SettingsChangeProposalLedger.record(
        execution: ToolExecutionContext,
        target: SettingsChangeProposal,
    ): SettingsChangeApproval = requireNotNull(
        put(
            execution.toolCallId, execution, target,
            SettingsResourceVersion.Preferences(SettingsStoreVersion(UUID(0, 0), emptyList())),
            ProcessWriteGate.generation,
        ),
    )

    @Test
    fun memoryPlanChangesOnlyRequestedFieldAndPreservesOthers() {
        val current = MemoryConfig(tokenBudget = 2500, hitBonus = 5f)
        val plan = planMemoryConfig(mapOf("token_budget" to "3000"), current)

        assertTrue(plan is MemoryConfigPlan.Change)
        val change = plan as MemoryConfigPlan.Change
        assertEquals(3000, change.next.tokenBudget)
        assertEquals(5f, change.next.hitBonus, 0f)
        assertEquals(mapOf("token_budget" to "3000"), change.requested)
        assertEquals(listOf(MemorySettingField.TOKEN_BUDGET), change.changed.map { it.field })
        assertEquals("2500", change.changed.single().before)
        assertEquals("3000", change.changed.single().after)
    }

    @Test
    fun memoryPlanReturnsNoChangeForSameValuesAndEmptyArgs() {
        val current = MemoryConfig(tokenBudget = 2500)

        assertEquals(MemoryConfigPlan.NoChange, planMemoryConfig(mapOf("token_budget" to "2500"), current))
        assertEquals(MemoryConfigPlan.NoChange, planMemoryConfig(emptyMap(), current))
    }

    @Test
    fun memoryPlanRejectsUnknownFieldsNonFiniteAndInvalidCombination() {
        val current = MemoryConfig()

        assertTrue(planMemoryConfig(mapOf("unknown" to "1"), current) is MemoryConfigPlan.Invalid)
        assertTrue(planMemoryConfig(mapOf("decay_per_day" to "NaN"), current) is MemoryConfigPlan.Invalid)
        assertTrue(planMemoryConfig(mapOf("token_budget" to "0"), current) is MemoryConfigPlan.Invalid)
        assertTrue(
            planMemoryConfig(mapOf("compile_threshold" to "12"), current) is MemoryConfigPlan.Invalid,
        )
    }

    @Test
    fun memoryPlanRecordsUnchangedRequestedFieldForApprovalRecheck() {
        val current = MemoryConfig(tokenBudget = 2500, hitBonus = 5f)
        val plan = planMemoryConfig(mapOf("token_budget" to "3000", "hit_bonus" to "5"), current)

        assertTrue(plan is MemoryConfigPlan.Change)
        val change = plan as MemoryConfigPlan.Change
        assertEquals(mapOf("token_budget" to "3000", "hit_bonus" to "5.0"), change.requested)
        assertEquals(listOf(MemorySettingField.TOKEN_BUDGET), change.changed.map { it.field })
    }

    @Test
    fun appUiVisibilityParseChangeKeepsExactShape() {
        assertEquals(
            AppUiVisibilityTool.Change("user_avatar", true),
            AppUiVisibilityTool.parseChange("""{"action":"set","id":"user_avatar","visible":true}"""),
        )
        assertNull(AppUiVisibilityTool.parseChange("""{"action":"set","id":"user_avatar","visible":true,"extra":1}"""))
        assertNull(AppUiVisibilityTool.parseChange("""{"action":"get","id":"user_avatar","visible":true}"""))
        assertNull(AppUiVisibilityTool.parseChange("""{"action":"set","id":"user_avatar","visible":"true"}"""))
        assertFalse(AppUiVisibilityTool.isWrite(AppUiVisibilityTool.NAME, "get"))
        assertTrue(AppUiVisibilityTool.isWrite(AppUiVisibilityTool.NAME, "set"))
    }
}
