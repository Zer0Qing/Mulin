package io.zer0.muse.computenode

import android.database.SQLException
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.agentbot.ReconnectActionKind
import io.zer0.muse.data.agentbot.ReconnectCardPayload
import io.zer0.muse.data.computenode.ComputeNodeStatus
import io.zer0.muse.data.computenode.HeartbeatRestoreInterrupted
import io.zer0.muse.data.computenode.RemoteComputeNodeDao
import io.zer0.muse.data.computenode.RemoteComputeNodeEntity
import io.zer0.muse.data.computenode.matchesHeartbeatTarget
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 云电脑节点生命周期管理器。
 *
 * 按固定心跳轮询所有已存节点：在线状态写回 RemoteComputeNodeDao，掉线时向流内
 * 发射 ReconnectCard 事件；节点重新上线时自动补拉离线期间的 outbox 事件。
 * 所有网络调用都经 [MuseNodeClient]，因此 SSH 隧道与证书钉扎规则只有一处。
 */
class ComputeNodeManager(
    private val dao: RemoteComputeNodeDao,
    private val client: MuseNodeClient,
    private val scope: CoroutineScope,
    private val heartbeatIntervalMs: Long = DEFAULT_HEARTBEAT_INTERVAL_MS,
    private val clock: () -> Long = System::currentTimeMillis,
) : AutoCloseable {

    private val mutableEvents = MutableSharedFlow<ComputeNodeEvent>(
        extraBufferCapacity = EVENT_BUFFER_CAPACITY,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    /** 节点在线/离线、出箱事件与重连卡事件。 */
    val events: SharedFlow<ComputeNodeEvent> = mutableEvents.asSharedFlow()

    private val mutableSnapshots = MutableStateFlow<Map<String, ComputeNodeSnapshot>>(emptyMap())

    /** 各节点最近一次心跳快照，按 nodeId 索引。 */
    val snapshots: StateFlow<Map<String, ComputeNodeSnapshot>> = mutableSnapshots.asStateFlow()

    private class Probe(val node: RemoteComputeNodeEntity, val generation: Long)

    private val probeLock = Mutex()
    private val stateLock = Any()
    private val probes = mutableMapOf<String, Probe>()
    private val snapshotTargets = mutableMapOf<String, RemoteComputeNodeEntity>()
    private var loopJob: Job? = null

    /** 启动心跳循环；重复调用无副作用。 */
    fun start() {
        if (loopJob?.isActive == true) return
        loopJob = scope.launch {
            while (isActive) {
                refreshAll()
                delay(heartbeatIntervalMs)
            }
        }
    }

    /** 立即刷新全部节点。单个节点的失败不会中断其他节点。 */
    suspend fun refreshAll() {
        val nodes = try {
            dao.getAll()
        } catch (e: CancellationException) {
            throw e
        } catch (e: SQLException) {
            Logger.w(TAG, "cannot load compute nodes: " + e.javaClass.simpleName)
            return
        } catch (e: IllegalStateException) {
            Logger.w(TAG, "cannot load compute nodes: " + e.javaClass.simpleName)
            return
        }
        for (node in nodes) {
            try {
                refresh(node)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(TAG, "node refresh deferred until next heartbeat: " + e.javaClass.simpleName)
            }
        }
    }

    /** 刷新一个节点并写回状态；网络/鉴权失败会被收敛成状态值，不向调用方抛出。 */
    suspend fun refresh(node: RemoteComputeNodeEntity): ComputeNodeStatus {
        val generation = ProcessWriteGate.generation
        val probe = probeLock.withLock {
            if (ProcessWriteGate.restoring) return ComputeNodeStatus.ERROR
            val current = dao.getById(node.nodeId) ?: return ComputeNodeStatus.ERROR
            if (!current.matchesHeartbeatTarget(node) || generation != ProcessWriteGate.generation) {
                return current.computeStatus()
            }
            Probe(current, generation).also { synchronized(stateLock) { probes[node.nodeId] = it } }
        }
        return try {
            val snapshot = checkHealth(probe.node)
            val published = probeLock.withLock {
                if (!isActive(probe)) return@withLock false
                val previous = try {
                    dao.updateHeartbeatIfCurrent(probe.node, snapshot.status, clock(), probe.generation)
                } catch (interrupted: HeartbeatRestoreInterrupted) {
                    // 恢复开始后由下一轮探测读取恢复后的配对。
                    return@withLock false
                } ?: return@withLock false
                if (dao.getById(node.nodeId)?.matchesHeartbeatTarget(probe.node) != true) return@withLock false
                synchronized(stateLock) {
                    if (!isActiveLocked(probe)) return@synchronized false
                    publishHeartbeat(probe, previous.computeStatus(), snapshot)
                    true
                }
            }
            if (!published) return currentStatus(node.nodeId)
            if (snapshot.health?.browserProfilesEnabled == false && isCurrent(probe)) {
                pullOutboxQuietly(probe)
            }
            if (isCurrent(probe)) snapshot.status else currentStatus(node.nodeId)
        } finally {
            synchronized(stateLock) {
                if (probes[node.nodeId] === probe) probes.remove(node.nodeId)
            }
        }
    }

    private suspend fun checkHealth(node: RemoteComputeNodeEntity): ComputeNodeSnapshot = try {
        ComputeNodeSnapshot(node.nodeId, ComputeNodeStatus.ONLINE, client.health(node))
    } catch (e: CancellationException) {
        throw e
    } catch (e: MuseNodeException) {
        val status = if (isConfigurationFailure(e)) ComputeNodeStatus.ERROR else ComputeNodeStatus.OFFLINE
        ComputeNodeSnapshot(
            nodeId = node.nodeId,
            status = status,
            lastError = failureReason(e),
            failureStep = PairedDeviceOfflineGuide.classify(e.error),
        )
    } catch (e: IllegalStateException) {
        ComputeNodeSnapshot(
            nodeId = node.nodeId,
            status = ComputeNodeStatus.OFFLINE,
            lastError = failureReason(e),
            failureStep = ConnectionFailureStep.UNKNOWN,
        )
    }

    private fun publishHeartbeat(probe: Probe, previous: ComputeNodeStatus, snapshot: ComputeNodeSnapshot) {
        val nodeId = snapshot.nodeId
        val wasOnline = snapshotTargets[nodeId]?.matchesHeartbeatTarget(probe.node) == true &&
            mutableSnapshots.value[nodeId]?.status == ComputeNodeStatus.ONLINE
        snapshotTargets[nodeId] = probe.node
        mutableSnapshots.update { it + (nodeId to snapshot) }
        val health = snapshot.health
        if (health != null) {
            if (!wasOnline) mutableEvents.tryEmit(ComputeNodeEvent.Online(nodeId, health))
        } else if (previous != snapshot.status && previous != ComputeNodeStatus.OFFLINE) {
            mutableEvents.tryEmit(ComputeNodeEvent.Offline(nodeId, snapshot.lastError))
            if (previous == ComputeNodeStatus.ONLINE) {
                mutableEvents.tryEmit(
                    ComputeNodeEvent.ReconnectRequired(
                        nodeId = nodeId,
                        payload = ReconnectCardPayload(
                            action = ReconnectActionKind.COMPUTE_NODE,
                            taskId = nodeId,
                            reason = snapshot.lastError.take(MAX_REASON_LENGTH),
                        ),
                    ),
                )
            }
        }
    }

    private fun isActiveLocked(probe: Probe): Boolean =
        probes[probe.node.nodeId] === probe && !ProcessWriteGate.restoring && ProcessWriteGate.generation == probe.generation

    private fun isActive(probe: Probe): Boolean = synchronized(stateLock) { isActiveLocked(probe) }

    private suspend fun isCurrent(probe: Probe): Boolean =
        isActive(probe) && dao.getById(probe.node.nodeId)?.matchesHeartbeatTarget(probe.node) == true && isActive(probe)

    private suspend fun currentStatus(nodeId: String): ComputeNodeStatus =
        if (ProcessWriteGate.restoring) ComputeNodeStatus.ERROR else dao.getById(nodeId)?.computeStatus() ?: ComputeNodeStatus.ERROR

    private fun RemoteComputeNodeEntity.computeStatus(): ComputeNodeStatus =
        ComputeNodeStatus.fromWire(status) ?: ComputeNodeStatus.UNINITIALIZED

    /** 刷新指定节点；节点不存在时抛出 [MuseNodeException]。 */
    suspend fun refresh(nodeId: String): ComputeNodeStatus {
        val node = dao.getById(nodeId) ?: throw MuseNodeException(
            error = MuseNodeError.NODE_NOT_CONFIGURED,
            message = "compute node not found: " + nodeId,
        )
        return refresh(node)
    }

    /** 拉取 since 之后的新 outbox 事件并发射；返回本次事件列表。 */
    suspend fun pullOutbox(nodeId: String): List<OutboxEvent> {
        val node = dao.getById(nodeId) ?: throw MuseNodeException(
            error = MuseNodeError.NODE_NOT_CONFIGURED,
            message = "compute node not found: " + nodeId,
        )
        // The server removes acknowledged files and does not paginate; rereading retained items is
        // required so an event that failed local publication remains retryable in this process.
        val page = client.listOutbox(node, since = 0L)
        if (page.events.isNotEmpty()) {
            mutableEvents.emit(ComputeNodeEvent.OutboxReceived(nodeId, page.events))
        }
        return page.events
    }

    /** 确认已消费的 outbox 事件，返回服务端清理条数。 */
    suspend fun acknowledgeOutbox(nodeId: String, eventIds: List<String>): Int {
        if (eventIds.isEmpty()) return 0
        val node = dao.getById(nodeId) ?: throw MuseNodeException(
            error = MuseNodeError.NODE_NOT_CONFIGURED,
            message = "compute node not found: " + nodeId,
        )
        return client.ackOutbox(node, eventIds)
    }

    override fun close() {
        loopJob?.cancel()
        loopJob = null
    }

    private suspend fun pullOutboxQuietly(probe: Probe) {
        val nodeId = probe.node.nodeId
        try {
            // 使用已探测的配对。重读节点后借用新配对会把旧心跳变成新请求。
            val page = client.listOutbox(probe.node, since = 0L)
            if (page.events.isNotEmpty() && isCurrent(probe)) {
                synchronized(stateLock) {
                    if (isActiveLocked(probe)) mutableEvents.tryEmit(ComputeNodeEvent.OutboxReceived(nodeId, page.events))
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: MuseNodeException) {
            // 心跳成功但 outbox 拉取失败：记录即可，下一轮心跳会重新拉取。
            Logger.w(TAG, "outbox pull failed for node " + nodeId + ": " + e.javaClass.simpleName)
        } catch (e: IllegalStateException) {
            Logger.w(TAG, "outbox pull failed for node " + nodeId + ": " + e.javaClass.simpleName)
        }
    }

    internal fun forgetSnapshot(nodeId: String) {
        synchronized(stateLock) {
            probes.remove(nodeId)
            snapshotTargets.remove(nodeId)
            mutableSnapshots.update { it - nodeId }
        }
        client.closeTunnel(nodeId)
    }

    private fun isConfigurationFailure(e: Exception): Boolean {
        val error = (e as? MuseNodeException)?.error ?: return false
        return error == MuseNodeError.AUTH_REQUIRED ||
            error == MuseNodeError.TLS_FINGERPRINT_MISMATCH ||
            error == MuseNodeError.NODE_NOT_CONFIGURED
    }

    private fun failureReason(e: Exception): String = when (e) {
        is MuseNodeException -> e.error.name + ": " + e.message.orEmpty()
        else -> "connection failed: " + e.javaClass.simpleName
    }

    private companion object {
        private const val TAG = "ComputeNodeManager"
        private const val DEFAULT_HEARTBEAT_INTERVAL_MS = 30_000L
        private const val EVENT_BUFFER_CAPACITY = 32
        private const val MAX_REASON_LENGTH = 160
    }
}

/** 节点心跳快照；health 为空表示最近一次心跳失败。 */
data class ComputeNodeSnapshot(
    val nodeId: String,
    val status: ComputeNodeStatus,
    val health: NodeHealth? = null,
    val lastError: String = "",
    /** 最近一次失败卡在哪一步，供状态条分行说明「等电脑上线 / 在电脑开启 / 更新旧端」。 */
    val failureStep: ConnectionFailureStep = ConnectionFailureStep.NONE,
)

/** 节点生命周期事件。 */
sealed interface ComputeNodeEvent {
    data class Online(val nodeId: String, val health: NodeHealth) : ComputeNodeEvent

    data class Offline(val nodeId: String, val reason: String) : ComputeNodeEvent

    data class ReconnectRequired(val nodeId: String, val payload: ReconnectCardPayload) : ComputeNodeEvent

    data class OutboxReceived(val nodeId: String, val events: List<OutboxEvent>) : ComputeNodeEvent
}
