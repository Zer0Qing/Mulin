package io.zer0.muse.computenode

import io.zer0.muse.data.computenode.ComputeNodeStatus
import io.zer0.muse.data.computenode.ExecutionPlace
import io.zer0.muse.data.computenode.RemoteComputeNodeEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * 运行内执行位置固定的契约。
 *
 * 覆盖：自动分配首次实际执行后在同一运行内复用、显式选择不被自动覆盖、
 * 断线不静默换机、授权/环境版本/工作区变化阻塞、绑定持久化后不含凭据与私有路径。
 */
class ExecutionEnvironmentPinTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun autoPinsFirstActualPlaceAndReusesItWithinTheSameRun() = runBlocking {
        val nodes = mutableListOf(node("first", isDefault = true), node("second"))
        val snapshots = mutableMapOf("first" to readySnapshot("first"), "second" to readySnapshot("second"))
        val router = router(nodes, snapshots)
        val store = ExecutionRunBindingStore(File(temporaryFolder.root, "pin"))
        val identity = ExecutionRunIdentity(taskId = "task-1", runId = "run-1", sessionId = "session-1", workspaceScope = "workspace-a")

        val first = resolve(router, "auto", TaskCategory.PYTHON, identity, store = store) as ExecutionRunOutcome.Ready
        assertEquals(ComputeTarget.RemoteNode("first"), first.target)
        assertFalse(first.reused)
        assertEquals("node:first", store.find(identity.key)?.place)

        // 另一台成为默认、原节点仍在线：同一运行沿用固定位置
        nodes[0] = nodes[0].copy(isDefault = false)
        nodes[1] = nodes[1].copy(isDefault = true)
        val second = resolve(router, "auto", TaskCategory.PYTHON, identity, store = store) as ExecutionRunOutcome.Ready
        assertEquals(ComputeTarget.RemoteNode("first"), second.target)
        assertTrue(second.reused)
    }

    @Test
    fun pinnedOfflineNodeBlocksWithoutSwitchingToPhoneOrAnotherComputer() = runBlocking {
        val nodes = mutableListOf(node("first", isDefault = true), node("second"))
        val snapshots = mutableMapOf("first" to readySnapshot("first"), "second" to readySnapshot("second"))
        val router = router(nodes, snapshots)
        val store = ExecutionRunBindingStore(File(temporaryFolder.root, "offline"))
        val identity = ExecutionRunIdentity(taskId = "task-2", runId = "run-2", sessionId = "session-2", workspaceScope = "workspace-a")
        resolve(router, "auto", TaskCategory.PYTHON, identity, store = store)

        snapshots["first"] = ComputeNodeSnapshot("first", ComputeNodeStatus.OFFLINE)
        val blocked = resolve(router, "auto", TaskCategory.PYTHON, identity, store = store) as ExecutionRunOutcome.Blocked
        assertEquals(ExecutionRunBlockReason.OFFLINE, blocked.reason)
        assertEquals(ExecutionPlace.PairedComputer("first"), blocked.place)
        assertTrue(blocked.message.contains("不会切换"))
        assertFalse(blocked.message.contains("encrypted-test-token"))
        assertFalse(blocked.message.contains("first.example.test"))
    }

    @Test
    fun explicitSelectionIsNeverOverriddenByAutoPin() = runBlocking {
        val nodes = mutableListOf(node("first", isDefault = true), node("second"))
        val snapshots = mutableMapOf("first" to readySnapshot("first"), "second" to readySnapshot("second"))
        val router = router(nodes, snapshots)
        val store = ExecutionRunBindingStore(File(temporaryFolder.root, "explicit"))
        val identity = ExecutionRunIdentity(taskId = "task-3", runId = "run-3", sessionId = "session-3", workspaceScope = "workspace-a")
        val pinned = resolve(router, "auto", TaskCategory.PYTHON, identity, store = store) as ExecutionRunOutcome.Ready
        assertEquals(ComputeTarget.RemoteNode("first"), pinned.target)

        // 显式选择手机：不被先前的自动固定改回电脑
        val explicitLocal = resolve(router, "local", TaskCategory.PYTHON, identity, explicit = true, store = store) as ExecutionRunOutcome.Ready
        assertEquals(ComputeTarget.LocalProot, explicitLocal.target)
        assertTrue(explicitLocal.explicit)
        assertEquals("local", store.find(identity.key)?.place)

        val nextAuto = resolve(router, "auto", TaskCategory.PYTHON, identity, store = store) as ExecutionRunOutcome.Ready
        assertEquals(ComputeTarget.LocalProot, nextAuto.target)
        assertTrue(nextAuto.reused)

        // 显式迁移回指定电脑：显式选择优先，并改写运行绑定
        val explicitNode = resolve(router, "node:second", TaskCategory.PYTHON, identity, explicit = true, store = store) as ExecutionRunOutcome.Ready
        assertEquals(ComputeTarget.RemoteNode("second"), explicitNode.target)
        assertEquals("node:second", store.find(identity.key)?.place)
    }

    @Test
    fun authorizationEnvironmentAndWorkspaceChangesBlockInsteadOfMoving() = runBlocking {
        val nodes = mutableListOf(node("first", isDefault = true), node("second"))
        val snapshots = mutableMapOf("first" to readySnapshot("first"), "second" to readySnapshot("second"))
        val router = router(nodes, snapshots)
        val store = ExecutionRunBindingStore(File(temporaryFolder.root, "changes"))
        val identity = ExecutionRunIdentity(taskId = "task-4", runId = "run-4", sessionId = "session-4", workspaceScope = "workspace-a")
        resolve(router, "auto", TaskCategory.PYTHON, identity, store = store)

        // 配对或授权变化：不自动换机
        nodes[0] = nodes[0].copy(encryptedNodeToken = "changed-token")
        val pairingBlocked = resolve(router, "auto", TaskCategory.PYTHON, identity, store = store) as ExecutionRunOutcome.Blocked
        assertEquals(ExecutionRunBlockReason.AUTHORIZATION_CHANGED, pairingBlocked.reason)
        val sameTarget = resolve(router, "node:first", TaskCategory.PYTHON, identity, explicit = true, store = store)
        assertEquals(ExecutionRunBlockReason.AUTHORIZATION_CHANGED, (sameTarget as ExecutionRunOutcome.Blocked).reason)
        nodes[0] = nodes[0].copy(encryptedNodeToken = "encrypted-test-token")

        // 运行环境版本变化：不静默沿用
        snapshots["first"] = readySnapshot("first", nodeVersion = "v23.0.0")
        val environmentBlocked = resolve(router, "auto", TaskCategory.PYTHON, identity, store = store) as ExecutionRunOutcome.Blocked
        assertEquals(ExecutionRunBlockReason.ENVIRONMENT_CHANGED, environmentBlocked.reason)
        snapshots["first"] = readySnapshot("first")

        // 工作区或材料位置变化：不静默沿用
        val otherWorkspace = identity.copy(workspaceScope = "workspace-b")
        val workspaceBlocked = resolve(router, "auto", TaskCategory.PYTHON, otherWorkspace, store = store) as ExecutionRunOutcome.Blocked
        assertEquals(ExecutionRunBlockReason.WORKSPACE_CHANGED, workspaceBlocked.reason)
    }

    @Test
    fun autoShellExecutionPinsPhoneForTheRestOfTheRun() = runBlocking {
        val nodes = mutableListOf(node("first", isDefault = true))
        val snapshots = mutableMapOf("first" to readySnapshot("first"))
        val router = router(nodes, snapshots)
        val store = ExecutionRunBindingStore(File(temporaryFolder.root, "phone"))
        val identity = ExecutionRunIdentity(taskId = "task-5", runId = "run-5", sessionId = "session-5", workspaceScope = "workspace-a")

        val shell = resolve(router, "auto", TaskCategory.SHELL, identity, store = store, localEnvironmentVersion = "runtime-1") as ExecutionRunOutcome.Ready
        assertEquals(ComputeTarget.LocalProot, shell.target)
        assertEquals("local", store.find(identity.key)?.place)

        // 同一运行后续的脚本类别即使偏好云端，也沿用已固定的手机位置
        val script = resolve(router, "auto", TaskCategory.PYTHON, identity, store = store, localEnvironmentVersion = "runtime-1") as ExecutionRunOutcome.Ready
        assertEquals(ComputeTarget.LocalProot, script.target)
        assertTrue(script.reused)
    }

    @Test
    fun runBindingSurvivesRestartAndStoresNoCredentials() = runBlocking {
        val directory = File(temporaryFolder.root, "restart")
        val nodes = mutableListOf(node("first", isDefault = true), node("second"))
        val snapshots = mutableMapOf("first" to readySnapshot("first"), "second" to readySnapshot("second"))
        val router = router(nodes, snapshots)
        val identity = ExecutionRunIdentity(taskId = "task-6", runId = "run-6", sessionId = "session-6", workspaceScope = "workspace-a")
        resolve(router, "auto", TaskCategory.PYTHON, identity, store = ExecutionRunBindingStore(directory))

        val reopened = ExecutionRunBindingStore(directory)
        nodes[0] = nodes[0].copy(isDefault = false)
        nodes[1] = nodes[1].copy(isDefault = true)
        val next = resolve(router, "auto", TaskCategory.PYTHON, identity, store = reopened) as ExecutionRunOutcome.Ready
        assertEquals(ComputeTarget.RemoteNode("first"), next.target)
        assertTrue(next.reused)

        val text = File(directory, "run-bindings.json").readText()
        assertNotNull(text)
        assertFalse(text.contains("encrypted-test-token"))
        assertFalse(text.contains("first.example.test"))
        assertFalse(text.contains("workspace-a"))
    }

    @Test
    fun foregroundCallsWithoutRunIdentityAreNotPinned() = runBlocking {
        val nodes = mutableListOf(node("first", isDefault = true), node("second"))
        val snapshots = mutableMapOf("first" to readySnapshot("first"), "second" to readySnapshot("second"))
        val router = router(nodes, snapshots)
        val store = ExecutionRunBindingStore(File(temporaryFolder.root, "foreground"))
        val identity = ExecutionRunIdentity(sessionId = "session-7")
        assertFalse(identity.pinning)

        val first = resolve(router, "auto", TaskCategory.PYTHON, identity, store = store) as ExecutionRunOutcome.Ready
        assertEquals(ComputeTarget.RemoteNode("first"), first.target)
        assertFalse(first.reused)

        snapshots["first"] = ComputeNodeSnapshot("first", ComputeNodeStatus.OFFLINE)
        val fallback = resolve(router, "auto", TaskCategory.PYTHON, identity, store = store) as ExecutionRunOutcome.Ready
        assertEquals(ComputeTarget.RemoteNode("second"), fallback.target)
    }

    @Test
    fun noPinWhenStoreUnavailableOrExplicitMigrationFromBlockedBinding() = runBlocking {
        val nodes = mutableListOf(node("first", isDefault = true), node("second"))
        val snapshots = mutableMapOf("first" to readySnapshot("first"), "second" to readySnapshot("second"))
        val router = router(nodes, snapshots)
        val identity = ExecutionRunIdentity(taskId = "task-9", runId = "run-9", sessionId = "session-9", workspaceScope = "workspace-a")

        // 无账本时保持动态路由，不固定
        val unpinned = resolve(router, "auto", TaskCategory.PYTHON, identity, store = null) as ExecutionRunOutcome.Ready
        assertEquals(ComputeTarget.RemoteNode("first"), unpinned.target)
        assertFalse(unpinned.reused)

        // 显式迁移到另一台电脑，即使旧固定位置已离线
        val store = ExecutionRunBindingStore(File(temporaryFolder.root, "migrate"))
        resolve(router, "auto", TaskCategory.PYTHON, identity, store = store)
        snapshots["first"] = ComputeNodeSnapshot("first", ComputeNodeStatus.OFFLINE)
        val migrated = resolve(router, "node:second", TaskCategory.PYTHON, identity, explicit = true, store = store) as ExecutionRunOutcome.Ready
        assertEquals(ComputeTarget.RemoteNode("second"), migrated.target)
        assertEquals("node:second", store.find(identity.key)?.place)
        val afterMigration = resolve(router, "auto", TaskCategory.PYTHON, identity, store = store) as ExecutionRunOutcome.Ready
        assertEquals(ComputeTarget.RemoteNode("second"), afterMigration.target)
        assertTrue(afterMigration.reused)
    }

    @Test
    fun explicitOfflineComputerIsBlockedWithoutPhoneFallback() = runBlocking {
        val nodes = mutableListOf(node("offline", status = ComputeNodeStatus.OFFLINE))
        val snapshots = mutableMapOf("offline" to ComputeNodeSnapshot("offline", ComputeNodeStatus.OFFLINE))
        val router = router(nodes, snapshots)
        val store = ExecutionRunBindingStore(File(temporaryFolder.root, "explicit-offline"))
        val identity = ExecutionRunIdentity(taskId = "task-8", runId = "run-8", sessionId = "session-8", workspaceScope = "workspace-a")

        val blocked = resolve(router, "node:offline", TaskCategory.PYTHON, identity, explicit = true, store = store) as ExecutionRunOutcome.Blocked
        assertEquals(ExecutionRunBlockReason.OFFLINE, blocked.reason)
        assertEquals(ExecutionPlace.PairedComputer("offline"), blocked.place)
        assertTrue(blocked.message.contains("不会切换"))
    }

    private suspend fun resolve(
        router: ComputeTargetRouter,
        requested: String,
        category: TaskCategory,
        identity: ExecutionRunIdentity,
        explicit: Boolean = false,
        store: ExecutionRunBindingStore?,
        localEnvironmentVersion: String = "",
    ): ExecutionRunOutcome = ExecutionEnvironmentGate.resolve(
        router = router,
        requested = requested,
        taskCategory = category,
        identity = identity,
        explicit = explicit,
        store = store,
        localEnvironmentVersion = localEnvironmentVersion,
    )

    private fun router(
        nodes: List<RemoteComputeNodeEntity>,
        snapshots: Map<String, ComputeNodeSnapshot>,
    ): ComputeTargetRouter = ComputeTargetRouter(
        nodeProvider = { nodes.toList() },
        snapshotProvider = { snapshots.toMap() },
    )

    private fun node(
        id: String,
        status: ComputeNodeStatus = ComputeNodeStatus.ONLINE,
        isDefault: Boolean = false,
        name: String = "Station $id",
    ): RemoteComputeNodeEntity = RemoteComputeNodeEntity(
        nodeId = id,
        name = name,
        host = "$id.example.test",
        status = status.wireValue,
        isDefault = isDefault,
        encryptedNodeToken = "encrypted-test-token",
        createdAt = 1L,
    )

    private fun readySnapshot(
        id: String,
        nodeVersion: String = "v22.0.0",
        pythonVersion: String = "3.12.0",
    ): ComputeNodeSnapshot = ComputeNodeSnapshot(
        nodeId = id,
        status = ComputeNodeStatus.ONLINE,
        health = NodeHealth(nodeVersion = nodeVersion, pythonVersion = pythonVersion, packs = listOf("core")),
    )
}
