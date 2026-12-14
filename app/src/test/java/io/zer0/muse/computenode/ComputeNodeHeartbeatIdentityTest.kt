package io.zer0.muse.computenode

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.verify
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.computenode.ComputeNodeMode
import io.zer0.muse.data.computenode.ComputeNodeStatus
import io.zer0.muse.data.computenode.RemoteComputeNodeDao
import io.zer0.muse.data.computenode.RemoteComputeNodeEntity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ComputeNodeHeartbeatIdentityTest {
    private val pairing = RemoteComputeNodeEntity(
        nodeId = "fixture",
        connectionMode = ComputeNodeMode.DIRECT_TLS.wireValue,
        createdAt = 1,
        tlsFingerprint = "first",
    )
    private val currentHealth = NodeHealth(nodeVersion = "current", browserProfilesEnabled = true)

    @Test
    fun oldPairingCannotPublishSuccessOrFailureAfterRepair() = runBlocking {
        for (oldSucceeds in listOf(false, true)) {
            val replacement = pairing.copy(tlsFingerprint = "second")
            val dao = HeartbeatDao(pairing)
            val client = mockk<MuseNodeClient>(relaxed = true)
            val started = CompletableDeferred<Unit>()
            val finish = CompletableDeferred<Unit>()
            coEvery { client.health(pairing) } coAnswers {
                started.complete(Unit)
                finish.await()
                if (oldSucceeds) {
                    NodeHealth(nodeVersion = "stale")
                } else {
                    throw MuseNodeException(MuseNodeError.AUTH_REQUIRED, message = "fixture")
                }
            }
            coEvery { client.health(replacement) } returns currentHealth
            val manager = ComputeNodeManager(dao, client, this)
            val events = mutableListOf<ComputeNodeEvent>()
            val collecting = launch { manager.events.collect { events.add(it) } }
            val pending = async { manager.refresh(pairing) }
            withTimeout(5_000) { started.await() }
            dao.row.value = replacement
            assertEquals(ComputeNodeStatus.ONLINE, manager.refresh(replacement))
            finish.complete(Unit)
            assertEquals(ComputeNodeStatus.ONLINE, pending.await())
            collecting.cancelAndJoin()
            assertEquals(1, dao.statusWrites)
            assertEquals(currentHealth, manager.snapshots.value.getValue(pairing.nodeId).health)
            assertEquals(listOf(ComputeNodeEvent.Online(pairing.nodeId, currentHealth)), events)
            coVerify(exactly = 0) { client.listOutbox(any(), any()) }
            verify(exactly = 0) { client.closeTunnel(any()) }
        }
    }

    @Test
    fun samePairingIgnoresOlderProbeAndKeepsLastSeenOnLaterFailure() = runBlocking {
        val dao = HeartbeatDao(pairing)
        val client = mockk<MuseNodeClient>()
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        var attempts = 0
        coEvery { client.health(any()) } coAnswers {
            when (++attempts) {
                1 -> {
                    started.complete(Unit)
                    finish.await()
                    throw IllegalStateException("old probe")
                }
                2 -> currentHealth
                else -> throw IllegalStateException("current probe")
            }
        }
        val manager = ComputeNodeManager(dao, client, this, clock = { 200L })
        val first = async { manager.refresh(pairing) }
        withTimeout(5_000) { started.await() }
        assertEquals(ComputeNodeStatus.ONLINE, manager.refresh(pairing))
        finish.complete(Unit)
        assertEquals(ComputeNodeStatus.ONLINE, first.await())
        assertEquals(1, dao.statusWrites)
        assertEquals(ComputeNodeStatus.OFFLINE, manager.refresh(pairing))
        assertEquals(2, dao.statusWrites)
        assertEquals(200L, dao.row.value?.lastSeenAt)
    }

    @Test
    fun removedOrRestoredRowsRejectInFlightHeartbeat() = runBlocking {
        for (removed in listOf(false, true)) {
            val dao = HeartbeatDao(pairing)
            val client = mockk<MuseNodeClient>()
            val started = CompletableDeferred<Unit>()
            val finish = CompletableDeferred<Unit>()
            coEvery { client.health(pairing) } coAnswers {
                started.complete(Unit)
                finish.await()
                currentHealth
            }
            val manager = ComputeNodeManager(dao, client, this)
            val pending = async { manager.refresh(pairing) }
            withTimeout(5_000) { started.await() }
            if (removed) {
                dao.row.value = null
            } else {
                assertTrue(ProcessWriteGate.begin())
                ProcessWriteGate.end()
            }
            finish.complete(Unit)
            pending.await()
            assertEquals(0, dao.statusWrites)
            assertNull(manager.snapshots.value[pairing.nodeId])
        }
    }

    private class HeartbeatDao(initial: RemoteComputeNodeEntity) : RemoteComputeNodeDao {
        val row = MutableStateFlow<RemoteComputeNodeEntity?>(initial)
        var statusWrites = 0
        override suspend fun getAll(): List<RemoteComputeNodeEntity> = listOfNotNull(row.value)
        override fun observeAll(): Flow<List<RemoteComputeNodeEntity>> = error("unused")
        override suspend fun getById(nodeId: String): RemoteComputeNodeEntity? = row.value?.takeIf { it.nodeId == nodeId }
        override fun observeById(nodeId: String): Flow<RemoteComputeNodeEntity?> = row
        override suspend fun getDefault(): RemoteComputeNodeEntity? = error("unused")
        override suspend fun upsert(node: RemoteComputeNodeEntity) {
            row.value = node
        }
        override suspend fun updateBootstrapFields(
            nodeId: String,
            port: Int,
            token: String,
            osInfo: String,
            packs: String,
            now: Long,
        ): Int = error("unused")
        override suspend fun updateHostFingerprint(nodeId: String, fingerprint: String, now: Long): Int = error("unused")
        override suspend fun upsertAll(nodes: List<RemoteComputeNodeEntity>): Unit = error("unused")
        override suspend fun updateStatus(nodeId: String, status: String, lastSeenAt: Long, updatedAt: Long): Int {
            val current = getById(nodeId) ?: return 0
            statusWrites++
            row.value = current.copy(status = status, lastSeenAt = lastSeenAt, updatedAt = updatedAt)
            return 1
        }
        override suspend fun clearDefault(): Unit = error("unused")
        override suspend fun markDefault(nodeId: String, updatedAt: Long): Int = error("unused")
        override suspend fun deleteById(nodeId: String) {
            row.value = null
        }
        override suspend fun deleteAll() {
            row.value = null
        }
    }
}
