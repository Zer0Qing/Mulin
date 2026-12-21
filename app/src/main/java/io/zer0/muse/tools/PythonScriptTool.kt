package io.zer0.muse.tools

import android.content.Context
import io.zer0.common.Logger
import io.zer0.muse.computenode.ComputeTarget
import io.zer0.muse.computenode.ComputeTargetRouter
import io.zer0.muse.computenode.ExecKind
import io.zer0.muse.computenode.ExecRequest
import io.zer0.muse.computenode.ExecutionRunBindingStore
import io.zer0.muse.computenode.ExecutionRunOutcome
import io.zer0.muse.computenode.MuseNodeException
import io.zer0.muse.computenode.RemoteComputeRuntime
import io.zer0.muse.computenode.TaskCategory
import io.zer0.muse.computenode.executionRunIdentity
import io.zer0.muse.computenode.localExecutionEnvironmentVersion
import io.zer0.muse.runtime.PythonRuntime
import io.zer0.muse.runtime.RuntimeMissing
import io.zer0.muse.tools.script.PythonSkillEngine
import io.zer0.muse.tools.script.SkillEngineResult
import io.zer0.muse.workspace.WorkspaceScriptScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File

/**
 * Python 脚本执行工具（execute_python_script）。
 *
 * 通过 proot 在已安装的 Ubuntu rootfs 中运行 Python 3，并把应用 filesDir 挂载到 guest。
 *
 * 与 [NodeScriptTool]（execute_node_script）同构：高风险工具，ASK / STRICT 模式
 * 要求审批；TRUSTED 模式依用户明确选择免确认。
 *
 * 返回结构（JSON，与 execute_node_script / execute_javascript 对齐）：
 *  - result: string — 脚本 `result` 变量的 JSON 字符串形式
 *  - logs: array — print 输出行数组
 *  - error: string | null
 */
object PythonScriptTool {

    const val TOOL_NAME = "execute_python_script"

    private const val DEFAULT_TIMEOUT_MS = 30_000L
    private const val MAX_TIMEOUT_MS = 300_000L
    const val MAX_SCRIPT_CHARS = 128_000

    fun toolDef() = ToolRegistry.ToolDef(
        name = TOOL_NAME,
        description = "在已安装的 Ubuntu 运行环境中执行 Python 3 脚本(标准库、文件读写与网络)。" +
            "默认在本机执行，local 走本机 proot，cloud 指定云端。" +
            "本机把要返回的结果赋给变量 result，print 输出在 logs。云端用 print 输出，result 是 stdout。" +
            "返回 result、logs、error，默认超时 30 秒。本机可访问映射目录 /muse-files；脚本内需要启动子进程时使用 " +
            "sys.executable 或 os.environ['MUSE_PYTHON_BIN']。",
        parameters = mapOf(
            "code" to "Python 源码。本机示例：result = 1 + 2。云端示例：print(1 + 2)",
            "timeout_ms" to "超时毫秒数,默认 30000,最大 300000",
            "target" to "执行位置:local(默认，本机 proot)/cloud(须明确授权云端电脑)/auto(沿用宿主授权)",
        ),
        required = setOf("code"),
        category = "built-in",
        parameterTypes = mapOf("timeout_ms" to "integer"),
        parameterEnums = mapOf("target" to listOf("auto", "local", "cloud")),
        riskLevel = ToolRiskLevel.HIGH,
    )

    suspend fun execute(
        context: Context,
        args: Map<String, String>,
        remoteRuntime: RemoteComputeRuntime? = null,
        onRemoteExecStarted: (suspend (nodeId: String, remoteRunId: String) -> Unit)? = null,
        workspaceSessionId: String? = null,
        executionTarget: String? = null,
        taskId: String? = null,
        workspaceScope: String? = null,
    ): String = WorkspaceScriptScope.execute(context, workspaceSessionId) {
        executeAdmitted(context, args, remoteRuntime, onRemoteExecStarted, executionTarget, workspaceSessionId, taskId, workspaceScope)
    } ?: errorJson(WorkspaceScriptScope.EXTERNAL_OUTPUT_REFUSED)

    private suspend fun executeAdmitted(
        context: Context,
        args: Map<String, String>,
        remoteRuntime: RemoteComputeRuntime?,
        onRemoteExecStarted: (suspend (nodeId: String, remoteRunId: String) -> Unit)?,
        executionTarget: String?,
        workspaceSessionId: String?,
        taskId: String?,
        workspaceScope: String?,
    ): String {
        val code = args["code"].orEmpty()
        val timeoutMs = args["timeout_ms"]?.toLongOrNull()?.coerceIn(1L, MAX_TIMEOUT_MS) ?: DEFAULT_TIMEOUT_MS
        if (code.isBlank()) return errorJson("参数 code 缺失或为空")
        if (code.length > MAX_SCRIPT_CHARS) return errorJson("脚本超过最大长度($MAX_SCRIPT_CHARS 字符)")
        val hostTarget = executionTarget?.trim().orEmpty()
        val requested = scriptTarget(hostTarget, args["target"])
            ?: return errorJson(if (hostTarget.isNotBlank()) "执行设备无效" else "target 只能是 auto、local 或 cloud")
        if (ComputeTargetRouter.requiresRemote(requested) && remoteRuntime == null) {
            return errorJson("云端电脑未配置")
        }
        val computeTarget = try {
            if (remoteRuntime != null) {
                when (
                    val outcome = remoteRuntime.resolveForRun(
                        requested = requested,
                        taskCategory = TaskCategory.PYTHON,
                        identity = executionRunIdentity(taskId, workspaceSessionId, workspaceScope),
                        explicit = hostTarget.isNotBlank(),
                        store = ExecutionRunBindingStore.forAppFiles(context.filesDir),
                        localEnvironmentVersion = localExecutionEnvironmentVersion(
                            context.filesDir,
                            File(context.applicationInfo.nativeLibraryDir),
                        ),
                    )
                ) {
                    is ExecutionRunOutcome.Ready -> outcome.target
                    is ExecutionRunOutcome.Blocked -> return errorJson(outcome.message)
                }
            } else {
                ComputeTarget.LocalProot
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: MuseNodeException) {
            Logger.w("PythonScriptTool", "解析算力目标失败: ${e.message}", e)
            return errorJson("云端电脑不可用: ${e.message}")
        } catch (e: RuntimeException) {
            Logger.w("PythonScriptTool", "解析算力目标失败: ${e.message}", e)
            return errorJson("云端电脑不可用: ${e.message}")
        }
        if (!scriptTargetMatches(requested, computeTarget)) return errorJson("运行已绑定到其他设备，请确认执行位置。")
        if (computeTarget is ComputeTarget.RemoteNode) {
            val runtime = remoteRuntime ?: return errorJson("云端电脑未配置")
            return executeRemote(code, timeoutMs, computeTarget, runtime, onRemoteExecStarted)
        }
        return when {
            PythonRuntime.availability(context) == PythonRuntime.Availability.RuntimeNotInstalled -> {
                ToolResultSemantics.recordNotDispatched(TOOL_NAME)
                RuntimeMissing.toJson(requiresPython = true)
            }
            else -> formatResultJson(evaluate(context, code, timeoutMs))
        }
    }

    /** 在云端节点执行同一段脚本，把输出映射为统一的 result/logs/error JSON。 */
    private suspend fun executeRemote(
        code: String,
        timeoutMs: Long,
        target: ComputeTarget.RemoteNode,
        runtime: RemoteComputeRuntime,
        onRemoteExecStarted: (suspend (nodeId: String, remoteRunId: String) -> Unit)?,
    ): String {
        val outcome = try {
            runtime.execute(
                target = target,
                request = ExecRequest(
                    kind = ExecKind.PYTHON,
                    code = code,
                    cwd = "~/muse-workspace",
                    timeoutSec = (timeoutMs / 1000).coerceIn(1L, 3600L).toInt(),
                ),
                onRemoteExecStarted = onRemoteExecStarted,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: MuseNodeException) {
            Logger.w("PythonScriptTool", "云端执行失败: ${e.message}", e)
            return errorJson("云端执行失败: ${e.message}")
        } catch (e: RuntimeException) {
            Logger.w("PythonScriptTool", "云端执行失败: ${e.message}", e)
            return errorJson("云端执行失败: ${e.message}")
        }
        val logs = outcome.stdout.lines().filter { it.isNotBlank() }
        val error = if (outcome.exitCode == 0) {
            null
        } else {
            outcome.stderr.trim().ifBlank { "exit code ${outcome.exitCode}" }
        }
        return resultJson(outcome.stdout.trimEnd(), logs, error)
    }

    /** 共享执行路径（供直接脚本工具与手机 Agent 工作流复用）。 */
    suspend fun evaluate(
        context: Context,
        code: String,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
        workspaceSessionId: String? = null,
    ): SkillEngineResult = WorkspaceScriptScope.execute(context, workspaceSessionId) {
        when {
            code.isBlank() -> SkillEngineResult.Error("参数 code 缺失或为空")
            code.length > MAX_SCRIPT_CHARS -> SkillEngineResult.Error("脚本超过最大长度($MAX_SCRIPT_CHARS 字符)")
            else -> {
                when (val availability = PythonRuntime.availability(context)) {
                    PythonRuntime.Availability.RuntimeNotInstalled -> {
                        ToolResultSemantics.recordNotDispatched(TOOL_NAME)
                        return@execute SkillEngineResult.Error(RuntimeMissing.toJson(requiresPython = true))
                    }
                    is PythonRuntime.Availability.Unavailable ->
                        return@execute SkillEngineResult.Error(availability.reason)
                    is PythonRuntime.Availability.Available -> Unit
                }
                PythonRuntime.ensureData(context).getOrElse { e ->
                    return@execute SkillEngineResult.Error("Python 3 自检未通过。${e.message.orEmpty()}")
                }
                PythonSkillEngine(context).eval(
                    script = code,
                    timeoutMs = timeoutMs.coerceIn(1L, MAX_TIMEOUT_MS),
                    scopeKey = "builtin-python-script",
                    pluginConfigJson = null,
                )
            }
        }
    } ?: SkillEngineResult.Error(WorkspaceScriptScope.REFUSED)

    fun formatResultJson(result: SkillEngineResult): String = when (result) {
        is SkillEngineResult.Success -> resultJson(result.valueJson, result.consoleLogs, null)
        is SkillEngineResult.Error -> errorJson(result.message, result.consoleLogs)
    }

    /** 同步桥接（适配 ToolRegistry 的 `(Map<String,String>) -> String` 签名）。 */
    fun executeFromArgs(args: Map<String, String>, context: Context): String = runBlocking {
        execute(context, args)
    }

    private fun resultJson(result: String, logs: List<String>, error: String?): String = buildJsonObject {
        put("result", result)
        put("logs", buildJsonArray { logs.forEach { add(JsonPrimitive(it)) } })
        put("error", error?.let { JsonPrimitive(it) } ?: JsonNull)
    }.toString()

    private fun errorJson(error: String, logs: List<String> = emptyList()): String = buildJsonObject {
        put("result", "")
        put("logs", buildJsonArray { logs.forEach { add(JsonPrimitive(it)) } })
        put("error", JsonPrimitive(error))
    }.toString()
}

/**
 * v2.7 扩展运行时（Python）：Python 脚本执行工具注册器。
 */
class PythonScriptToolRegistrar(
    private val toolRegistry: ToolRegistry,
    private val context: Context,
    private val remoteRuntime: RemoteComputeRuntime? = null,
) {
    init {
        registerAll()
    }

    fun registerAll() {
        toolRegistry.registerOutcomeWithContext(PythonScriptTool.toolDef()) { args, executionContext ->
            scriptToolOutcome(
                PythonScriptTool.execute(
                    context,
                    args,
                    remoteRuntime,
                    executionContext?.onRemoteExecStarted,
                    executionContext?.sessionId,
                    executionContext?.executionTarget,
                    taskId = executionContext?.taskId,
                    workspaceScope = executionContext?.resourceScope,
                ),
            )
        }
    }
}
