package io.zer0.muse.data.plugin

import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.zer0.muse.data.SettingsRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

class PluginScheduleTest {
    @get:Rule val temporary = TemporaryFolder()
    private val minute = 60_000L
    private val now = 1_700_000_000_000L

    @Test fun `a task that never ran is due immediately`() {
        assertTrue(PluginScheduleDue.isDue(null, 60, now))
    }

    @Test fun `a task inside its interval is not due`() {
        assertFalse(PluginScheduleDue.isDue(now - 10 * minute, 60, now))
    }

    @Test fun `a task past its interval is due`() {
        assertTrue(PluginScheduleDue.isDue(now - 61 * minute, 60, now))
    }

    @Test fun `a clock jump backwards never triggers a rerun`() {
        assertFalse(PluginScheduleDue.isDue(now + 5 * minute, 60, now))
    }

    @Test fun `intervals below the floor are raised to it`() {
        assertFalse(PluginScheduleDue.isDue(now - 2 * minute, 1, now))
        assertTrue(PluginScheduleDue.isDue(now - 16 * minute, 1, now))
    }

    @Test fun `the floor is reported to authors`() {
        assertFalse(PluginScheduleDue.intervalAccepted(5))
        assertTrue(PluginScheduleDue.intervalAccepted(15))
    }

    private inner class Fixture(enabled: Boolean = true, schedules: Boolean = true) {
        val manager: PluginManager = mockk()
        val bridge: PluginActivationBridge = mockk()
        val file: File = temporary.newFile().also { it.delete() }
        val ledger = PluginCapabilityGateway(File(temporary.root, "grants.json"))
        val settings: SettingsRepository = mockk()
        val scheduled = MutableStateFlow(true)
        val declaration = PluginScheduleDeclaration(name = "digest", handler = "onDigest", intervalMinutes = 60)
        val capabilities = listOf(PluginCapabilityGateway.SCHEDULE, PluginCapabilityGateway.SCHEDULE_BACKGROUND)
        val manifest = PluginManifest(
            id = "p1",
            name = "p1",
            capabilities = capabilities,
            schedules = if (schedules) listOf(declaration) else emptyList(),
        )
        var clock = now
        var visible = true
        var result = true
        val executions = AtomicInteger()
        var beforeClaim: suspend () -> Unit = {}

        init {
            val plugin = mockk<PluginManager.InstalledPlugin>()
            every { plugin.id } returns "p1"
            every { plugin.enabled } returns enabled
            every { plugin.kind } returns "tool"
            every { manager.list() } returns listOf(plugin)
            every { manager.findPlugin("p1") } returns plugin
            val verified = mockk<PluginManager.VerifiedPlugin>()
            every { verified.manifest } returns manifest
            every { manager.loadVerifiedPlugin("p1") } returns verified
            every { settings.scheduleWorkEnabledFlow } returns scheduled
            coEvery { settings.arePluginsGloballyEnabled() } returns true
            coEvery { bridge.invokeScheduled("p1", declaration, any()) } coAnswers {
                val claim = thirdArg<suspend (PluginManifest) -> Boolean>()
                beforeClaim()
                if (!claim(manifest)) return@coAnswers false
                executions.incrementAndGet()
                result
            }
            grant(PluginCapabilityGateway.SCHEDULE)
        }

        fun grant(
            capability: String,
            allowed: Boolean = true,
            tier: PluginPermissionTier = PluginPermissionTier.ALWAYS,
        ) = ledger.grant("p1", capability, allowed, capabilities, tier)

        fun runner() = PluginScheduleRunner(manager, bridge, ledger, settings, PluginScheduleStore(file), { visible }) { clock }
    }

    @Test fun `a granted plugin runs once and a new runner reads the same interval`() = runBlocking {
        val f = Fixture()
        assertEquals(1, f.runner().tick(PluginScheduleSource.POLL))
        assertEquals(0, f.runner().tick(PluginScheduleSource.WORKER))
        f.clock += 61 * minute
        assertEquals(1, f.runner().tick(PluginScheduleSource.WORKER))
        assertEquals(2, f.executions.get())
    }

    @Test fun `an unauthorized plugin never runs unattended`() = runBlocking {
        val f = Fixture()
        f.grant(PluginCapabilityGateway.SCHEDULE, allowed = false)
        assertEquals(0, f.runner().tick(PluginScheduleSource.POLL))
        assertEquals(0, f.executions.get())
    }

    @Test fun `a disabled plugin is skipped`() = runBlocking {
        val f = Fixture(enabled = false)
        assertEquals(0, f.runner().tick(PluginScheduleSource.POLL))
    }

    @Test fun `a plugin without schedules does nothing`() = runBlocking {
        val f = Fixture(schedules = false)
        assertEquals(0, f.runner().tick(PluginScheduleSource.POLL))
    }

    @Test fun `a failed run keeps its claim so the next tick does not repeat it`() = runBlocking {
        val f = Fixture()
        f.result = false
        assertEquals(0, f.runner().tick(PluginScheduleSource.POLL))
        assertEquals(0, f.runner().tick(PluginScheduleSource.WORKER))
        assertEquals(1, f.executions.get())
    }

    @Test fun `baseline grant allows visible work and no path bypasses background grant`() = runBlocking {
        val f = Fixture()
        f.visible = false
        assertEquals(0, f.runner().tick(PluginScheduleSource.POLL))
        assertEquals(0, f.runner().tick(PluginScheduleSource.WORKER))
        f.visible = true
        assertEquals(1, f.runner().tick(PluginScheduleSource.WORKER))
        assertEquals(1, f.executions.get())
    }

    @Test fun `background grants run through either source only while work is enabled`() = runBlocking {
        val f = Fixture()
        f.grant(PluginCapabilityGateway.SCHEDULE_BACKGROUND)
        f.visible = false
        f.scheduled.value = false
        assertEquals(0, f.runner().tick(PluginScheduleSource.POLL))
        assertEquals(0, f.runner().tick(PluginScheduleSource.WORKER))
        f.scheduled.value = true
        assertEquals(1, f.runner().tick(PluginScheduleSource.POLL))
        val history = f.file.readText()
        assertTrue(history.contains("POLL"))
        assertTrue(Regex(""""background"\s*:\s*true""").containsMatchIn(history))
    }

    @Test fun `background transition and revocation are checked after scanning`() = runBlocking {
        val f = Fixture()
        f.beforeClaim = { f.visible = false }
        assertEquals(0, f.runner().tick(PluginScheduleSource.POLL))
        f.visible = true
        f.beforeClaim = { f.grant(PluginCapabilityGateway.SCHEDULE, allowed = false) }
        assertEquals(0, f.runner().tick(PluginScheduleSource.POLL))
        assertEquals(0, f.executions.get())
        assertFalse(f.file.exists())
    }

    @Test fun `once grant is consumed at due claim and not during scanning`() = runBlocking {
        val f = Fixture()
        f.grant(PluginCapabilityGateway.SCHEDULE, allowed = false)
        f.grant(PluginCapabilityGateway.SCHEDULE, tier = PluginPermissionTier.ONCE)
        val runner = f.runner()
        assertEquals(1, runner.tick(PluginScheduleSource.POLL))
        f.clock += 61 * minute
        assertEquals(0, runner.tick(PluginScheduleSource.POLL))
    }

    @Test fun `poll and worker with a shared old view produce a single accepted dispatch`() = runBlocking {
        val f = Fixture()
        val arrivals = AtomicInteger()
        val bothScanned = CompletableDeferred<Unit>()
        f.beforeClaim = {
            if (arrivals.incrementAndGet() == 2) bothScanned.complete(Unit)
            bothScanned.await()
        }
        val poll = async(Dispatchers.Default) { f.runner().tick(PluginScheduleSource.POLL) }
        val worker = async(Dispatchers.Default) { f.runner().tick(PluginScheduleSource.WORKER) }
        assertEquals(1, poll.await() + worker.await())
        assertEquals(1, f.executions.get())
    }
}
