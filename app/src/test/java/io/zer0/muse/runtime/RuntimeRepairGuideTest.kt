package io.zer0.muse.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RuntimeRepairGuideTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `interrupted install resumes from persisted phase`() {
        val state = RuntimeRecoveryState(
            lastFailure = StartupFailureRecord(stage = StartupStage.RUNTIME, kind = StartupFailureKind.TIMEOUT),
            lastGood = LastKnownGoodManifest(recordedAtMs = 1L, runtimeRevision = "r1"),
        )
        val operation = RuntimeInstallOperation(
            operationId = "op",
            runtimeId = "ubuntu-node",
            abi = "arm64",
            revision = "r2",
            phase = RuntimeInstallPhase.DOWNLOADING,
            updatedAt = 1L,
        )

        val guide = RuntimeRepairGuidePolicy.forState(state, operation)

        assertEquals(RuntimeRepairAction.RESUME_INSTALL, guide.action)
        assertEquals(StartupStage.RUNTIME, guide.stage)
    }

    @Test
    fun `completed install does not offer resume and falls back to failure stage`() {
        val state = RuntimeRecoveryState(
            lastFailure = StartupFailureRecord(stage = StartupStage.MCP, kind = StartupFailureKind.CONNECTION_LOST),
        )
        val operation = RuntimeInstallOperation(
            operationId = "op",
            runtimeId = "ubuntu-node",
            abi = "arm64",
            revision = "r2",
            phase = RuntimeInstallPhase.COMPLETED,
            updatedAt = 1L,
        )

        val guide = RuntimeRepairGuidePolicy.forState(state, operation)

        assertEquals(RuntimeRepairAction.RECONNECT_EXTENSIONS, guide.action)
        assertEquals(StartupStage.MCP, guide.stage)
    }

    @Test
    fun `runtime failure restores last good or repairs when no baseline exists`() {
        val failure = StartupFailureRecord(stage = StartupStage.RUNTIME, kind = StartupFailureKind.RUNTIME_BROKEN)
        val withBaseline = RuntimeRecoveryState(
            lastFailure = failure,
            lastGood = LastKnownGoodManifest(recordedAtMs = 1L, runtimeRevision = "r1"),
        )
        val withoutBaseline = RuntimeRecoveryState(lastFailure = failure)

        assertEquals(RuntimeRepairAction.RESTORE_LAST_GOOD, RuntimeRepairGuidePolicy.forState(withBaseline).action)
        assertEquals(RuntimeRepairAction.REPAIR_RUNTIME, RuntimeRepairGuidePolicy.forState(withoutBaseline).action)
    }

    @Test
    fun `healthy state needs no repair and has no failure stage`() {
        val guide = RuntimeRepairGuidePolicy.forState(RuntimeRecoveryState())

        assertEquals(RuntimeRepairAction.NONE, guide.action)
        assertNull(guide.stage)
    }

    @Test
    fun `active safe mode restores baseline when available`() {
        val state = RuntimeRecoveryState(
            safeMode = SafeModeRecord(active = true, trigger = RuntimeRecoveryPolicy.TRIGGER_USER, reason = "手动"),
            lastGood = LastKnownGoodManifest(recordedAtMs = 1L),
        )

        assertEquals(RuntimeRepairAction.RESTORE_LAST_GOOD, RuntimeRepairGuidePolicy.forState(state).action)
    }

    @Test
    fun `interrupted install resumes from persisted trusted record after restart`() {
        val file = temporaryFolder.newFile("operation.json")
        val persisted = RuntimeInstallOperation(
            operationId = "op-2",
            runtimeId = "ubuntu-node",
            abi = "arm64",
            revision = "r3",
            phase = RuntimeInstallPhase.SWITCHING,
            updatedAt = 2L,
        )
        RuntimeInstallOperationStore(file).saveAtomic(persisted)

        // 模拟进程中断后重新冷启动：只从落盘的记录读取，不依赖内存状态。
        val recovered = RuntimeInstallOperationStore(file).load()
        assertEquals(persisted, recovered)

        val state = RuntimeRecoveryState(
            lastFailure = StartupFailureRecord(stage = StartupStage.RUNTIME, kind = StartupFailureKind.TIMEOUT),
        )
        val guide = RuntimeRepairGuidePolicy.forState(state, recovered)

        assertEquals(RuntimeRepairAction.RESUME_INSTALL, guide.action)
        assertEquals(StartupStage.RUNTIME, guide.stage)
    }

    @Test
    fun `corrupt operation record is not trusted and does not offer resume`() {
        val file = temporaryFolder.newFile("operation-corrupt.json").apply { writeText("not json") }
        val store = RuntimeInstallOperationStore(file)

        assertNull(store.load())
        assertEquals(RuntimeRepairAction.NONE, RuntimeRepairGuidePolicy.forState(RuntimeRecoveryState()).action)
        assertTrue(file.parentFile!!.listFiles().orEmpty().none { it.name == "operation-corrupt.json" })
    }

    @Test
    fun `permanent failure does not offer resume`() {
        val operation = RuntimeInstallOperation(
            operationId = "op-3",
            runtimeId = "ubuntu-node",
            abi = "arm64",
            revision = "r4",
            phase = RuntimeInstallPhase.FAILED_PERMANENT,
            updatedAt = 3L,
        )

        val guide = RuntimeRepairGuidePolicy.forState(RuntimeRecoveryState(), operation)

        assertEquals(RuntimeRepairAction.NONE, guide.action)
    }
}
