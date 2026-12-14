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
 * 线程模型:输出读取在 IO 协程;回调 [Listener] 由调用方决定线程(UI 侧自行切主线程)。
 */
class TerminalSessionManager internal constructor(private val openTransport: () -> TerminalTransport) {
    constructor(appContext: Context) : this({ startTransport(appContext) })

    fun interface Listener {
        fun onOutput(generation: Long, bytes: ByteArray)
    }

    data class State(val generation: Long = 0, val running: Boolean = false, val isPty: Boolean = false, val exitCode: Int? = null)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + GlobalCoroutineExceptionHandler)
    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()
    private var session: Session? = null

    @Volatile
    private var listener: Listener? = null

    fun setListener(l: Listener?) {
        listener = l
    }

    @Synchronized
    fun ensureStarted() {
        if (session == null) startLocked()
    }

    @Synchronized
    fun restart() {
        session?.let { old ->
            old.input.stop()
            old.transport.stop()
        }
        session = null
        startLocked()
    }

    @Synchronized
    internal fun write(generation: Long, text: String): Deferred<TerminalWriteResult>? =
        session?.takeIf { it.generation == generation }?.input?.offer(text)

    @Synchronized
    fun sendInterrupt(): Boolean = session?.transport?.interrupt() == true

    @Synchronized
    fun resize(rows: Int, cols: Int) {
        session?.transport?.resize(rows, cols)
    }

    private fun startLocked() {
        val generation = _state.value.generation + 1
        val transport = runCatching(openTransport).onFailure { Logger.w(TAG, "终端启动失败", it) }.getOrNull()
        if (transport == null) {
            _state.value = State(generation = generation, exitCode = -1)
            return
        }
        val current = Session(generation, transport)
        session = current
        _state.value = State(generation, running = true, isPty = transport is PtyTerminalTransport)
        val writer = scope.launch { current.input.consume { transport.write(it) { current.input.isAccepting } } }
        val reader = scope.launch {
            val buffer = ByteArray(8192)
            var drainBudget = 64 * 1024
            try {
                while (drainBudget > 0) {
                    val count = transport.read(buffer) { current.input.isAccepting }
                    if (count <= 0) break
                    synchronized(this@TerminalSessionManager) {
                        if (session === current) listener?.onOutput(generation, buffer.copyOf(count))
                    }
                    if (!current.input.isAccepting) drainBudget -= count
                }
            } catch (e: Exception) {
                Logger.w(TAG, "终端读取失败", e)
                synchronized(this@TerminalSessionManager) {
                    if (session === current) transport.stop()
                }
            } finally {
                current.input.stop()
            }
        }
        scope.launch {
            val exit = runCatching { transport.waitFor() }
                .onFailure { Logger.w(TAG, "无法回收终端子进程", it) }
                .getOrDefault(-1)
            current.input.stop()
            reader.join()
            writer.join()
            synchronized(this@TerminalSessionManager) {
                runCatching { transport.close() }.onFailure { Logger.w(TAG, "无法关闭终端句柄", it) }
                if (session === current) {
                    session = null
                    _state.value = State(generation = generation, exitCode = exit)
                }
            }
        }
    }

    private data class Session(
        val generation: Long,
        val transport: TerminalTransport,
        val input: TerminalInputQueue = TerminalInputQueue(),
    )

    companion object {
        private const val TAG = "TerminalSession"
        private const val SHELL_PATH = "/system/bin/sh"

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
