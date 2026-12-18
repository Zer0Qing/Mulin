package io.zer0.muse.computenode

import com.jcraft.jsch.JSchException
import io.zer0.common.Logger
import io.zer0.muse.data.SecureKeyCipher
import io.zer0.muse.data.SecureKeyStore
import io.zer0.muse.data.computenode.RemoteComputeNodeEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

/**
 * SSH 本地端口转发管理器。
 *
 * 每个节点按需维持一条到 127.0.0.1:daemonPort 的 SSH 隧道；连接中断后按指数退避
 * 重建会话，直到调用方显式关闭。退出时必须调用 [close] 或 [closeAll]，否则
 * JSch 的后台线程会继续持有 socket。
 */
class SshTunnelManager internal constructor(
    private val scope: CoroutineScope,
    private val cipher: SecureKeyCipher,
    private val dispatcher: CoroutineDispatcher,
    private val connect: (SshConnectionSpec) -> SshTunnelConnection,
) : AutoCloseable {
    constructor(scope: CoroutineScope, cipher: SecureKeyCipher = SecureKeyStore) :
        this(scope, cipher, Dispatchers.IO, ::connectSshTunnel)

    private val tunnels = ConcurrentHashMap<String, TunnelHandle>()
    private val lock = Any()

    /**
     * 确保节点的隧道存在并返回其状态流。
     *
     * 同一 nodeId 已存在活动隧道时直接复用；上次以 [SshTunnelState.Failed] 结束时
     * 会重新建立（用户修正凭据后无需先手动 close）。
     */
    suspend fun ensureTunnel(node: RemoteComputeNodeEntity, remotePort: Int = node.daemonPort): StateFlow<SshTunnelState> =
        ensureHandle(node, remotePort).state

    private suspend fun ensureHandle(node: RemoteComputeNodeEntity, remotePort: Int): TunnelHandle {
        val existing = tunnels[node.nodeId]
        if (existing != null && existing.remotePort == remotePort &&
            existing.spec.hostKeyFingerprint == node.tlsFingerprint &&
            existing.job.isActive && existing.state.value !is SshTunnelState.Failed
        ) {
            return existing
        }
        val spec = node.toSshConnectionSpec(cipher)
        return start(node.nodeId, spec, remotePort)
    }

    /** 用已解析的连接参数建立隧道，适合扫码配对后直接调用。 */
    fun ensureTunnel(nodeId: String, spec: SshConnectionSpec, remotePort: Int): StateFlow<SshTunnelState> =
        start(nodeId, spec, remotePort).state

    /** 等待隧道可用并返回本地端口；超时或认证失败会抛出异常。 */
    suspend fun awaitLocalPort(
        node: RemoteComputeNodeEntity,
        remotePort: Int = node.daemonPort,
        timeoutMs: Long = DEFAULT_AWAIT_TIMEOUT_MS,
    ): Int {
        val handle = ensureHandle(node, remotePort)
        val current = handle.state.awaitTunnelResult(timeoutMs) { observed ->
            synchronized(lock) {
                handle.state.value === observed &&
                    (
                        observed == SshTunnelState.Idle ||
                            tunnels[node.nodeId] === handle && (observed is SshTunnelState.Failed || handle.job.isActive)
                        )
            }
        }
        return when (current) {
            is SshTunnelState.Active -> current.localPort
            is SshTunnelState.Failed -> throw SshBootstrapException("SSH tunnel failed: " + current.reason)
            is SshTunnelState.Idle,
            is SshTunnelState.Connecting,
            is SshTunnelState.Reconnecting,
            -> throw SshBootstrapException("SSH tunnel did not become active")
        }
    }

    fun state(nodeId: String): StateFlow<SshTunnelState>? = tunnels[nodeId]?.state

    /** 关闭一个节点的隧道并释放 session。 */
    fun close(nodeId: String) {
        val handle = synchronized(lock) {
            tunnels.remove(nodeId)?.also { it.state.value = SshTunnelState.Idle }
        }
        handle?.job?.cancel()
    }

    fun closeAll() {
        tunnels.keys.toList().forEach(::close)
    }

    override fun close() = closeAll()

    private fun start(nodeId: String, spec: SshConnectionSpec, remotePort: Int): TunnelHandle {
        val (handle, superseded) = synchronized(lock) {
            val existing = tunnels[nodeId]
            if (existing != null && existing.remotePort == remotePort &&
                existing.spec.hostKeyFingerprint == spec.hostKeyFingerprint && !existing.job.isCompleted &&
                existing.state.value !is SshTunnelState.Failed
            ) {
                return existing
            }
            val next = TunnelHandle(nodeId, spec, remotePort)
            next.job = scope.launch(dispatcher, start = CoroutineStart.LAZY) { runLoop(next) }
            tunnels[nodeId] = next
            existing?.state?.value = SshTunnelState.Idle
            next.job.invokeOnCompletion {
                synchronized(lock) {
                    if (tunnels[nodeId] === next && next.state.value !is SshTunnelState.Failed) {
                        tunnels.remove(nodeId)
                        next.state.value = SshTunnelState.Idle
                    }
                }
            }
            next to existing
        }
        superseded?.job?.cancel()
        handle.job.start()
        return handle
    }

    private fun publish(handle: TunnelHandle, state: SshTunnelState): Boolean = synchronized(lock) {
        if (tunnels[handle.nodeId] !== handle || !handle.job.isActive) return false
        handle.state.value = state
        true
    }

    private suspend fun runLoop(handle: TunnelHandle) {
        var attempt = 0
        while (publish(handle, SshTunnelState.Connecting)) {
            var connection: SshTunnelConnection? = null
            val retryDelay: Long
            try {
                val opened = connect(handle.spec)
                connection = opened
                if (!handle.job.isActive || tunnels[handle.nodeId] !== handle) return
                val localPort = opened.forward(handle.remotePort)
                if (!publish(handle, SshTunnelState.Active(localPort, handle.remotePort))) return
                attempt = 0
                while (currentCoroutineContext().isActive && opened.isConnected) {
                    delay(HEALTH_CHECK_INTERVAL_MS)
                }
                if (!currentCoroutineContext().isActive) return
                throw JSchException("SSH session closed")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!handle.job.isActive || tunnels[handle.nodeId] !== handle) return
                val reason = sshFailureReason(e)
                Logger.w(TAG, "tunnel interrupted: " + reason)
                if (isFatalAuthFailure(e) || (e !is JSchException && e.cause !is JSchException && e !is IllegalStateException)) {
                    publish(handle, SshTunnelState.Failed(reason))
                    return
                }
                attempt += 1
                retryDelay = backoffDelayMs(attempt)
                if (!publish(handle, SshTunnelState.Reconnecting(attempt, retryDelay, reason))) return
            } finally {
                // 连接和转发可能在取消后才返回，由同一调用者完成释放。
                runCatching { connection?.disconnect() }
                    .onFailure { Logger.w(TAG, "无法释放 SSH 隧道连接", it) }
            }
            delay(retryDelay)
        }
    }

    private fun backoffDelayMs(attempt: Int): Long {
        val exponent = (attempt - 1).coerceIn(0, MAX_BACKOFF_EXPONENT)
        return (BASE_RETRY_DELAY_MS shl exponent).coerceAtMost(MAX_RETRY_DELAY_MS)
    }

    private fun isFatalAuthFailure(e: Exception): Boolean {
        val jsch = e as? JSchException ?: e.cause as? JSchException ?: return false
        val message = jsch.message?.lowercase() ?: return false
        return message.contains("auth fail") ||
            message.contains("auth cancel") ||
            message.contains("auth reject") ||
            message.contains("userauth") ||
            message.contains("invalid privatekey") ||
            message.contains("invalid private key") ||
            message.contains("host key") ||
            message.contains("hostkey")
    }

    private class TunnelHandle(
        val nodeId: String,
        val spec: SshConnectionSpec,
        val remotePort: Int,
    ) {
        val state = MutableStateFlow<SshTunnelState>(SshTunnelState.Connecting)
        lateinit var job: Job
    }

    private companion object {
        private const val TAG = "SshTunnelManager"
        private const val BASE_RETRY_DELAY_MS = 1_000L
        private const val MAX_RETRY_DELAY_MS = 60_000L
        private const val MAX_BACKOFF_EXPONENT = 6
        private const val HEALTH_CHECK_INTERVAL_MS = 5_000L
        private const val DEFAULT_AWAIT_TIMEOUT_MS = 30_000L
    }
}

internal interface SshTunnelConnection {
    val isConnected: Boolean
    fun forward(remotePort: Int): Int
    fun disconnect()
}

private fun connectSshTunnel(spec: SshConnectionSpec): SshTunnelConnection {
    val session = SshSessions.connect(spec)
    return object : SshTunnelConnection {
        override val isConnected: Boolean get() = session.isConnected
        override fun forward(remotePort: Int): Int = session.setPortForwardingL(0, "127.0.0.1", remotePort)
        override fun disconnect() = session.disconnect()
    }
}

/** SSH 隧道生命周期状态。 */
sealed interface SshTunnelState {
    data object Idle : SshTunnelState

    data object Connecting : SshTunnelState

    data class Active(val localPort: Int, val remotePort: Int) : SshTunnelState

    data class Reconnecting(val attempt: Int, val delayMs: Long, val reason: String) : SshTunnelState

    data class Failed(val reason: String) : SshTunnelState
}

/** 隧道自身超时按连接失败处理，外层取消仍由调用方接收。 */
internal suspend fun StateFlow<SshTunnelState>.awaitTunnelResult(
    timeoutMs: Long,
    accepts: (SshTunnelState) -> Boolean = { true },
): SshTunnelState = withTimeoutOrNull(timeoutMs) {
    first { (it is SshTunnelState.Active || it is SshTunnelState.Failed || it == SshTunnelState.Idle) && accepts(it) }
} ?: throw SshBootstrapException("SSH tunnel timed out")
