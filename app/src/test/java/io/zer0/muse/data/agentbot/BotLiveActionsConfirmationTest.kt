package io.zer0.muse.data.agentbot

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.zer0.muse.tools.BotLiveBrowserPhase
import io.zer0.muse.tools.BotLiveBrowserState
import io.zer0.muse.tools.BotLiveYield
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.YearMonth

class BotLiveActionsConfirmationTest {
    private val binding = BotLiveBinding("task", "bot", "session", "request", "run", 2, "space", 3)
    private val permit = BotLivePermit(binding, controlSequence = 4, stateVersion = 5, fenceToken = 6)
    private val ledger = mockk<BotLiveLedger>()
    private val browser = MutableStateFlow(
        BotLiveBrowserState(
            BotLiveBrowserPhase.AUTOMATIC,
            7L,
            "reports.example.test",
            hasPreview = true,
        ),
    )
    private val spec = BotLiveActionsPolicy.downloadSpec("https://reports.example.test/", YearMonth.of(2026, 11), "华东")
    private val receipt = BotLiveActionReceipt(
        binding.taskId, spec.actionId, spec.kind, spec.actionDigest, binding.runId, binding.revision, binding.generation,
        "process", permit.controlSequence, permit.stateVersion, BotLiveActionStatus.PREPARED, "confirmation", null, 1_000, 1,
    )

    @Test
    fun copiedCardCannotAuthorizeNewScopeOrOldPageAndDuplicateOfferHasNoWaiter() = runTest {
        val first = pending()
        val duplicate = pending()
        assertTrue(BotLiveActionConfirmations.offer(first))
        try {
            assertFalse(BotLiveActionConfirmations.offer(duplicate))
            assertFalse(first.approve(binding.copy(originSessionId = "other-conversation"), 5, 4))
            assertFalse(first.approve(binding, 6, 5))
            browser.value = browser.value.copy(pageGeneration = 8)
            assertFalse(first.approve(binding, 5, 4))
            assertFalse(first.response.isCompleted)
            assertFalse(duplicate.response.isCompleted)
            coVerify(exactly = 0) { ledger.authorizeAction(any(), any(), any(), any()) }
        } finally {
            BotLiveActionConfirmations.remove(first)
        }
    }

    @Test
    fun instructionDuringApprovalPreventsTheWaiterFromStarting() = runTest {
        val proposed = pending()
        val decisionInFlight = CompletableDeferred<Unit>()
        val controlCommitted = CompletableDeferred<Unit>()
        mockkObject(BotLiveFeatures)
        every { BotLiveFeatures.enabled(binding.botId) } returns true
        every { BotLiveFeatures.web(binding.botId) } returns true
        coEvery { ledger.canExecute(permit) } answers { !controlCommitted.isCompleted }
        coEvery { ledger.authorizeAction(binding, spec.actionId, spec.actionDigest, receipt.confirmationId) } coAnswers {
            decisionInFlight.complete(Unit)
            controlCommitted.await()
            true
        }
        assertTrue(BotLiveActionConfirmations.offer(proposed))
        try {
            val approval = async { proposed.approve(binding, permit.stateVersion, permit.controlSequence) }
            decisionInFlight.await()
            controlCommitted.complete(Unit)
            assertFalse(approval.await())
            assertFalse(proposed.response.isCompleted)
            coVerify(exactly = 1) { ledger.authorizeAction(binding, spec.actionId, spec.actionDigest, receipt.confirmationId) }
            coVerify(exactly = 0) { ledger.beginAction(any(), any()) }
        } finally {
            BotLiveActionConfirmations.remove(proposed)
            unmockkObject(BotLiveFeatures)
        }
    }

    @Test
    fun aSpoofedBrowserToolNeverInvokesItsOriginalRoute() = runTest {
        var calls = 0
        val result = BotLiveActions(ledger).dispatch(permit, "browser_download", "call", "{}", local = false) {
            calls++
            "unexpected"
        }
        assertTrue(result.startsWith("Error:"))
        assertEquals(0, calls)
    }

    @Test
    fun disablingTheFeatureClosesAnExistingPermitBeforeAnyToolInvocation() = runTest {
        mockkObject(BotLiveFeatures)
        every { BotLiveFeatures.enabled(binding.botId) } returns false
        var calls = 0
        try {
            val failure = runCatching {
                BotLiveActions(ledger).dispatch(permit, "calculator", "call", "{}", local = true) {
                    calls++
                    "unexpected"
                }
            }.exceptionOrNull()
            assertTrue(failure is BotLiveYield)
            assertEquals(0, calls)
            coVerify(exactly = 0) { ledger.canExecute(any()) }
        } finally {
            unmockkObject(BotLiveFeatures)
        }
    }

    private fun pending() = BotLivePendingAction(
        ledger,
        permit,
        receipt,
        "https://reports.example.test/",
        YearMonth.of(2026, 11),
        "华东",
        BotLiveActionPage(browser, generation = 7),
    )
}
