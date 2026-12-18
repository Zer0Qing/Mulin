package io.zer0.muse.terminal

import android.content.Context
import io.zer0.common.Logger
import io.zer0.muse.util.GlobalCoroutineExceptionHandler
import io.zer0.muse.workspace.WorkspaceLocation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File

/**
 * v2.x 终端:会话管理器 —— 常驻 shell 会话,输出流式回传 UI。
 *
 * 双引擎:
 *  - **PTY 引擎**(首选,[Pty] native 就绪时):真伪终端,forkpty 自编译实现;
 *    交互式程序、Ctrl-C 信号、窗口尺寸全支持;
 *  - **管道引擎**(兜底,无 native 库时):`/system/bin/sh` + ProcessBuilder,
 *    零原生依赖,基础命令可用。
 *
 * 观察者与输入权:
 *  - 界面进入时 [attach],同步取得当前 generation 的有界输出快照([TerminalSnapshot])与唯一观察者标识;
 *    之后只把快照之后的增量交给这个观察者。
 *  - 只有当前观察者能 [Attachment.write]、[Attachment.resize]、[Attachment.interrupt];
 *    新观察者 attach 或旧观察者 detach 后,旧句柄全部失效,也不会影响新观察者。
 *  - 离开页面只调用 [Attachment.detach]:进程继续运行,尚未写入的排队输入被撤销且不会重发。
 *  - [stop] 是显式的停止进程;[restart] 是显式重启;进程自然退出或退出状态未知后不会自动重开或重跑命令。
 *
 * 线程模型:输出读取在 IO 协程;回调 [Listener] 由调用方决定线程(UI 侧自行切主线程)。
 */
class TerminalSessionManager internal constructor(private val openTransport: () -> TerminalTransport) {
    constructor(appContext: Context) : this({ startTransport(appContext) })

    /** 会话结束的原因:正常退出、用户显式停止、退出状态未知、启动失败。 */
    enum class End { EXITED, STOPPED_BY_USER, EXIT_UNKNOWN, START_FAILED }

    data class State(
        val generation: Long = 0,
        val running: Boolean = false,
        val isPty: Boolean = false,
        val exitCode: Int? = null,
        val end: End? = null,
        /** 最近一次收到输出的时间；尚无输出时为 0。 */
        val lastOutputAt: Long = 0L,
    )

    /**
     * 一次界面观察。现观察者可以写输入；观察者离开或换代后此对象仍可安全调用，
     * 但写/中断/缩放/挂断都不会影响新的观察者。
     */
    class Attachment internal constructor(
        val id: Long,
        val generation: Long,
        val snapshot: TerminalSnapshot,
        private val manager: TerminalSessionManager,
    ) {
        fun write(text: String): Deferred<TerminalWriteResult>? = manager.write(this, text)

        fun resize(rows: Int, cols: Int) = manager.resize(this, rows, cols)

        fun interrupt(): Boolean = manager.interrupt(this)

        fun detach() = manager.detach(this)
    }

    interface Listener {
        /** attach 时同步回调一次,必须先于任何增量输出到达。 */
        fun onSnapshot(attachment: Attachment, snapshot: TerminalSnapshot)

        /** 快照之后的新增输出;[sequence] 是追加此块后的累计字节数。 */
        fun onOutput(attachmentId: Long, generation: Long, sequence: Long, bytes: ByteArray)
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + GlobalCoroutineExceptionHandler)
    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()
    private var session: Session? = null
    private var nextAttachmentId = 0L

    /**
     * 只在从未启动过时启动首个会话。进程退出、退出未知或被停止后不自动重开,
     * 必须由用户显式调用 [restart]。
     */
    @Synchronized
    fun ensureStarted() {
        if (session == null && _state.value.generation == 0L) startLocked()
    }

    @Synchronized
    fun restart() {
        session?.let { old ->
            old.running = false
            old.attachment?.let { old.input.revoke(it.id) }
            old.attachment = null
            old.listener = null
            old.input.stop()
            runCatching { old.transport.stop() }.onFailure { Logger.w(TAG, "无法停止旧终端会话", it) }
        }
        session = null
        startLocked()
    }

    /**
     * 显式停止当前进程:与离开查看(只释放观察者)不同,它终止 shell 并标记为用户停止,
     * 不会自动重开。没有运行中的进程时返回 false。
     */
    @Synchronized
    fun stop(): Boolean {
        val current = session ?: return false
        if (!current.running || current.stopRequested) return false
        current.stopRequested = true
        current.running = false
        current.attachment?.let { current.input.revoke(it.id) }
        current.attachment = null
        current.listener = null
        current.input.stop()
        runCatching { current.transport.stop() }.onFailure { Logger.w(TAG, "无法停止终端进程", it) }
        _state.value = State(
            generation = current.generation,
            running = false,
            isPty = current.isPty,
            exitCode = null,
            end = End.STOPPED_BY_USER,
            lastOutputAt = current.output.latestOutputAt,
        )
        return true
    }

    /**
     * 接入观察者:先交付当前 generation 的有界输出快照,再把后续增量交给这个观察者。
     * 新观察者立即取得输入权,旧观察者的排队输入被撤销且不会再收到输出。
     */
    @Synchronized
    fun attach(listener: Listener): Attachment? {
        val current = session ?: return null
        if (!current.running) return null
        current.attachment?.let { previous -> current.input.revoke(previous.id) }
        val id = ++nextAttachmentId
        val snapshot = current.output.snapshot(
            generation = current.generation,
            maxBytes = SNAPSHOT_LIMIT_BYTES,
            unreadSince = current.detachedSequence,
            detachedSince = current.detachedAt,
        )
        // 新观察者已经看到全部保留输出，离开期间未读计数和离开时间从此刻重新计。
        current.detachedSequence = snapshot.sequence
        current.detachedAt = 0L
        val attachment = Attachment(id, current.generation, snapshot, this)
        current.attachment = attachment
        current.listener = listener
        try {
            listener.onSnapshot(attachment, snapshot)
        } catch (error: Exception) {
            Logger.w(TAG, "终端快照回调失败", error)
        }
        return attachment
    }

    /** 离开查看:只释放这个观察者的监听与输入权,不停止进程。 */
    @Synchronized
    fun detach(attachment: Attachment) {
        val current = session ?: return
        if (current.attachment !== attachment) return
        current.attachment = null
        current.listener = null
        current.input.revoke(attachment.id)
        current.detachedAt = System.currentTimeMillis()
        current.detachedSequence = current.output.sequence
    }

    @Synchronized
    internal fun write(attachment: Attachment, text: String): Deferred<TerminalWriteResult>? {
        val current = session ?: return null
        if (!current.running || current.attachment !== attachment || attachment.generation != current.generation) return null
        return current.input.offer(text, owner = attachment.id)
    }

    @Synchronized
    internal fun resize(attachment: Attachment, rows: Int, cols: Int) {
        val current = session ?: return
        if (!current.running || current.attachment !== attachment) return
        current.transport.resize(rows, cols)
    }

    @Synchronized
    internal fun interrupt(attachment: Attachment): Boolean {
        val current = session ?: return false
        if (!current.running || current.attachment !== attachment) return false
        return current.transport.interrupt()
    }

    @Synchronized
    private fun isInputOwner(current: Session, owner: Any?): Boolean =
        owner is Long && session === current && current.running && current.attachment?.id == owner

    private fun startLocked() {
        val generation = _state.value.generation + 1
        val transport = runCatching(openTransport).onFailure { Logger.w(TAG, "终端启动失败", it) }.getOrNull()
        if (transport == null) {
            _state.value = State(generation = generation, end = End.START_FAILED)
            return
        }
        val current = Session(generation, transport, transport is PtyTerminalTransport)
        session = current
        _state.value = State(generation = generation, running = true, isPty = current.isPty)
        val writer = scope.launch {
            current.input.consume(
                accept = { owner -> isInputOwner(current, owner) },
                write = { owner, bytes ->
                    transport.write(bytes) { isInputOwner(current, owner) && current.input.isAccepting }
                },
            )
        }
        val reader = scope.launch {
            val buffer = ByteArray(8192)
            var drainBudget = 64 * 1024
            try {
                while (drainBudget > 0) {
                    val count = transport.read(buffer) { current.running && current.input.isAccepting }
                    if (count <= 0) break
                    val chunk = buffer.copyOf(count)
                    val delivered = synchronized(this@TerminalSessionManager) {
                        if (session !== current) return@synchronized false
                        val sequence = current.output.append(chunk)
                        val observer = current.attachment
                        if (observer != null) {
                            try {
                                current.listener?.onOutput(observer.id, current.generation, sequence, chunk)
                            } catch (error: Exception) {
                                Logger.w(TAG, "终端输出回调失败", error)
                            }
                        }
                        true
                    }
                    if (!delivered) break
                    if (!current.input.isAccepting) drainBudget -= count
                }
            } catch (error: Exception) {
                Logger.w(TAG, "终端读取失败", error)
                current.readFailed = true
                synchronized(this@TerminalSessionManager) {
                    if (session === current) {
                        runCatching { transport.stop() }.onFailure { Logger.w(TAG, "无法停止读取失败的终端进程", it) }
                    }
                }
            } finally {
                current.input.stop()
            }
        }
        scope.launch {
            val awaited = runCatching { transport.waitFor() }
                .onFailure { Logger.w(TAG, "无法回收终端子进程", it) }
            current.input.stop()
            reader.join()
            writer.join()
            synchronized(this@TerminalSessionManager) {
                runCatching { transport.close() }.onFailure { Logger.w(TAG, "无法关闭终端句柄", it) }
                if (session === current) {
                    session = null
                    current.running = false
                    current.attachment = null
                    current.listener = null
                    val exit = awaited.getOrNull()
                    val end = when {
                        current.stopRequested -> End.STOPPED_BY_USER
                        current.readFailed || exit == null || exit < 0 -> End.EXIT_UNKNOWN
                        else -> End.EXITED
                    }
                    _state.value = State(
                        generation = current.generation,
                        running = false,
                        isPty = current.isPty,
                        exitCode = exit.takeIf { end == End.EXITED },
                        end = end,
                        lastOutputAt = current.output.latestOutputAt,
                    )
                }
            }
        }
    }

    private class Session(
        val generation: Long,
        val transport: TerminalTransport,
        val isPty: Boolean,
    ) {
        val input = TerminalInputQueue()
        val output = TerminalOutputBuffer(OUTPUT_HISTORY_BYTES)

        @Volatile
        var running = true

        @Volatile
        var stopRequested = false

        @Volatile
        var readFailed = false
        var attachment: Attachment? = null
        var listener: Listener? = null
        /** 离开查看的时间与当时的输出位置；用于重连时区分未读输出。 */
        var detachedAt = 0L
        var detachedSequence = 0L
    }

    companion object {
        private const val TAG = "TerminalSession"
        private const val SHELL_PATH = "/system/bin/sh"
        private const val OUTPUT_HISTORY_BYTES = 64 * 1024
        internal const val SNAPSHOT_LIMIT_BYTES = 32 * 1024

        private fun startTransport(appContext: Context): TerminalTransport {
            val workDir = WorkspaceLocation.resolve(appContext).apply { mkdirs() }
            val (extraPath, preloadLib) = runtimeInjection(appContext)
            val pty = if (Pty.available) PtyTerminalTransport.start(SHELL_PATH, workDir, extraPath, preloadLib) else null
            return pty ?: PipeTerminalTransport(
                ProcessBuilder(SHELL_PATH)
                    .directory(workDir)
                    .redirectErrorStream(true)
                    .apply {
                        environment()["TERM"] = "xterm-256color"
                        environment()["HOME"] = workDir.absolutePath
                        val pathPrefix = if (extraPath.isNotEmpty()) "$extraPath:" else ""
                        environment()["PATH"] = "$pathPrefix/system/bin:/system/xbin:$workDir/bin"
                        if (preloadLib.isNotEmpty()) environment()["LD_PRELOAD"] = preloadLib
                    }
                    .start(),
            )
        }

        /** P1-B: 终端运行时注入 — extraPath=运行时 bin, preloadLib=exec 垫片;未就绪时为空串。 */
        private fun runtimeInjection(appContext: Context): Pair<String, String> {
            val bin = File(appContext.filesDir, "muse-runtime/bin")
            val shim = File(appContext.applicationInfo.nativeLibraryDir, "libmuse_exec.so")
            val extraPath = if (bin.isDirectory) bin.absolutePath else ""
            val preloadLib = if (shim.isFile) shim.absolutePath else ""
            return extraPath to preloadLib
        }
    }
}

/**
 * 进程级单例持有者:终端会话跨页面存活(App 存活期内),
 * 页面销毁只解绑 listener,不杀会话。
 */
object TerminalSessionStore {

    @Volatile
    private var manager: TerminalSessionManager? = null

    fun get(context: Context): TerminalSessionManager {
        manager?.let { return it }
        return synchronized(this) {
            manager ?: TerminalSessionManager(context.applicationContext).also { manager = it }
        }
    }
}
