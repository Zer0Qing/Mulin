package io.zer0.muse.update

import io.zer0.muse.runtime.RuntimeGeneration
import io.zer0.muse.runtime.RuntimeInstallOrigin
import io.zer0.muse.runtime.RuntimeManifest
import io.zer0.muse.runtime.RuntimeUpdate
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class UpdateChecksTest {
    private val checks = UpdateChecks()
    private val release = UpdateCheckResult.NewVersion(UpdateChecker.ReleaseInfo("v2", "", "", "", 0L, emptyList()))
    private val offer = RuntimeCheck.Available(
        RuntimeUpdate(
            RuntimeGeneration("r1", "fixture", RuntimeInstallOrigin.OFFICIAL),
            RuntimeManifest(
                "fixture", "r2", "x86_64",
                archive = RuntimeManifest.Archive("fixture.tar.gz", 1024, "a".repeat(64), emptyList()),
                installedBytes = 4096,
            ),
        ),
    )

    @Test
    fun bothChecksRespectTheSameAutomaticGateAndManualBypassesIt() = runTest {
        val day = 86_400_000L
        suspend fun automatic(enabled: Boolean, last: Long) = checks.check(
            manual = false,
            due = { UpdateNotifier.automaticCheckDue(flowOf(enabled), flowOf(last), day * 2) },
            app = { throw AssertionError("unexpected app request") },
            runtime = { throw AssertionError("unexpected runtime request") },
        )
        assertEquals(UpdateCheckResult.Skipped, automatic(false, 0L).app)
        assertEquals(UpdateCheckResult.Skipped, automatic(true, day + 1).app)
        assertNull(checks.automaticOffer.value)
        val manual = checks.check(true, { throw AssertionError("manual gate") }, { release }, { offer })
        assertEquals(CheckedUpdates(release, offer), manual)
        assertNull(checks.automaticOffer.value)
        checks.check(false, { UpdateNotifier.automaticCheckDue(flowOf(true), flowOf(day), day * 2) }, { release }, { offer })
        assertEquals(offer.update, checks.automaticOffer.value)
        checks.dismissAutomatic(offer.update)
        assertNull(checks.automaticOffer.value)
        assertEquals(manual, checks.check(true, { false }, { release }, { offer }))
    }

    @Test
    fun parallelChecksShareOneRoundButALaterManualCheckRunsAgain() = runTest {
        val runtimeStarted = CompletableDeferred<Unit>()
        val appStarted = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val automatic = async {
            checks.check(
                manual = false,
                due = { true },
                app = {
                    appStarted.complete(Unit)
                    runtimeStarted.await()
                    finish.await()
                    release
                },
                runtime = {
                    appStarted.await()
                    runtimeStarted.complete(Unit)
                    offer
                },
            )
        }
        runtimeStarted.await()
        val manual = async(start = CoroutineStart.UNDISPATCHED) {
            checks.check(
                true, { false },
                { throw AssertionError("duplicate app request") },
                { throw AssertionError("duplicate runtime request") },
            )
        }
        finish.complete(Unit)
        assertEquals(CheckedUpdates(release, offer), automatic.await())
        assertEquals(automatic.await(), manual.await())
        assertNull(checks.automaticOffer.value)
        val later = checks.check(true, { false }, { UpdateCheckResult.UpToDate }, { RuntimeCheck.NoOffer })
        assertEquals(CheckedUpdates(UpdateCheckResult.UpToDate, RuntimeCheck.NoOffer), later)
    }

    @Test
    fun failuresAreIndependentAndBusyNeverPublishesAnOffer() = runTest {
        val runtimeOnly = checks.check(false, { true }, { throw IOException() }, { offer })
        assertTrue(runtimeOnly.app is UpdateCheckResult.Failed)
        assertEquals(offer, runtimeOnly.runtime)
        assertEquals(offer.update, checks.automaticOffer.value)
        val appOnly = checks.check(true, { false }, { release }, { throw IOException() })
        assertEquals(CheckedUpdates(release, RuntimeCheck.Failed), appOnly)
        assertNull(checks.automaticOffer.value)
        val timedOut = checks.check(true, { false }, { release }, { withTimeout(100L) { awaitCancellation() } })
        assertEquals(CheckedUpdates(release, RuntimeCheck.Failed), timedOut)
        val busy = checks.check(false, { true }, { release }, { RuntimeCheck.Busy })
        assertEquals(CheckedUpdates(release, RuntimeCheck.Busy), busy)
        assertNull(checks.automaticOffer.value)
    }

    @Test
    fun backgroundDownloadIsOnlyReopenedByManualChecks() = runTest {
        val running = RuntimeCheck.InProgress(offer.update, "fixture-request")
        val current = UpdateCheckResult.UpToDate
        checks.check(false, { true }, { current }, { running })
        assertNull(checks.automaticOffer.value)
        val result = checks.check(true, { false }, { current }, { running })
        assertEquals(CheckedUpdates(current, running), result)
        assertNull(checks.automaticOffer.value)
    }

    @Test
    fun cancellationStopsBothRequestsAndReleasesTheNextCheck() = runTest {
        val started = CompletableDeferred<Unit>()
        var appCancelled = false
        var runtimeCancelled = false
        val job = async {
            checks.check(
                manual = false,
                due = { true },
                app = {
                    try {
                        awaitCancellation()
                    } finally {
                        appCancelled = true
                    }
                },
                runtime = {
                    started.complete(Unit)
                    try {
                        awaitCancellation()
                    } finally {
                        runtimeCancelled = true
                    }
                },
            )
        }
        started.await()
        job.cancelAndJoin()
        assertTrue(appCancelled && runtimeCancelled)
        assertNull(checks.automaticOffer.value)
        assertEquals(CheckedUpdates(release, offer), checks.check(true, { false }, { release }, { offer }))
    }
}
