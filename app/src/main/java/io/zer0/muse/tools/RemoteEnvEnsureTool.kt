package io.zer0.muse.tools

import io.zer0.common.Logger
import io.zer0.muse.computenode.ComputeTarget
import io.zer0.muse.computenode.ComputeTargetRouter
import io.zer0.muse.computenode.EnvEcosystem
import io.zer0.muse.computenode.EnvEnsureRequest
import io.zer0.muse.computenode.EnvEnsureResult
import io.zer0.muse.computenode.ExecutionEnvironmentGate
import io.zer0.muse.computenode.ExecutionRunBindingStore
import io.zer0.muse.computenode.ExecutionRunOutcome
import io.zer0.muse.computenode.MuseNodeClient
import io.zer0.muse.computenode.MuseNodeException
import io.zer0.muse.computenode.TaskCategory
import io.zer0.muse.computenode.executionRunIdentity
import io.zer0.muse.data.agentbot.LiveMissionProgressBus
import io.zer0.muse.data.computenode.RemoteComputeNodeEntity
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File

/**
 * 云端电脑依赖安装工具（remote_ensure_env）。
 *
 * pip / npm 安装落在节点自己的 venv 与 tools 目录，属于隔离环境内的可逆操作；
 * 系统包会改动宿主机，在没有独立授权流程时拒绝提交。
 */
class RemoteEnvEnsureTool(
    private val router: ComputeTargetRouter,
    private val client: MuseNodeClient,
    private val progressBus: LiveMissionProgressBus? = null,
) {

    fun toolDef(): ToolRegistry.ToolDef = ToolRegistry.ToolDef(
        name = NAME,
        description = "在云端电脑安装依赖：pip/npm 装到节点隔离环境，暂不支持 apt 系统包。" +
            "返回 JSON(ok/ecosystem/packages/exitCode/outputTail/error)。",
        parameters = mapOf(
            "ecosystem" to "依赖生态：pip 或 npm",
            "packages" to "包名列表，用逗号或空格分隔（如 pandas,numpy）",
            "node_id" to "可选，指定云端节点 id；留空使用默认在线节点",
        ),
        required = setOf("ecosystem", "packages"),
        // 远程扩展工具不进入内置工具分类目录，避免与既有分类断言耦合。
        category = "local",
        riskLevel = ToolRiskLevel.HIGH,
    )

    suspend fun execute(args: Map<String, String>, executionContext: ToolExecutionContext? = null): ToolOutcome {
        val ecosystem = when (val raw = args["ecosystem"].orEmpty().trim().lowercase()) {
            "pip" -> EnvEcosystem.PIP
            "npm" -> EnvEcosystem.NPM
            "apt" -> EnvEcosystem.APT
            else -> return ToolOutcome.error("参数 ecosystem 必须是 pip 或 npm（实际为 '$raw'）")
        }
        val packages = parsePackages(args["packages"].orEmpty())
        if (packages.isEmpty()) {
            return ToolOutcome.error("参数 packages 缺失或为空")
        }
        if (ecosystem == EnvEcosystem.APT) return unsupportedInstall(ecosystem, packages)
        val node = try {
            when (val pinned = pinnedResolution(executionContext)) {
                is PinResolution.Blocked -> return ToolOutcome.error(pinned.message)
                is PinResolution.Node -> return install(ecosystem, packages, pinned.node)
                PinResolution.NotPinned -> resolveNode(args["node_id"].orEmpty())
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: MuseNodeException) {
            Logger.w(TAG, "resolve compute node failed: " + e.message, e)
            null
        } catch (e: RuntimeException) {
            Logger.w(TAG, "resolve compute node failed: " + e.message, e)
            null
        } ?: return ToolOutcome.error("没有可用的在线云端电脑，请先在工作台接入并启动节点")

        return install(ecosystem, packages, node)
    }

    private suspend fun install(ecosystem: EnvEcosystem, packages: List<String>, node: RemoteComputeNodeEntity): ToolOutcome {
        val result = try {
            client.envEnsure(
                node = node,
                request = EnvEnsureRequest(
                    ecosystem = ecosystem,
                    packages = packages,
                    allowSystem = false,
                ),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: MuseNodeException) {
            Logger.w(TAG, "env ensure failed: " + e.error.name + " " + e.message, e)
            return ToolOutcome.error(
                "云端依赖安装失败: " + e.message,
                mapOf("errorType" to "remote_env_failed", "code" to e.serverCode, "nodeId" to node.nodeId),
            )
        } catch (e: RuntimeException) {
            Logger.w(TAG, "env ensure failed: " + e.message, e)
            return ToolOutcome.error(
                "云端依赖安装失败: " + (e.message ?: e.javaClass.simpleName),
                mapOf("errorType" to "remote_env_failed", "nodeId" to node.nodeId),
            )
        }
        return when (result) {
            is EnvEnsureResult.Installed -> {
                appendOutput(node, result.outputTail)
                ToolOutcome.ok(
                    buildJsonObject {
                        put("ok", true)
                        put("ecosystem", result.ecosystem.wireValue)
                        put("packages", buildJsonArray { packages.forEach { add(JsonPrimitive(it)) } })
                        put("exitCode", result.exitCode)
                        put("outputTail", result.outputTail)
                        put("nodeId", node.nodeId)
                    }.toString(),
                )
            }
            is EnvEnsureResult.ApprovalRequired -> unsupportedInstall(ecosystem, packages)
            is EnvEnsureResult.Failed -> ToolOutcome.error(
                buildJsonObject {
                    put("ok", false)
                    put("code", result.code)
                    put("message", result.message)
                    put("exitCode", result.exitCode)
                    put("outputTail", result.outputTail)
                    put("nodeId", node.nodeId)
                }.toString(),
                mapOf("errorType" to "remote_env_failed", "code" to result.code, "nodeId" to node.nodeId),
            )
        }
    }

    /**
     * 本次运行固定的执行位置：固定到电脑时依赖装在那台电脑上；固定到手机或固定电脑不可用时
     * 说明原因，不换到其他节点。尚未固定的运行保持原有的默认节点选择。
     */
    private suspend fun pinnedResolution(executionContext: ToolExecutionContext?): PinResolution {
        val identity = executionRunIdentity(
            executionContext?.taskId,
            executionContext?.sessionId,
            executionContext?.resourceScope,
        )
        if (!identity.pinning) return PinResolution.NotPinned
        val filesDir = appFilesDir() ?: return PinResolution.NotPinned
        val store = ExecutionRunBindingStore.forAppFiles(filesDir)
        if (store.find(identity.key) == null) return PinResolution.NotPinned
        return when (
            val outcome = ExecutionEnvironmentGate.resolve(
                router = router,
                requested = ComputeTargetRouter.TARGET_AUTO,
                taskCategory = TaskCategory.GENERAL,
                identity = identity,
                explicit = false,
                store = store,
                localEnvironmentVersion = "",
            )
        ) {
            is ExecutionRunOutcome.Blocked -> PinResolution.Blocked(outcome.message)
            is ExecutionRunOutcome.Ready -> when (val target = outcome.target) {
                ComputeTarget.LocalProot -> PinResolution.Blocked("本次运行已固定在手机，不会切换到云端安装依赖。")
                is ComputeTarget.RemoteNode -> {
                    val node = try {
                        router.nodeFor(target)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: MuseNodeException) {
                        Logger.w(TAG, "pinned compute node unavailable: " + e.message, e)
                        null
                    }
                    if (node == null) {
                        PinResolution.Blocked("本次运行固定的电脑当前不可用，不会切换到其他电脑。")
                    } else {
                        PinResolution.Node(node)
                    }
                }
            }
        }
    }

    private fun appFilesDir(): File? = runCatching {
        org.koin.core.context.GlobalContext.getOrNull()
            ?.get<android.content.Context>()
            ?.filesDir
    }.onFailure { Logger.w(TAG, "读取应用目录失败: " + it.javaClass.simpleName) }
        .getOrNull()

    private sealed interface PinResolution {
        data object NotPinned : PinResolution
        data class Node(val node: RemoteComputeNodeEntity) : PinResolution
        data class Blocked(val message: String) : PinResolution
    }

    private suspend fun resolveNode(nodeId: String): RemoteComputeNodeEntity? {
        if (nodeId.isNotBlank()) {
            val node = router.nodeById(nodeId) ?: return null
            return node.takeIf { candidate -> router.onlineNodes().any { it.nodeId == candidate.nodeId } }
        }
        val target = router.resolve(ComputeTargetRouter.TARGET_CLOUD, io.zer0.muse.computenode.TaskCategory.GENERAL)
        val remote = target as? io.zer0.muse.computenode.ComputeTarget.RemoteNode
        return remote?.let { router.nodeFor(it) }
    }

    private fun unsupportedInstall(ecosystem: EnvEcosystem, packages: List<String>): ToolOutcome = ToolOutcome.error(
        content = "此安装需要系统权限，当前工具不支持。请在云端电脑上手动安装。",
        details = mapOf(
            "errorType" to "unsupported_install",
            "code" to "SYSTEM_INSTALL_UNAVAILABLE",
            "ecosystem" to ecosystem.wireValue,
            "packages" to packages,
            "allowSystem" to false,
        ),
    )

    private fun appendOutput(node: RemoteComputeNodeEntity, outputTail: String) {
        val bus = progressBus ?: return
        val source = "remote-env:" + node.name.ifBlank { node.nodeId }
        outputTail.split('\n').forEach { line ->
            val cleaned = line.trimEnd()
            if (cleaned.isNotBlank()) {
                bus.appendSandboxLog(taskId = "", source = source, text = cleaned)
            }
        }
    }

    private fun parsePackages(raw: String): List<String> = raw.split(PACKAGE_SPLIT_REGEX)
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .distinct()

    companion object {
        const val NAME = "remote_ensure_env"
        private const val TAG = "RemoteEnvEnsureTool"
        private val PACKAGE_SPLIT_REGEX = Regex("[,;\\s]+")
    }
}

/** remote_ensure_env 注册器。 */
class RemoteEnvEnsureToolRegistrar(
    private val toolRegistry: ToolRegistry,
    private val tool: RemoteEnvEnsureTool,
) {
    init {
        registerAll()
    }

    fun registerAll() {
        toolRegistry.registerOutcomeWithContext(tool.toolDef()) { args, executionContext ->
            tool.execute(args, executionContext)
        }
    }
}
