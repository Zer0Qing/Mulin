package io.zer0.muse.tools

import io.zer0.muse.automation.core.AutomationManager
import io.zer0.muse.automation.core.SCREEN_AUTOMATION_OFF
import io.zer0.muse.automation.core.isScreenAutomationTool
import io.zer0.muse.tools.ToolRequirements.Channel

/**
 * v2.6.7: tool_status —— 一次告诉模型「现在真正能用什么」。
 *
 * ## 为什么需要它
 *
 * 助手自审原话：「206 个工具，而且没有地图。我一开始根本不知道自己有什么，
 * 是靠 find_tools 空查询才拿到全表。档位和'我能不能用'没关系。」
 *
 * 现状的问题不是工具少，是**边界不清**：schema 里有 200+ 个名字，
 * 但其中依赖无障碍/Shizuku/Root 的那批在通道未就绪时必然失败。
 * 模型只能在调用时撞墙才知道，这会产出一句「我帮你点一下」然后当场失败 ——
 * 比根本不提供更伤体验。
 *
 * 本工具把「已注册」和「现在能用」拆开报：
 *  - usable：本轮真能调用的（含应用内工具 + 通道已就绪的）
 *  - blocked：已注册但通道未就绪的，附缺什么、怎么开
 *
 * 这样模型在动手前就能知道自己手脚被绑到什么程度，而不是先许诺再失败。
 */
object ToolStatusTool {
    internal const val TOOL_NAME = "tool_status"

    /** 受阻清单每行最多列几个工具名，避免一行过长。 */
    private const val BLOCKED_PREVIEW_LIMIT = 14

    /** 清单标题：与具体条目一起返回给模型，用户可在工具回执里直接看到。 */
    private const val TOOL_ACCESS_SECTION = "### 工具可用清单（按当前助手与对话）"

    fun toolDef(): ToolRegistry.ToolDef = ToolRegistry.ToolDef(
        name = TOOL_NAME,
        description = "查询工具的授权和通道条件，包含屏幕自动化总开关。" +
            "需要读屏、点按、滑动或执行设备命令时可先查看。具体操作、脚本环境和数据以调用回执为准。",
        parameters = mapOf(
            "detail" to "Optional. 'summary' (default) = counts plus blocked list; 'full' = also list every usable tool name.",
        ),
        required = emptySet(),
        category = "built-in",
        riskLevel = ToolRiskLevel.SAFE,
    )

    /**
     * 执行。
     *
     * @param args 参数（detail）
     * @param registry 工具注册表（用于枚举已注册工具）
     * @param automation 自动化管理器（用于读通道状态）
     * @param runtimePermissionChecks 单项运行时权限探针（contacts/sms/notification 等）
     * @param executionContext 宿主会话上下文；缺省时只报告通道状态，不枚举无法核对归属的工具
     */
    suspend fun execute(
        args: Map<String, String>,
        registry: ToolRegistry,
        automation: AutomationManager,
        runtimePermissionChecks: Map<Channel, Boolean> = emptyMap(),
        executionContext: ToolExecutionContext? = null,
    ): String {
        val detail = args["detail"]?.trim()?.lowercase() ?: "summary"
        val state = automation.refreshPermissions()
        val permissions = runtimePermissionChecks + registry.postChannel()
        val channels = buildChannels(state, permissions)
        val screenEnabled = registry.isScreenAutomationEnabled()
        val catalog = executionContext?.let { registry.toolCatalog(it) }
        val criteria = catalog?.criteria
        val ui = executionContext?.appUiVisibility
        val allowsAppUi = executionContext?.isSubagentContext == false && ui?.current?.invoke() == true
        val registered = if (criteria == null) null else catalog.definitions
            .filter { it.name != AppUiVisibilityTool.NAME || allowsAppUi }
            .map { it.name }
        if (registered == null || catalog == null) {
            return buildString {
                appendLine("## 工具通道条件")
                appendLine()
                appendChannelSection(state, permissions)
                appendLine()
                appendLine("屏幕自动化：${if (screenEnabled) "已开启" else "已关闭"}")
                if (!screenEnabled) appendLine(SCREEN_AUTOMATION_OFF)
                appendLine("当前调用没有可用的会话可见目录，未列出工具名称。请在正常会话中调用 tool_status。")
            }
        }
        val directoryRestricted = registry.hasDirectoryBinding(executionContext.sessionId)
        val (directoryBlocked, directoryAllowed) = registered.partition {
            io.zer0.muse.workspace.WorkspaceToolScope.refusalForBoundDirectory(it, directoryRestricted) != null
        }
        val scoped = catalog
        val checks = registry.checkCatalog(scoped, registered.toSet(), directoryRestricted, executionContext)
        val (dependencyBlocked, eligible) = directoryAllowed.partition { it in checks.blocked }
        val (screenOff, candidates) = eligible.partition { !screenEnabled && isScreenAutomationTool(it) }
        val uncheckedChannels = Channel.entries.toSet() - permissions.keys -
            setOf(Channel.ACCESSIBILITY, Channel.SHELL, Channel.ROOT)
        val possibleChannels = channels + uncheckedChannels
        val (possible, blocked) = candidates.partition { ToolRequirements.isUsable(it, possibleChannels) }
        val verifiedSkills = if (registry.catalogChecks == null) emptySet() else scoped.skills.keys
        val checkNeeded = scoped.definitions.filter { def ->
            checks.needsCheck(def, verifiedSkills, executionContext.executionTarget)
        }.mapTo(mutableSetOf()) { it.name }
        val (ready, unchecked) = possible.partition { ToolRequirements.isUsable(it, channels) && it !in checkNeeded }
        val loadedNames = scoped.loaded
        val mcpOnDemand = ToolExposurePolicy.onDemandMcpNames(registered)
        val onDemand = registered.filter { isOnDemand(it) || it in mcpOnDemand || it in scoped.skills }
        val loadedOnDemand = onDemand.filter { it in loadedNames }
        val notLoadedOnDemand = onDemand.filter { it !in loadedNames }

        return buildString {
            appendLine("## 工具通道条件")
            appendLine()
            appendChannelSection(state, permissions)
            appendLine()
            appendLine("屏幕自动化：${if (screenEnabled) "已开启" else "已关闭"}")
            appendLine(scoped.stages(registered.toSet()))
            (checks.localRuntime.keys - checks.blocked.keys).forEach { appendLine("$it ${checks.runtimeHint(it)}") }
            dependencyBlocked.forEach { appendLine("$it ${checks.blocked[it]}") }
            if (detail == "full" && scoped.offered != null) {
                appendLine("已下发：" + registered.filter { it in scoped.offered }.joinToString())
                appendLine("本轮未下发：" + registered.filter { it !in scoped.offered }.joinToString())
            }
            appendLine(
                "工具目录（可发现）共 ${registered.size} 个，满足已检查通道条件 ${ready.size} 个，" +
                    "受阻 ${blocked.size + screenOff.size + directoryBlocked.size + dependencyBlocked.size} 个，执行条件待确认 ${unchecked.size} 个。",
            )
            if (criteria != null && ToolConfigStore.UNREADABLE in criteria.deniedToolNames) {
                appendLine("工具审批策略不可读：当前按保守策略阻止执行；请打开 设置 → 工具 检查授权。")
            }
            val deniedCount = criteria?.deniedToolNames?.count { it != ToolConfigStore.UNREADABLE } ?: 0
            if (deniedCount > 0) {
                appendLine("有 $deniedCount 个工具被审批策略禁用；可在 设置 → 工具 中重新启用。")
            }
            if (criteria != null && criteria.mcpServerIds.isNotEmpty()) {
                appendLine("已绑定 MCP 服务：目录只包含当前已注册工具；缺少预期工具时请在 助手设置 → 工具 检查连接。")
            }
            if (executionContext.sessionId != null) {
                appendLine("按需工具：已装载 ${loadedOnDemand.size} 个，未加载 ${notLoadedOnDemand.size} 个（可用 find_tools 检索装载）。")
            }
            appendLine("目录只表示可发现；满足通道条件且进入本轮工具表、通过审批后才能执行。")
            if (directoryBlocked.isNotEmpty()) {
                appendLine("目录授权：有 ${directoryBlocked.size} 项需要改用工作区工具。请在工作区核对已授权目录。")
            }
            appendLine("网络请求按工具批准与请求参数判定。设备操作另需对应通道许可。")
            if (screenOff.isNotEmpty()) {
                appendLine("屏幕自动化关闭，相关工具 ${screenOff.size} 个暂不可执行。")
                appendLine(SCREEN_AUTOMATION_OFF)
            }
            if (blocked.isNotEmpty()) {
                appendLine()
                appendLine("### 通道条件未满足（需要授权/连接，可恢复）")
                appendBlockedSection(blocked, possibleChannels)
                appendLine()
            }
            if (detail == "full" && ready.isNotEmpty()) {
                appendLine()
                appendLine("### 满足已检查通道条件")
                append(ready.joinToString(", "))
            }
            if (detail == "full" && unchecked.isNotEmpty()) {
                appendLine()
                appendLine("### 执行条件待确认")
                append(unchecked.joinToString(", "))
            }
            if (detail == "full" && screenOff.isNotEmpty()) {
                appendLine()
                appendLine("### 屏幕自动化关闭（可恢复）")
                append(screenOff.joinToString(", "))
            }
            if (detail == "full" && loadedOnDemand.isNotEmpty()) {
                appendLine()
                appendLine("### 已按需装载")
                append(loadedOnDemand.joinToString(", "))
            }
            if (detail == "full" && notLoadedOnDemand.isNotEmpty()) {
                appendLine()
                appendLine("### 未加载（可发现）")
                append(notLoadedOnDemand.joinToString(", "))
            }
            appendLine()
            appendLine(TOOL_ACCESS_SECTION)
            appendLine(
                ToolExposurePolicy.toolAccessReport(
                    assistantId = executionContext.assistantId ?: "default",
                    sessionId = executionContext.sessionId,
                    effectiveAtMs = System.currentTimeMillis(),
                    entries = accessEntries(
                        registered = registered,
                        denied = criteria?.deniedToolNames.orEmpty(),
                        directoryBlocked = directoryBlocked.toSet(),
                        screenOff = screenOff.toSet(),
                        blocked = blocked.toSet(),
                        dependencies = checks.blocked,
                        unchecked = unchecked.toSet(),
                        loaded = loadedNames,
                        onDemand = onDemand.toSet(),
                        riskOf = { name -> scoped.definitions.firstOrNull { it.name == name }?.riskLevel },
                    ),
                ),
            )
        }
    }

    /** 每个已登记工具在当前会话里的实际可用档位与原因；已移除/已撤权的名字归入不可用。 */
    private fun accessEntries(
        registered: List<String>,
        denied: Set<String>,
        directoryBlocked: Set<String>,
        screenOff: Set<String>,
        blocked: Set<String>,
        dependencies: Map<String, String>,
        unchecked: Set<String>,
        loaded: Set<String>,
        onDemand: Set<String>,
        riskOf: (String) -> ToolRiskLevel?,
    ): List<ToolExposurePolicy.ToolAccessEntry> = registered.map { name ->
        val reason = when {
            ToolConfigStore.UNREADABLE in denied -> "工具审批策略不可读，已阻止执行"
            name in denied -> "已被用户禁用"
            name in directoryBlocked -> "需要改用工作区工具"
            name in screenOff -> "屏幕自动化已关闭"
            name in blocked -> "通道条件未满足"
            name in dependencies -> dependencies[name]
            name in unchecked -> "执行条件待确认"
            else -> null
        }
        val needsConfirmation = reason == null &&
            (ToolPermissionResolver.riskLevelFor(name) != ToolRiskLevel.SAFE ||
                riskOf(name)?.let { it != ToolRiskLevel.SAFE } == true)
        ToolExposurePolicy.toolAccessEntry(
            name = name,
            unavailableReason = reason,
            needsConfirmation = needsConfirmation,
            onDemand = name in onDemand,
            loaded = name in loaded,
        )
    }

    private fun isOnDemand(name: String): Boolean = when (ToolCategories.categoryOf(name)) {
        ToolCategory.OPTIONAL, ToolCategory.GLOBAL -> true
        ToolCategory.CORE, ToolCategory.STANDARD, ToolCategory.LEGACY, null -> false
    }

    /** 把三层自动化 + 单项运行时权限合成可用通道集合。 */
    private fun buildChannels(state: AutomationManager.PermissionState, runtimePermissionChecks: Map<Channel, Boolean>): Set<Channel> =
        buildSet {
            if (state.accessibilityEnabled) add(Channel.ACCESSIBILITY)
            if (state.shellEnabled) add(Channel.SHELL)
            if (state.rootEnabled) add(Channel.ROOT)
            runtimePermissionChecks.forEach { (ch, granted) -> if (granted) add(ch) }
        }

    /** 通道就绪状态段。 */
    private fun StringBuilder.appendChannelSection(
        state: AutomationManager.PermissionState,
        runtimePermissionChecks: Map<Channel, Boolean>,
    ) {
        appendLine("通道状态:")
        appendLine(
            "- 无障碍: " +
                if (state.accessibilityEnabled) "可用" else "未开启（设置 → 辅助功能 → 已下载的服务 → 沐聆）",
        )
        appendLine(
            "- Shell(Shizuku/adb): " +
                if (state.shellEnabled) {
                    "可用"
                } else {
                    "不可用（${state.shizukuMessage}；设置 → 高级 → Shizuku）"
                },
        )
        appendLine("- Root: ${if (state.rootEnabled) "可用" else "未获取（需要 root 权限）"}")
        runtimePermissionChecks[Channel.TERMUX]?.let {
            appendLine(
                "- Termux: " +
                    if (it) {
                        "已安装并授权，命令回传待实际执行确认"
                    } else {
                        "安装或授权条件未满足（安装并授权支持外部命令的 Termux）"
                    },
            )
        }
        val granted = runtimePermissionChecks.filter { (channel, enabled) -> channel != Channel.TERMUX && enabled }.keys
        val missing = runtimePermissionChecks.filter { (channel, enabled) -> channel != Channel.TERMUX && !enabled }.keys
        if (granted.isNotEmpty()) appendLine("- 单项权限已授予: ${granted.joinToString("、") { it.label() }}")
        if (missing.isNotEmpty()) {
            appendLine("- 单项权限缺失: ${missing.joinToString("、") { it.label() }}（到系统设置或应用权限页授予）")
        }
        appendLine("- 最高可用层级: ${state.highestLevelName()}")
    }

    /** 受阻工具按"缺什么"分组，便于一次说清开哪一项能解锁多少。 */
    private fun StringBuilder.appendBlockedSection(blocked: List<String>, channels: Set<Channel>) {
        blocked.groupBy { missingChannelsOf(it, channels) }
            .entries
            .sortedByDescending { it.value.size }
            .forEach { (missing, tools) ->
                val label = if (missing.isEmpty()) {
                    "其他"
                } else {
                    missing.joinToString(" 或 ") { "${it.label()}（${it.recoveryPath()}）" }
                }
                val tail = if (tools.size > BLOCKED_PREVIEW_LIMIT) " …" else ""
                appendLine(
                    "- 需要 $label （${tools.size} 个）: " +
                        tools.take(BLOCKED_PREVIEW_LIMIT).joinToString(", ") + tail,
                )
            }
    }

    /** 计算某工具缺哪些通道（用于分组展示）。单表达式，避免多点 return。 */
    private fun missingChannelsOf(toolName: String, available: Set<Channel>): Set<Channel> {
        val req = ToolRequirements.of(toolName)
        val missingAll = req.allOf.filterNot { it in available }.toSet()
        val anyUnsatisfied = req.anyOf.isNotEmpty() && req.anyOf.none { it in available }
        return when {
            missingAll.isNotEmpty() -> missingAll
            anyUnsatisfied -> req.anyOf
            else -> emptySet()
        }
    }

    private fun Channel.label(): String = when (this) {
        Channel.ACCESSIBILITY -> "无障碍"
        Channel.SHELL -> "Shizuku/ADB"
        Channel.ROOT -> "Root"
        Channel.TERMUX -> "Termux"
        Channel.USAGE_STATS -> "使用情况访问"
        Channel.NOTIFICATION_POST -> "发布通知（至少一个渠道，实际优先级另查）"
        Channel.NOTIFICATION_LISTENER -> "通知使用权"
        Channel.CONTACTS -> "联系人"
        Channel.SMS -> "短信"
        Channel.PHONE_CALL -> "电话"
        Channel.CALENDAR -> "日历读取"
        Channel.CALENDAR_WRITE -> "日历写入"
        Channel.LOCATION -> "定位"
        Channel.WRITE_SYSTEM_SETTINGS -> "修改系统设置"
        Channel.RUNTIME -> "运行时权限"
    }

    private fun Channel.recoveryPath(): String = when (this) {
        Channel.ACCESSIBILITY -> "设置 → 辅助功能 → 已下载的服务 → 沐聆"
        Channel.SHELL -> "设置 → 高级 → Shizuku"
        Channel.ROOT -> "获取 Root 权限"
        Channel.TERMUX -> "安装并授权支持外部命令的 Termux"
        Channel.USAGE_STATS -> "设置 → 应用 → 特殊权限 → 使用情况访问"
        Channel.NOTIFICATION_POST -> "设置 → 通知 → 应用及优先级渠道"
        Channel.NOTIFICATION_LISTENER -> "设置 → 通知 → 通知使用权"
        Channel.CONTACTS -> "授予联系人权限"
        Channel.SMS -> "授予短信权限"
        Channel.PHONE_CALL -> "授予电话权限"
        Channel.CALENDAR -> "授予日历读取权限"
        Channel.CALENDAR_WRITE -> "授予日历写入权限"
        Channel.LOCATION -> "授予定位权限"
        Channel.WRITE_SYSTEM_SETTINGS -> "设置 → 应用 → 特殊应用权限 → 修改系统设置"
        Channel.RUNTIME -> "授予对应运行时权限"
    }
}

/** 把只覆盖三档通道的运行状态映射为需求判定用的通道集合。 */
internal fun ToolPermissionStatus.toRequirementChannels(): Set<Channel> = buildSet {
    if (accessibility) add(Channel.ACCESSIBILITY)
    if (shellTier) {
        add(Channel.SHELL)
        add(Channel.ROOT)
    }
    if (termux) add(Channel.TERMUX)
}

/**
 * 只对已探测通道下结论：未探测的通道可能就绪，不能误判为受阻。
 * allOf 缺任一即受阻；anyOf 仅在全部候选都已探测且都不可用时受阻。
 */
internal fun missingRequirementChannels(
    toolName: String,
    available: Set<Channel>,
    probed: Set<Channel>,
): Set<Channel> {
    val requirement = ToolRequirements.of(toolName)
    if (requirement.isUnconditional) return emptySet()
    val missingAll = requirement.allOf.filter { it in probed && it !in available }.toSet()
    if (missingAll.isNotEmpty()) return missingAll
    val probedAny = requirement.anyOf.filter { it in probed }.toSet()
    val anyUnsatisfied = probedAny.isNotEmpty() &&
        probedAny.size == requirement.anyOf.size &&
        probedAny.none { it in available }
    return if (anyUnsatisfied) requirement.anyOf else emptySet()
}

internal fun Channel.englishLabel(): String = when (this) {
    Channel.ACCESSIBILITY -> "Accessibility"
    Channel.SHELL -> "Shizuku/Shell"
    Channel.ROOT -> "Root"
    Channel.TERMUX -> "Termux"
    Channel.USAGE_STATS -> "Usage access"
    Channel.NOTIFICATION_POST -> "Notification posting and priority channel"
    Channel.NOTIFICATION_LISTENER -> "Notification access"
    Channel.CONTACTS -> "Contacts"
    Channel.SMS -> "SMS"
    Channel.PHONE_CALL -> "Phone"
    Channel.CALENDAR -> "Calendar read"
    Channel.CALENDAR_WRITE -> "Calendar write"
    Channel.LOCATION -> "Location"
    Channel.WRITE_SYSTEM_SETTINGS -> "Modify system settings"
    Channel.RUNTIME -> "Runtime permission"
}
