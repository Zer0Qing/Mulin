package io.zer0.muse.ui.settings

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PermissionWizardRefreshTest {
    @Test
    fun failedRefreshIsDistinctFromAnExplicitDenialAndCanRecover() = runTest {
        val failures = mutableListOf<String>()
        val refresh = PermissionWizardRefresh<Boolean, Boolean>(this) { stage, _ -> failures.add(stage) }
        refresh.request(checkPrimary = { true }, checkTermux = { true })
        runCurrent()
        assertEquals(PermissionWizardCheck.Confirmed(true), refresh.state.value.primary)

        refresh.request(checkPrimary = { error("unavailable") }, checkTermux = { false })
        runCurrent()
        assertEquals(PermissionWizardCheck.Unavailable, refresh.state.value.primary)
        assertEquals(listOf("primary"), failures)

        refresh.request(checkPrimary = { false }, checkTermux = { false })
        runCurrent()
        assertEquals(PermissionWizardCheck.Confirmed(false), refresh.state.value.primary)
        assertEquals(PermissionWizardCheck.Confirmed(false), refresh.state.value.termux)
    }

    @Test
    fun optionalProbeFailurePreservesThePrimaryResult() = runTest {
        val failures = mutableListOf<String>()
        val refresh = PermissionWizardRefresh<Boolean, Boolean>(this) { stage, _ -> failures.add(stage) }
        refresh.request(checkPrimary = { true }, checkTermux = { error("probe unavailable") })
        runCurrent()
        assertEquals(PermissionWizardCheck.Confirmed(true), refresh.state.value.primary)
        assertEquals(PermissionWizardCheck.Unavailable, refresh.state.value.termux)
        assertEquals(listOf("termux"), failures)
    }

    @Test
    fun slowCanceledRequestCannotOverwriteTheNewestResult() = runTest {
        val resumeOldRequest = CompletableDeferred<Unit>()
        val failures = mutableListOf<String>()
        val refresh = PermissionWizardRefresh<Boolean, Boolean>(this) { stage, _ -> failures.add(stage) }
        refresh.request(
            checkPrimary = {
                withContext(NonCancellable) { resumeOldRequest.await() }
                true
            },
            checkTermux = { true },
        )
        runCurrent()
        refresh.request(checkPrimary = { false }, checkTermux = { false })
        runCurrent()
        resumeOldRequest.complete(Unit)
        runCurrent()
        assertEquals(PermissionWizardCheck.Confirmed(false), refresh.state.value.primary)
        assertEquals(PermissionWizardCheck.Confirmed(false), refresh.state.value.termux)
        assertEquals(emptyList<String>(), failures)
    }

    @Test
    fun cancelDuringProbeKeepsTheCanceledResultOutOfStateAndFailureLog() = runTest {
        val resumeProbe = CompletableDeferred<Unit>()
        val failures = mutableListOf<String>()
        val refresh = PermissionWizardRefresh<Boolean, Boolean>(this) { stage, _ -> failures.add(stage) }
        refresh.request(
            checkPrimary = { true },
            checkTermux = {
                withContext(NonCancellable) { resumeProbe.await() }
                error("late probe failure")
            },
        )
        runCurrent()
        refresh.cancel()
        resumeProbe.complete(Unit)
        runCurrent()
        assertEquals(PermissionWizardCheck.Confirmed(true), refresh.state.value.primary)
        assertEquals(PermissionWizardCheck.Checking, refresh.state.value.termux)
        assertEquals(emptyList<String>(), failures)
    }
}
