package io.zer0.muse.runtime

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class RuntimeRecoveryCoordinatorTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun recoveryDir(): File = File(context.filesDir, "runtime/recovery")

    @Before
    fun setUp() {
        RuntimeRecovery.resetProcessMarkersForTest()
        recoveryDir().deleteRecursively()
    }

    @After
    fun tearDown() {
        RuntimeRecovery.resetProcessMarkersForTest()
        recoveryDir().deleteRecursively()
    }

    @Test
    fun `repeated failures back off then enter temporary safe mode`() = runBlocking {
        val now = 1_000_000L
        RuntimeRecovery.recordStartupFailure(
            context, StartupStage.MCP, StartupFailureKind.CONNECTION_LOST, "m1 / DnsFailed", nowMs = now,
        )
        var state = RuntimeRecovery.snapshot(context)
        assertEquals(1, state.consecutiveFailures)
        assertFalse(state.safeMode.active)
        assertEquals(now + 30_000L, state.nextAutoRetryAtMs)
        assertTrue(RuntimeRecovery.isExtensionStartBlocked(context, now + 1_000L))
        assertFalse(RuntimeRecovery.isExtensionStartBlocked(context, now + 30_000L))

        RuntimeRecovery.recordStartupFailure(
            context, StartupStage.MCP, StartupFailureKind.TIMEOUT, "m1 / TIMED_OUT", nowMs = now + 30_000L,
        )
        state = RuntimeRecovery.snapshot(context)
        assertEquals(2, state.consecutiveFailures)
        assertFalse(state.safeMode.active)
        assertEquals(now + 90_000L, state.nextAutoRetryAtMs)

        RuntimeRecovery.recordStartupFailure(
            context, StartupStage.MCP, StartupFailureKind.TIMEOUT, "m1 / TIMED_OUT", nowMs = now + 90_000L,
        )
        state = RuntimeRecovery.snapshot(context)
        assertEquals(3, state.consecutiveFailures)
        assertTrue(state.safeMode.active)
        assertEquals(RuntimeRecoveryPolicy.TRIGGER_AUTO, state.safeMode.trigger)
        assertTrue(state.safeMode.reason.endsWith("m1 / TIMED_OUT"))
        assertTrue(RuntimeRecovery.isExtensionStartBlocked(context, now + 120_000L))

        // 安全模式期间不再累计失败，避免用户离开前把计数刷高。
        RuntimeRecovery.recordStartupFailure(
            context, StartupStage.PLUGIN, StartupFailureKind.EXTENSION_PLUGIN_FAILED, "p1", nowMs = now + 200_000L,
        )
        assertEquals(3, RuntimeRecovery.snapshot(context).consecutiveFailures)
    }

    @Test
    fun `safe mode is persisted until the user explicitly exits`() = runBlocking {
        RuntimeRecovery.enterSafeModeByUser(context, reason = "用户手动开启")
        assertTrue(RuntimeRecovery.isSafeModeActive(context))

        val reloaded = RuntimeRecoveryStore(recoveryDir()).load()
        assertTrue(reloaded.safeMode.active)
        assertEquals(RuntimeRecoveryPolicy.TRIGGER_USER, reloaded.safeMode.trigger)
        assertTrue(RuntimeRecovery.isExtensionStartBlocked(context, 1L))

        RuntimeRecovery.trialReadyProbe = { true }
        val exit = RuntimeRecovery.exitSafeModeByUser(context)
        assertTrue(exit.trial.ok)
        assertFalse(RuntimeRecovery.isSafeModeActive(context))
        assertEquals(0, RuntimeRecovery.snapshot(context).consecutiveFailures)
        assertNotNull(RuntimeRecovery.snapshot(context).lastGood)
    }

    @Test
    fun `failed trial run leaves safe mode off and records a backoff failure`() = runBlocking {
        RuntimeRecovery.enterSafeModeByUser(context)
        RuntimeRecovery.trialReadyProbe = { false }
        val exit = RuntimeRecovery.exitSafeModeByUser(context)
        assertFalse(exit.trial.ok)
        assertFalse(RuntimeRecovery.isSafeModeActive(context))
        val state = RuntimeRecovery.snapshot(context)
        assertEquals(1, state.consecutiveFailures)
        assertEquals(StartupStage.RUNTIME, state.lastFailure?.stage)
        assertTrue(state.nextAutoRetryAtMs > 0L)
    }

    @Test
    fun `successful minimal tool clears failures and records last known good`() = runBlocking {
        RuntimeRecovery.recordStartupFailure(
            context, StartupStage.PLUGIN, StartupFailureKind.EXTENSION_PLUGIN_FAILED, "p1", nowMs = 10L,
        )
        assertEquals(1, RuntimeRecovery.snapshot(context).consecutiveFailures)

        RuntimeRecovery.recordMinimalToolSuccess(context, "runtime_selfcheck", nowMs = 20L)
        val state = RuntimeRecovery.snapshot(context)
        assertEquals(0, state.consecutiveFailures)
        assertEquals(0L, state.nextAutoRetryAtMs)
        assertEquals(20L, state.lastGood?.recordedAtMs)
    }

    @Test
    fun `restore without a baseline reports no baseline`() = runBlocking {
        val result = RuntimeRecovery.restoreLastKnownGoodByUser(context) { Result.success(Unit) }
        assertFalse(result.hadBaseline)
        assertTrue(result.trial.ok)
    }

    @Test
    fun `restoring last good clears safe mode and runs the trial`() = runBlocking {
        RuntimeRecovery.recordMinimalToolSuccess(context, "runtime_selfcheck", nowMs = 1L)
        assertNotNull(RuntimeRecovery.snapshot(context).lastGood)
        RuntimeRecovery.enterSafeModeByUser(context)
        RuntimeRecovery.trialReadyProbe = { true }
        val result = RuntimeRecovery.restoreLastKnownGoodByUser(context) { Result.success(Unit) }
        assertTrue(result.hadBaseline)
        assertTrue(result.trial.ok)
        assertFalse(RuntimeRecovery.isSafeModeActive(context))
    }
}
