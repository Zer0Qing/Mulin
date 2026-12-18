package io.zer0.muse.tools

import android.content.Context
import io.zer0.common.AppJson
import io.zer0.muse.runtime.MuseRuntime
import io.zer0.muse.runtime.PythonRuntime
import io.zer0.muse.runtime.RuntimeBridge
import io.zer0.muse.runtime.RuntimeId
import io.zer0.muse.runtime.RuntimeInstallOperation
import io.zer0.muse.runtime.RuntimeInstallOperationStore
import io.zer0.muse.runtime.RuntimeInstallPhase
import io.zer0.muse.runtime.RuntimeRecovery
import io.zer0.muse.runtime.RuntimeState
import io.zer0.muse.runtime.RuntimeStore
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.File

/**
 * v2.x 扩展运行时：Linux 沙盒运行时（按需安装）自检工具。
 *
 * 用户可在聊天里让助手调用本工具，验证按需安装的 Linux 沙盒运行时（proot + Ubuntu rootfs 内的 Node/Python）
 * 与设备控制通道在真机上的可用性。除一次性数据解压外均为只读检查，无其它副作用。
 */
object RuntimeSelfCheckTool {

    const val NAME = "runtime_selfcheck"

    fun toolDef(): ToolRegistry.ToolDef = ToolRegistry.ToolDef(
        name = NAME,
        description = "检查沐聆的 Linux 沙盒运行时（按需安装，Python 支持取决于所装版本）状态：node 版本、npm 版本、Python 与设备通道就绪情况。" +
            "当用户询问「运行时自检」「Linux 沙盒」「Node/Python 环境」「MCP 运行环境」或需要排查运行时问题时调用。" +
            "返回: 分项检查结果文本。",
        parameters = emptyMap(),
        required = emptySet(),
        category = "built-in",
        riskLevel = ToolRiskLevel.SAFE,
    )

    suspend fun execute(
        context: Context,
        /** v2.6.7: 可选注入。有则补「设备自动化三档通道」段 —— 自检要一次说完。 */
        automation: io.zer0.muse.automation.core.AutomationManager? = null,
    ): String {
        val sb = StringBuilder()
        appendRuntimeSections(context, sb)
        automation?.let { appendChannelSection(it, sb) }
        if (runCatching { MuseRuntime.isReady(context) }.getOrDefault(false)) {
            RuntimeRecovery.markRuntimeReady(context)
            RuntimeRecovery.recordMinimalToolSuccess(context, NAME)
        }
        return sb.toString()
    }

    internal suspend fun appendRuntimeSections(context: Context, sb: StringBuilder) {
        sb.append("【Linux 沙盒运行时自检】")
        val store = RuntimeStore(context)
        val id = RuntimeId.UBUNTU_NODE
        val state = store.state(id)
        val operation = RuntimeInstallOperationStore(store.operationFile(id)).load(quarantineOnFailure = false)
        appendInstallState(sb, state, operation)
        val externalReady = RuntimeBridge.isReady(context)
        val node = MuseRuntime.nodeBinary(context)
        if (!externalReady && !node.isFile) {
            sb.append("\n- Node.js：未就绪")
            sb.append("\n\n")
            appendPythonSection(context, sb)
            appendRecoverySection(context, sb)
            return
        }
        sb.append("\n- Node 来源: ").append(
            if (externalReady) "Ubuntu 运行环境" else "包内二进制",
        )

        val nodeV = runCatching { MuseRuntime.execNode(context, listOf("-v"), timeoutMs = 20_000) }
            .onFailure { if (it is CancellationException) throw it }
            .getOrNull()
        sb.append("\n- node -v: ").append(
            when {
                nodeV == null -> "执行异常"
                validVersion(nodeV) -> "${nodeV.stdout} ✓"
                else -> {
                    val detail = if (nodeV.stderr.isNotBlank()) " ${nodeV.stderr.take(120)}" else ""
                    "失败 (exit=${nodeV.exitCode}$detail)"
                }
            },
        )

        val dataReady = if (externalReady) {
            sb.append("\n- npm 来源：当前 Ubuntu 环境")
            true
        } else {
            val data = MuseRuntime.ensureData(context)
            sb.append("\n- 运行时数据: ").append(
                if (data.isSuccess) {
                    "已就绪 (" + MuseRuntime.RUNTIME_DATA_VERSION + ")"
                } else {
                    "解压失败 (" + data.exceptionOrNull()?.message + ")"
                },
            )
            data.isSuccess
        }

        val npmCli = if (externalReady) {
            File("/usr/local/lib/node_modules/npm/bin/npm-cli.js")
        } else {
            MuseRuntime.npmCli(context)
        }
        val npmV = if (externalReady || npmCli.isFile) {
            runCatching {
                MuseRuntime.execNode(context, listOf(npmCli.absolutePath, "-v"), timeoutMs = 60_000)
            }.onFailure { if (it is CancellationException) throw it }.getOrNull()
        } else {
            null
        }
        sb.append("\n- npm -v: ").append(
            when {
                npmV == null -> "未取得版本"
                validVersion(npmV) -> "${npmV.stdout.trim()} ✓"
                else -> "失败 (exit=${npmV.exitCode})"
            },
        )

        sb.append(buildCpuSection(probeCpu(context)))

        sb.append("\n- Node.js 自检：").append(
            if (validVersion(nodeV) && validVersion(npmV) && dataReady) {
                "Node.js 和 npm 已通过"
            } else {
                "未通过"
            },
        )
        sb.append("\n\n")
        appendPythonSection(context, sb)
        appendRecoverySection(context, sb)
    }

    /** 追加「运行时安全启动与诊断」段：安全模式状态、失败分类/退避、最近成功清单与启动耗时。 */
    internal fun appendRecoverySection(context: Context, sb: StringBuilder) {
        val state = RuntimeRecovery.snapshot(context)
        val diff = RuntimeRecovery.configDiff(context, state)
        val safe = state.safeMode
        sb.append("\n\n【运行时安全启动与诊断】")
        sb.append("\n- 临时安全模式：").append(if (safe.active) "已开启" else "未开启")
        if (safe.active) {
            sb.append("（触发=").append(safe.trigger.ifBlank { "unknown" })
                .append("，隔离 ").append(safe.isolatedPluginIds.size).append(" 个插件 / ")
                .append(safe.isolatedMcpIds.size).append(" 个 MCP）")
            if (safe.reason.isNotBlank()) sb.append("\n- 进入原因：").append(safe.reason)
        }
        if (state.consecutiveFailures > 0) {
            sb.append("\n- 连续启动失败：").append(state.consecutiveFailures).append(" 次")
            if (!safe.active) {
                val remaining = state.nextAutoRetryAtMs - System.currentTimeMillis()
                if (remaining > 0) {
                    sb.append("（下次自动重试约 ").append((remaining + 999) / 1000).append(" 秒后）")
                } else {
                    sb.append("（退避窗口已结束，下次启动会重试）")
                }
            }
        }
        state.lastFailure?.let { failure ->
            sb.append("\n- 最近失败：").append(failure.kind.name).append(" / ").append(failure.stage.name)
            if (failure.detail.isNotBlank()) sb.append(" — ").append(failure.detail)
        }
        val diagnostics = state.diagnostics
        if (diagnostics.startupEntryElapsedMs > 0L || diagnostics.runtimeReadyElapsedMs > 0L ||
            diagnostics.firstToolElapsedMs > 0L
        ) {
            sb.append("\n- 启动测量：入口 ")
            sb.append(if (diagnostics.startupEntryElapsedMs > 0L) "${diagnostics.startupEntryElapsedMs}ms" else "—")
            sb.append("，运行环境就绪 ")
            sb.append(if (diagnostics.runtimeReadyElapsedMs > 0L) "${diagnostics.runtimeReadyElapsedMs}ms" else "—")
            sb.append("，首工具 ")
            sb.append(
                if (diagnostics.firstToolElapsedMs > 0L) {
                    "${diagnostics.firstToolElapsedMs}ms" +
                        if (diagnostics.firstToolName.isNotBlank()) "（${diagnostics.firstToolName}）" else ""
                } else {
                    "—"
                },
            )
        } else {
            sb.append("\n- 启动测量：尚无")
        }
        sb.append("\n- 进程峰值内存（VmHWM）：").append(diagnostics.peakRssKb?.let { "${it} kB" } ?: "未知")
        if (state.pendingManualReview.isNotEmpty()) {
            sb.append("\n- 需手动审查：").append(state.pendingManualReview.joinToString("、"))
        }
        state.lastGood?.let { good ->
            sb.append("\n- 最近成功清单：").append(good.plugins.count { it.enabled }).append(" 个插件 / ")
                .append(good.mcpServers.count { it.enabled }).append(" 个 MCP")
            if (good.runtimeRevision.isNotBlank()) sb.append(" · 运行环境 ").append(good.runtimeRevision)
        } ?: sb.append("\n- 最近成功清单：尚无")
        sb.append("\n- 配置差异：").append(
            when {
                !diff.hasBaseline -> "无基线"
                !diff.hasChanges -> "与最近成功清单一致"
                else -> "有变化"
            },
        ).append("（安全模式将隔离 ${diff.wouldIsolatePlugins.size} 个插件 / ${diff.wouldIsolateMcp.size} 个 MCP）")
    }

    internal fun validVersion(result: MuseRuntime.ExecResult?): Boolean =
        result != null && result.exitCode == 0 && !result.timedOut && result.captureError == null &&
            result.stdoutFile == null && result.stdout.trim().isNotEmpty()

    internal fun appendInstallState(sb: StringBuilder, state: RuntimeState, operation: RuntimeInstallOperation?) {
        sb.append("\n- 当前 Ubuntu 环境：").append(
            when (state) {
                RuntimeState.NotInstalled -> "尚未安装"
                is RuntimeState.Broken -> "不可用（${state.reason}）"
                is RuntimeState.Ready -> "${state.revision} 已启用"
            },
        )
        operation ?: return
        val phase = when (operation.phase) {
            RuntimeInstallPhase.IDLE, RuntimeInstallPhase.COMPLETED -> return
            RuntimeInstallPhase.SELECTING -> "查找安装包"
            RuntimeInstallPhase.DOWNLOADING ->
                "下载（${operation.downloadedBytes} / ${operation.totalBytes} 字节）"
            RuntimeInstallPhase.PAUSED -> "已暂停"
            RuntimeInstallPhase.VERIFYING -> "校验"
            RuntimeInstallPhase.EXTRACTING -> "解包"
            RuntimeInstallPhase.SELF_CHECKING -> "安装自检"
            RuntimeInstallPhase.READY_TO_SWITCH, RuntimeInstallPhase.SWITCHING -> "切换版本"
            RuntimeInstallPhase.FAILED_RETRYABLE -> "未完成，可继续"
            RuntimeInstallPhase.FAILED_PERMANENT -> "未完成"
            RuntimeInstallPhase.CANCELLED -> "已取消"
        }
        sb.append("\n- 最近安装记录：${operation.revision} · $phase")
    }

    /**
     * CPU 探测：内置 Node 的 `os.cpus()` / `os.availableParallelism()` 是否取到核数。
     *
     * 沙盒环境确实可能拿不到（libuv 读不到 CPU 列表），所以只报 warn，不参与整体结论。
     */
    private suspend fun probeCpu(context: Context): CpuProbe? {
        val r = runCatching { MuseRuntime.execNode(context, listOf("-e", CPU_PROBE_SCRIPT), timeoutMs = 20_000) }
            .onFailure { if (it is CancellationException) throw it }
            .getOrNull()
        if (r == null || r.exitCode != 0) return null
        val line = r.stdout.lineSequence().lastOrNull { it.trim().startsWith("{") }?.trim() ?: return null
        return runCatching {
            val obj = AppJson.parseToJsonElement(line) as? JsonObject ?: return@runCatching null
            CpuProbe(
                entries = (obj["cpus"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull(),
                parallelism = (obj["ap"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull(),
                envCount = (obj["env"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull(),
            )
        }.getOrNull()
    }

    /** 渲染 CPU 探测项（纯函数，便于单测）。取不到值时报 warn，不影响整体结论。 */
    internal fun buildCpuSection(probe: CpuProbe?): String {
        val prefix = "\n- CPU 探测: "
        if (probe == null) return prefix + "warn（探测未执行成功；沙盒里取不到核数不影响整体结论）"
        val entries = probe.entries ?: 0
        val parallelism = probe.parallelism ?: 0
        val detail =
            "os.cpus().length=$entries, os.availableParallelism()=$parallelism, " +
                "MUSE_CPU_COUNT=${probe.envCount ?: "未注入"}"
        return if (entries > 0 && parallelism > 0) {
            prefix + detail + " ✓"
        } else {
            prefix + detail + " warn（取不到核数；依赖 CPU 数的脚本会退化，但不影响整体结论）"
        }
    }

    /** 内置 Node 侧 CPU 探测结果（字段缺失时为 null）。 */
    internal data class CpuProbe(val entries: Int?, val parallelism: Int?, val envCount: Int?)

    private const val CPU_PROBE_SCRIPT =
        "const os=require('node:os');" +
            "console.log(JSON.stringify({cpus:os.cpus().length," +
            "ap:os.availableParallelism(),env:process.env.MUSE_CPU_COUNT||null}))"

    /** 设备控制通道段（无障碍 / Shizuku / Root + 单项运行时权限提示）。 */
    private suspend fun appendChannelSection(automation: io.zer0.muse.automation.core.AutomationManager, sb: StringBuilder) {
        val state = automation.refreshPermissions()
        sb.append("\n\n【设备控制通道自检】")
        sb.append("\n- 无障碍: ").append(if (state.accessibilityEnabled) "已开启 ✓" else "未开启")
        sb.append("\n- Shizuku/ADB: ").append(
            if (state.shellEnabled) "已就绪 ✓" else "不可用（${state.shizukuMessage}）",
        )
        sb.append("\n- Root: ").append(if (state.rootEnabled) "已获取 ✓" else "未获取")
        sb.append("\n- 最高可用层级: ").append(state.highestLevelName())
        sb.append("\n- 以上是通道检测结果。用 tool_status 查工具条件，具体操作以执行回执为准。")
    }

    /** 追加 rootfs Python 自检段，保持主自检流程长度有界。 */
    private suspend fun appendPythonSection(context: Context, sb: StringBuilder) {
        sb.append("【Ubuntu Python 运行时自检】")
        when (val availability = PythonRuntime.availability(context)) {
            PythonRuntime.Availability.RuntimeNotInstalled -> {
                sb.append("\n- 未执行 Python 自检。尚未安装 Ubuntu 运行环境。官方 r2 不含 Python，运行 Python 脚本需选择含解释器的版本。")
                return
            }
            is PythonRuntime.Availability.Unavailable -> {
                sb.append("\n- 未执行 Python 自检。${availability.reason}。")
                return
            }
            is PythonRuntime.Availability.Available -> Unit
        }
        val version = runCatching { PythonRuntime.execPython(context, listOf("-V"), timeoutMs = 30_000) }
            .onFailure { if (it is CancellationException) throw it }
            .getOrNull()
        if (version?.exitCode != 0) {
            sb.append("\n- Python 3 无法启动")
            version?.stderr?.lineSequence()?.firstOrNull()?.take(120)?.let { sb.append("。").append(it) }
            return
        }
        sb.append("\n- 版本：${(version.stdout + version.stderr).trim()}")
        sb.append("\n- 标准库检查：").append(
            PythonRuntime.ensureData(context).fold(
                onSuccess = { "ssl、sqlite3、zlib、json 已通过" },
                onFailure = { "未通过。${it.message.orEmpty()}" },
            ),
        )
    }
}

/**
 * v2.x 扩展运行时（P0）：自检工具注册器（init 块自动注册到 ToolRegistry）。
 */
class RuntimeSelfCheckToolRegistrar(
    private val toolRegistry: ToolRegistry,
    private val context: Context,
    /** v2.6.7: 注入后自检会一并上报三档通道状态。 */
    private val automationManager: io.zer0.muse.automation.core.AutomationManager? = null,
) {
    init {
        registerAll()
    }

    fun registerAll() {
        toolRegistry.register(RuntimeSelfCheckTool.toolDef()) { _ ->
            RuntimeSelfCheckTool.execute(context, automationManager)
        }
    }
}
