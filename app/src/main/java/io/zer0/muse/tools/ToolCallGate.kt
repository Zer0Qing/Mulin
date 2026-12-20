package io.zer0.muse.tools

import io.zer0.common.Logger
import io.zer0.muse.automation.core.isScreenAutomationTool
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.agentbot.StagedArtifactStore
import io.zer0.muse.workspace.WorkspaceManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal object ToolApprovalScopeFactory {
    private val WORKSPACE_TARGET_KEYS: Map<String, List<String>> = mapOf(
        WorkspaceTool.NAME_WRITE to listOf("path"),
        WorkspaceTool.NAME_EDIT to listOf("path"),
        WorkspaceTool.NAME_DELETE to listOf("path"),
        WorkspaceTool.NAME_MKDIR to listOf("path"),
        WorkspaceTool.NAME_MOVE to listOf("from", "to"),
        WorkspaceTool.NAME_COPY to listOf("from", "to"),
        WorkspaceDocumentTool.NAME to listOf("path"),
        "write_file" to listOf("path"),
    )

    fun argumentsHash(argumentsJson: String): String =
        argumentsHash(toolArgsToMap(parseToolArguments(argumentsJson)))

    fun argumentsHash(args: Map<String, Any?>): String {
        val source = (args as? TypedToolArguments)?.source
            ?: JsonObject(args.toSortedMap().mapValues { (_, value) -> jsonValue(value) })
        return StagedArtifactStore.hashOf(canonicalToolJson(source).toString())
    }

    fun deviceId(toolName: String): String =
        if (isScreenAutomationTool(toolName)) "local" else ToolApprovalScope.NO_DEVICE

    suspend fun create(
        assistantId: String?,
        sessionId: String?,
        toolName: String,
        args: Map<String, Any?>,
        resourceVersionResolver: suspend (String, String, Map<String, Any?>) -> String? =
            { session, tool, arguments -> resourceVersion(session, tool, arguments) },
    ): ToolApprovalScope? {
        if (assistantId.isNullOrBlank() || sessionId.isNullOrBlank()) return null
        val argumentsHash = argumentsHash(args)
        if (argumentsHash.isBlank()) return null
        val resourceVersion = resourceVersionResolver(sessionId, toolName, args) ?: return null
        return ToolApprovalScope(
            assistantId = assistantId,
            sessionId = sessionId,
            argumentsHash = argumentsHash,
            resourceVersion = resourceVersion,
            deviceId = deviceId(toolName),
            permissionRevision = ToolApprovalScope.LIVE_POLICY,
        )
    }

    suspend fun createFromJson(
        assistantId: String?,
        sessionId: String?,
        toolName: String,
        argumentsJson: String,
        workspaceProvider: () -> WorkspaceManager? = ::workspaceManager,
    ): ToolApprovalScope? = create(
        assistantId = assistantId,
        sessionId = sessionId,
        toolName = toolName,
        args = toolArgsToMap(parseToolArguments(argumentsJson)),
        resourceVersionResolver = { session, tool, arguments ->
            resourceVersion(session, tool, arguments, workspaceProvider)
        },
    )

    suspend fun fromPluginContext(toolName: String, argumentsJson: String): ToolApprovalScope? {
        val origin = currentCoroutineContext()[io.zer0.muse.data.plugin.PluginSessionContext] ?: return null
        val assistantId = origin.assistantId?.takeIf(String::isNotBlank)
            ?: origin.execution?.assistantId?.takeIf(String::isNotBlank)
            ?: return null
        return createFromJson(assistantId, origin.sessionId, toolName, argumentsJson)
    }

    suspend fun resourceVersion(
        sessionId: String,
        toolName: String,
        args: Map<String, Any?>,
        workspaceProvider: () -> WorkspaceManager? = ::workspaceManager,
    ): String? {
        // MCP 工具把当前服务身份纳入审批作用域：服务参数改变或重连后，并发审批随之失效。
        if (ToolIdentityBinding.isMcpTool(toolName)) {
            val identity = ToolIdentityBinding.mcpIdentityResolver?.invoke(toolName) ?: return "mcp:unavailable"
            return "mcp:" + StagedArtifactStore.hashOf(identity)
        }
        val keys = WORKSPACE_TARGET_KEYS[toolName] ?: return ToolApprovalScope.NO_RESOURCE
        val targets = keys.map { key -> (args[key] as? String)?.trim().orEmpty() }
        if (targets.any(String::isBlank)) return null
        val manager = workspaceProvider() ?: return null
        val mounts = manager.sessionMountIds(sessionId)
        val snapshots = targets.distinct().sorted().map { target ->
            val version = when (val snapshot = manager.readSnapshotForWrite(target, mounts)) {
                is WorkspaceManager.WriteSnapshot.Existing ->
                    StagedArtifactStore.hashSnapshot(snapshot.content)
                WorkspaceManager.WriteSnapshot.Missing -> StagedArtifactStore.MISSING_TARGET_HASH
                is WorkspaceManager.WriteSnapshot.Refused -> return null
            }
            "$target\u001f$version"
        }
        return StagedArtifactStore.hashOf(snapshots.joinToString("\n")).ifBlank { null }
    }

    private fun workspaceManager(): WorkspaceManager? =
        org.koin.core.context.GlobalContext.getOrNull()?.getOrNull<WorkspaceManager>()

    private fun jsonValue(value: Any?): JsonElement = when (value) {
        null -> JsonNull
        is JsonElement -> value
        is String -> JsonPrimitive(value)
        is Number -> JsonPrimitive(value)
        is Boolean -> JsonPrimitive(value)
        is Map<*, *> -> JsonObject(
            value.entries.associate { (key, item) -> key.toString() to jsonValue(item) }.toSortedMap(),
        )
        is Iterable<*> -> JsonArray(value.map(::jsonValue))
        is Array<*> -> JsonArray(value.map(::jsonValue))
        else -> JsonPrimitive(value.toString())
    }
}

/**
 * 不在聊天循环里、却需要调用工具的**唯一审批闸门**。
 *
 * 存在的理由是防漂移：子代理与插件都会"从别处发起一次工具调用"，
 * 而审批判定（风险等级、会话权限模式、单工具策略、参数级硬拒）只该有一处定义。
 * 两处各写一份的必然结局是其中一份更宽松 —— 那宽松的份就是绕审批的洞。
 *
 * 两条路径，方向都是**只紧不松**：
 *
 *  1. **有审批通道**（前台会话已把 [ToolApprovalRouter.delegate] 注册好）：
 *     整次调用交给主会话审批链，模式/策略/全量参数都由它取，
 *     发起方的放行范围因此不会超过宿主会话。
 *  2. **没有审批通道**（后台任务、无界面）：本地用同一个解析器判定，且兜底更保守 ——
 *     风险取不到按 `HIGH`、只认用户显式配置的单工具策略（未配置 ≠ 已放行）、
 *     模式取全局默认（读不到按 `STRICT`）；并且**只有 Auto/Approved 才放行**：
 *     `Pending` 在没有卡片可弹时等同于拒绝，绝不静默放行。
 */
class ToolCallGate(
    private val approvalRouter: ToolApprovalRouter,
    private val toolRegistry: ToolRegistry,
    private val toolConfigStore: ToolConfigStore,
    private val settings: SettingsRepository? = null,
    private val sessionPermissionStore: SessionPermissionStore? = null,
) {

    /** 闸门结论。[reason] 是给模型看的：要能让它知道该改道去做什么。 */
    data class Outcome(val allowed: Boolean, val reason: String = "") {
        companion object {
            val ALLOWED = Outcome(allowed = true)
        }
    }

    /**
     * @param toolName 被调用的工具名
     * @param toolCallId 本次调用的 id（审批卡按它回填）
     * @param argumentsJson 全量参数 JSON；判定用全量，审批卡只展示预览
     * @param subject 发起方称呼，出现在拒绝文案里（"子 agent" / "插件"）
     */
    suspend fun gate(toolName: String, toolCallId: String, argumentsJson: String, subject: String): Outcome {
        val args = parseToolArgs(toolName, argumentsJson)
        val explicit = kotlin.coroutines.coroutineContext[io.zer0.muse.data.plugin.ToolPkgToolApproval] != null
        return if (explicit || approvalRouter.delegate != null) {
            viaBridge(toolName, toolCallId, argumentsJson, args, subject, explicit)
        } else {
            withoutBridge(toolName, args, subject)
        }
    }

    suspend fun gateScoped(
        scope: ToolApprovalScope,
        toolName: String,
        toolCallId: String,
        argumentsJson: String,
        subject: String,
    ): Outcome {
        if (!scope.hasRequiredBinding()) {
            return Outcome(allowed = false, reason = "工具 '$toolName' 缺少可核验的审批作用域")
        }
        if (ToolApprovalScopeFactory.argumentsHash(argumentsJson) != scope.argumentsHash) {
            return Outcome(allowed = false, reason = "工具 '$toolName' 的审批参数已变化，请重新请求")
        }
        val args = parseToolArgs(toolName, argumentsJson)
        val currentResourceVersion = ToolApprovalScopeFactory.resourceVersion(scope.sessionId, toolName, args)
            ?: return Outcome(allowed = false, reason = "工具 '$toolName' 的目标版本无法确认，未执行")
        if (currentResourceVersion != scope.resourceVersion) {
            return Outcome(allowed = false, reason = "工具 '$toolName' 的目标已变化，请重新请求")
        }
        if (ToolApprovalScopeFactory.deviceId(toolName) != scope.deviceId) {
            return Outcome(allowed = false, reason = "工具 '$toolName' 的执行设备已变化，请重新请求")
        }
        val explicit = kotlin.coroutines.coroutineContext[io.zer0.muse.data.plugin.ToolPkgToolApproval] != null
        return if (explicit || approvalRouter.delegate != null) {
            viaBridge(toolName, toolCallId, argumentsJson, args, subject, explicit, scope)
        } else {
            withoutBridge(toolName, args, subject, scope.sessionId)
        }
    }

    /**
     * 本地权限策略预判（供中枢持久审批在建卡前先咨询会话权限模式与单工具配置）：
     *  - 用户选择了「完全放权」([SessionPermissionMode.TRUSTED])或单工具配置了 [ToolApprovalPolicy.ALWAYS_ALLOW] → [ToolApprovalState.Auto]，直接放行、不建审批卡；
     *  - 用户配置了 [ToolApprovalPolicy.ALWAYS_DENY] 或命中参数级硬拒 → [ToolApprovalState.Denied]，直接拒绝；
     *  - 用户配置了 [ToolApprovalPolicy.AUTO_REVIEW] → 由 [ToolAutoReviewer] 复核：只读/工作区内安全写入 [ToolApprovalState.Auto]，其余 [ToolApprovalState.Pending]；
     *  - 其余需询问场景 → [ToolApprovalState.Pending]，交由持久审批链路处理。
     */
    suspend fun resolveLocalState(
        toolName: String,
        argumentsJson: String,
        fallbackMode: SessionPermissionMode = SessionPermissionMode.ASK,
        assistantId: String? = null,
        sessionId: String? = null,
    ): ToolApprovalState {
        val args = parseToolArgs(toolName, argumentsJson)
        val defaultMode = try {
            settings?.defaultSessionPermissionModeFlow?.first() ?: fallbackMode
        } catch (e: CancellationException) {
            throw e
        } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
            Logger.w(TAG, "读取会话权限模式失败,按 $fallbackMode 处理", e)
            fallbackMode
        }
        val mode = if (sessionId != null && sessionPermissionStore != null) {
            try {
                sessionPermissionStore.getMode(sessionId, defaultMode)
            } catch (e: CancellationException) {
                throw e
            } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
                Logger.w(TAG, "读取单会话权限模式失败,按 $defaultMode 处理", e)
                defaultMode
            }
        } else {
            defaultMode
        }
        val allowedThisSession = sessionId != null && sessionPermissionStore?.isAllowedThisSession(sessionId, toolName) == true
        return try {
            val existing = ToolPermissionResolver.resolveRegistered(
                requiresFreshApproval = toolRegistry.requiresFreshMcpApproval(toolName),
                toolName = toolName,
                risk = gateRiskLevel(toolName),
                mode = mode,
                perToolPolicy = effectivePerToolPolicy(explicitPolicyOf(toolName), allowedThisSession),
                args = args,
            )
            if (assistantId == null) {
                existing
            } else {
                confirmSensitiveWrite(
                    toolName,
                    toolConfigStore.assistantPolicies.current(assistantId, toolName).applyTo(existing),
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
            Logger.w(TAG, "工具审批预判异常,按拒绝处理: tool=$toolName", e)
            ToolApprovalState.Denied(
                "审批判定异常(${e.message ?: e.javaClass.simpleName})",
                source = DenySource.SYSTEM,
            )
        }
    }

    /** 有通道：交给主会话审批链。审批超时视为拒绝，让发起方改道而不是干等。 */
    private suspend fun viaBridge(
        toolName: String,
        toolCallId: String,
        argumentsJson: String,
        args: Map<String, Any?>,
        subject: String,
        explicit: Boolean,
        scope: ToolApprovalScope? = null,
    ): Outcome {
        if (toolRegistry.requiresFreshMcpApproval(toolName)) {
            return denied(toolName, "Reopen this action in its original foreground conversation.")
        }
        val approval = withTimeoutOrNull(APPROVAL_TIMEOUT_MS) {
            if (scope == null) {
                approvalRouter.request(
                    toolName = toolName,
                    toolCallId = toolCallId,
                    argsPreview = argumentsJson.take(ARGS_PREVIEW_CHARS),
                    args = args,
                )
            } else {
                approvalRouter.request(
                    toolName = toolName,
                    toolCallId = toolCallId,
                    argsPreview = argumentsJson.take(ARGS_PREVIEW_CHARS),
                    args = args,
                    scope = scope,
                )
            }
        } ?: ToolApprovalState.Denied(
            "审批等待超时(${APPROVAL_TIMEOUT_MS / 1000}s)",
            source = DenySource.TIMEOUT,
        )
        return when (approval) {
            is ToolApprovalState.Approved -> if (explicit && approval.argOverrides.isNotEmpty()) {
                denied(toolName, "Plugin tool approval cannot change arguments")
            } else {
                Outcome.ALLOWED
            }
            is ToolApprovalState.Auto -> if (explicit) denied(toolName, "Plugin tool requires explicit approval") else Outcome.ALLOWED
            is ToolApprovalState.Denied ->
                denied(toolName, "未获批准(${approval.reason.ifBlank { "已被拒绝" }}),$subject 无权调用")
            is ToolApprovalState.Pending, is ToolApprovalState.Answered ->
                denied(toolName, "审批状态未确定,$subject 已放弃调用")
        }
    }

    /** 无通道：本地判定，放行条件比主路径更窄（Pending 弹不出卡一律拒绝）。 */
    private suspend fun withoutBridge(
        toolName: String,
        args: Map<String, Any?>,
        subject: String,
        sessionId: String? = null,
    ): Outcome {
        // 只读一次单工具策略：AUTO_REVIEW 的拒绝文案要按它区分「自动复核未放行」与普通待审批。
        val configuredPolicy = explicitPolicyOf(toolName)
        val allowedThisSession = sessionId != null && sessionPermissionStore?.isAllowedThisSession(sessionId, toolName) == true
        val perToolPolicy = effectivePerToolPolicy(configuredPolicy, allowedThisSession)
        val mode = localPermissionMode(sessionId)
        val resolved = try {
            ToolPermissionResolver.resolveRegistered(
                requiresFreshApproval = toolRegistry.requiresFreshMcpApproval(toolName),
                toolName = toolName,
                risk = gateRiskLevel(toolName),
                mode = mode,
                perToolPolicy = perToolPolicy,
                args = args,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
            // 判定本身出错时按最保守方向处理：拒绝，不放行。
            Logger.w(TAG, "工具审批判定异常,按拒绝处理: tool=$toolName", e)
            ToolApprovalState.Denied(
                "审批判定异常(${e.message ?: e.javaClass.simpleName})",
                source = DenySource.SYSTEM,
            )
        }
        return when (val gated = confirmSensitiveWrite(toolName, resolved)) {
            is ToolApprovalState.Auto, is ToolApprovalState.Approved -> Outcome.ALLOWED
            is ToolApprovalState.Denied ->
                denied(toolName, "未获批准(${gated.reason.ifBlank { "当前权限策略不允许" }}),$subject 无权调用")
            is ToolApprovalState.Pending, is ToolApprovalState.Answered -> {
                val reason =
                    if (perToolPolicy == ToolApprovalPolicy.AUTO_REVIEW) {
                        "自动复核未放行,需要用户审批,但$subject 没有审批通道,$subject 已放弃调用" +
                            "(在主会话里调用该工具会弹出审批卡)"
                    } else {
                        "需要用户审批,但$subject 没有审批通道,$subject 已放弃调用" +
                            "(在主会话里调用该工具会弹出审批卡)"
                    }
                denied(toolName, reason)
            }
        }
    }

    private fun confirmSensitiveWrite(toolName: String, state: ToolApprovalState): ToolApprovalState =
        if ((toolName == MemoryConfigTool.NAME_SET || toolName in MemoryActions.confirm) &&
            state !is ToolApprovalState.Denied &&
            state !is ToolApprovalState.Answered
        ) {
            ToolApprovalState.Pending
        } else {
            state
        }

    private fun denied(toolName: String, reason: String): Outcome = Outcome(allowed = false, reason = "工具 '$toolName' $reason")

    private fun gateRiskLevel(toolName: String): ToolRiskLevel = try {
        toolRegistry.getToolRiskLevel(toolName) ?: ToolPermissionResolver.riskLevelFor(toolName)
    } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
        Logger.w(TAG, "风险等级读取异常,按 HIGH 处理: tool=$toolName", e)
        ToolRiskLevel.HIGH
    }

    /** 只取用户显式配置的单工具策略；未配置必须是 null（**未配置 ≠ 用户放行**）。 */
    private suspend fun explicitPolicyOf(toolName: String): ToolApprovalPolicy? = try {
        toolConfigStore.getConfiguredPolicy(toolName)
    } catch (e: CancellationException) {
        throw e
    } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
        Logger.w(TAG, "单工具策略读取异常,拒绝执行: tool=$toolName", e)
        ToolApprovalPolicy.ALWAYS_DENY
    }

    /** 本地判定用的会话模式：优先单会话覆盖，再取全局默认；读不到按 STRICT（最保守）。 */
    private suspend fun localPermissionMode(sessionId: String? = null): SessionPermissionMode = try {
        val defaultMode = settings?.defaultSessionPermissionModeFlow?.first() ?: SessionPermissionMode.STRICT
        if (sessionId != null && sessionPermissionStore != null) {
            sessionPermissionStore.getMode(sessionId, defaultMode)
        } else {
            defaultMode
        }
    } catch (e: CancellationException) {
        throw e
    } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
        Logger.w(TAG, "会话权限模式读取失败,按 STRICT 处理", e)
        SessionPermissionMode.STRICT
    }

    private fun parseToolArgs(toolName: String, arguments: String): Map<String, Any?> = try {
        toolArgsToMap(parseToolArguments(arguments))
    } catch (error: IllegalArgumentException) {
        Logger.w(TAG, "工具参数解析失败: tool=$toolName")
        emptyMap()
    }

    companion object {
        private const val TAG = "ToolCallGate"

        /** 审批等待的独立超时：用户审卡不该占满整次执行的超时窗。 */
        const val APPROVAL_TIMEOUT_MS = 30_000L

        /** 审批卡参数预览长度；判定一律用全量参数，预览只给人看。 */
        const val ARGS_PREVIEW_CHARS = 200
    }
}
