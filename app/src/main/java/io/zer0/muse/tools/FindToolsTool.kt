package io.zer0.muse.tools

import io.zer0.muse.automation.core.SCREEN_AUTOMATION_OFF
import io.zer0.muse.automation.core.isScreenAutomationTool

/**
 * v2.x 工具瘦身阶段3:find_tools 元工具 — 工具库检索 + 能力总览。
 *
 * 默认分层收窄后,模型每轮只看到 CORE/STANDARD + 命中族 + 会话粘性工具;
 * 需要其他能力时,用本工具按关键词检索**全部已注册工具**(名称+描述),
 * 命中结果写入 [SessionToolLoadRegistry],后续轮次即可直接调用。
 *
 * v2.2.1: 新增"能力总览"模式 —— 空关键词返回全部工具的分组清单(不装载),
 * 让模型能事无巨细地回答"你/这个平台能做什么"。
 *
 * 只读检索:不执行任何工具、不改权限;装载只是让工具"可见",审批照旧。
 */
object FindToolsTool {
    /** 工具名常量(供白名单特例等引用)。 */
    const val TOOL_NAME = "find_tools"

    private const val MAX_RESULTS = 8
    private const val DESCRIPTION_SNIPPET = 140
    private const val LIST_DESCRIPTION_SNIPPET = 80

    fun toolDef() = ToolRegistry.ToolDef(
        name = TOOL_NAME,
        description =
        "Search the tool library by keywords to load matching tools from your next call, " +
            "or pass an empty query for the full capability overview (* = extra system auth).",
        parameters =
        mapOf(
            "query" to "Optional. Keywords describing the capability you need. " +
                "Leave empty to get the full tool list (capability overview).",
        ),
        required = emptySet(),
        category = "built-in",
        riskLevel = ToolRiskLevel.SAFE,
    )

    /**
     * 纯函数检索:按名称/描述关键词匹配,名称命中权重更高;名称命中优先排序。
     *
     * 关键词按空白/中英文逗号/分号拆分,长度 ≥2 的词参与匹配;整串均为单字符时用整串兜底。
     */
    fun search(query: String, tools: List<ToolRegistry.ToolDef>, excludeName: String = TOOL_NAME): List<ToolRegistry.ToolDef> {
        val raw = query.trim().lowercase()
        if (raw.isEmpty()) return emptyList()
        val preferred = preferredCatalogTool(raw)
        val terms =
            raw.split(Regex("[\\s,，、;；]+"))
                .filter { it.length >= 2 }
                .ifEmpty { listOf(raw) }
        return tools
            .asSequence()
            .filter { it.name != excludeName }
            .map { def ->
                val name = def.name.lowercase()
                val desc = def.description.lowercase()
                var score = if (name == preferred || name == raw) 100 else 0
                terms.forEach { term ->
                    if (name.contains(term)) score += 3
                    if (desc.contains(term)) score += 1
                }
                def to score
            }
            .filter { it.second > 0 }
            .sortedWith(compareByDescending<Pair<ToolRegistry.ToolDef, Int>> { it.second }.thenBy { it.first.name })
            .map { it.first }
            .take(MAX_RESULTS)
            .toList()
    }

    /**
     * v2.2.1: 纯函数 —— 渲染全部工具的分组清单(能力总览)。
     *
     * 清单只是"目录",不装载任何工具;模型看到目标后用关键词再查一次才装载,
     * 避免一次总览把所有工具面重新撑回全量。
     *
     * v2.x: 需额外授权的工具名带 * 标记;传入 [status] 时附运行通道状态行。
     */
    fun fullList(tools: List<ToolRegistry.ToolDef>, excludeName: String = TOOL_NAME, status: ToolPermissionStatus? = null): String {
        val visible = tools.filter { it.name != excludeName }
        if (visible.isEmpty()) return "No tools registered."
        val grouped = visible.groupBy { ToolCategories.categoryOf(it.name) }
        val sb = StringBuilder()
        sb.appendLine(
            "Full tool capability list (${visible.size} tools total, session-visible: " +
                "the per-turn schema may expose fewer under the current request and approval policy):",
        )
        if (visible.any { ToolCategories.permissionOf(it.name).isNotEmpty() }) {
            sb.appendLine(
                "* = needs extra system authorization (Shizuku/Root, Accessibility or Termux). " +
                    "Unready channels fail fast with a clear error instead of a misleading success.",
            )
        }
        val sections =
            listOf(
                ToolCategory.CORE to "core 核心",
                ToolCategory.STANDARD to "standard 常用",
                ToolCategory.OPTIONAL to "optional 可选",
                ToolCategory.GLOBAL to "global 高级(需授权/审批)",
                ToolCategory.LEGACY to "legacy 兼容",
                null to "extension 扩展(插件/MCP/技能)",
            )
        sections.forEach { (category, label) ->
            val items = grouped[category].orEmpty().sortedBy { it.name }
            if (items.isEmpty()) return@forEach
            sb.appendLine()
            sb.appendLine("【$label】${items.size}")
            items.forEach { def ->
                val snippet = def.description.replace('\n', ' ').take(LIST_DESCRIPTION_SNIPPET)
                sb.appendLine("- ${markName(def.name)}: $snippet")
            }
        }
        if (status != null) {
            sb.appendLine()
            sb.appendLine(
                "Channel status now — Accessibility=${readyLabel(status.accessibility)}, " +
                    "Shizuku/Root=${readyLabel(status.shellTier)}, Termux=${readyLabel(status.termux)}. " +
                    "Tools whose channels are NOT READY stay discoverable but need authorization before use; " +
                    "run tool_status for the exact enable path.",
            )
        }
        sb.appendLine()
        sb.appendLine(
            "以上为完整目录。要使用其中某个工具:用它的名称或关键词再次调用 find_tools," +
                "命中后可按需加载，执行仍按当前授权判定。未就绪时按恢复路径开通。" +
                "应用功能可用 knowledge_search(internal_only=true) 查询。",
        )
        return sb.toString().trimEnd()
    }

    /** 需额外授权的工具名加 * 标记(与 fullList 图例对应)。 */
    private fun markName(name: String): String = if (ToolCategories.permissionOf(name).isEmpty()) name else "$name*"

    private fun readyLabel(ready: Boolean): String = if (ready) "READY" else "NOT READY"

    /** 检索结果里的权限注记(含当前就绪状态,便于提前判断)。 */
    private fun permissionHint(name: String, status: ToolPermissionStatus?): String {
        val required = ToolCategories.permissionOf(name)
        if (required.isEmpty()) return ""
        val needs = required.joinToString(" or ") { it.enLabel() }
        return when (status?.satisfiedAny(required)) {
            true -> " [needs $needs; ready]"
            false -> " [needs $needs; NOT READY]"
            null -> " [needs $needs]"
        }
    }

    /** 目录命中但当前不可直接执行时给出原因与恢复入口，避免把可发现误报成可执行。 */
    private fun authorizationBlock(name: String, status: ToolPermissionStatus?, screenEnabled: Boolean): String? {
        if (!screenEnabled && isScreenAutomationTool(name)) {
            return "$SCREEN_AUTOMATION_OFF 重新开启后再次调用 find_tools。"
        }
        if (status == null) return null
        val probed = setOf(
            ToolRequirements.Channel.ACCESSIBILITY,
            ToolRequirements.Channel.SHELL,
            ToolRequirements.Channel.ROOT,
            ToolRequirements.Channel.TERMUX,
        )
        val missing = missingRequirementChannels(name, status.toRequirementChannels(), probed)
        if (missing.isEmpty()) return null
        val note = ToolRequirements.of(name).note.takeIf { it.isNotBlank() }
        return buildString {
            append("needs ")
            append(missing.joinToString(" or ") { it.englishLabel() })
            append("; NOT READY. ")
            if (note != null) append(note) else append("运行 tool_status 查看开通路径。")
            append(" 开通后再次检索。")
        }
    }

    private fun matchesRequestedAction(def: ToolRegistry.ToolDef, query: String, userText: String): Boolean {
        if (def.riskLevel == ToolRiskLevel.SAFE) return true
        val text = "$query $userText".lowercase()
        if (MemoryActions.readOnly(text) || listOf("只读", "不要发送", "只查看", "read only", "read-only").any { it in text }) {
            return false
        }
        return def.name == query || preferredCatalogTool(query.lowercase()) == def.name
    }

    private fun noMatchHint(query: String, criteria: ToolSchemaRules.Criteria?): String = buildString {
        append("No tools matched \"")
        append(query)
        append("\". Try different or broader keywords.")
        if (criteria != null && criteria.mcpServerIds.isNotEmpty()) {
            append(" If you expected an MCP tool, check that its server is connected in Assistant settings → Tools.")
        }
    }

    /**
     * 执行:空 query = 能力总览(只读,不装载);有关键词 = 检索并装载(命中后下一轮起可用)。
     *
     * v2.6.1: 检索目录收窄到“当前助手工具配置内”的工具。此前搜全量注册表，
     * 命中一个白名单外的工具后会承诺"available from your next call"，但它在
     * resolveToolsAndModel 的白名单过滤阶段就被裁掉，下一轮只会得到
     * `tool 'X' is not exposed in this turn` —— 空头支票。现在只装载真正能进 schema 的工具，
     * 命中不了的工具如实告知原因。
     */
    suspend fun execute(args: Map<String, String>, toolRegistry: ToolRegistry, executionContext: ToolExecutionContext): String {
        val query = args["query"]?.trim().orEmpty()
        val catalog = toolRegistry.toolCatalog(executionContext)
            ?: return "当前任务没有可用的工具目录。请从原任务重新打开。"
        val uiContext = executionContext.appUiVisibility
        val canDiscoverAppUi = uiContext != null && !executionContext.isSubagentContext && uiContext.current()
        val searchable = catalog.definitions.filter { it.name != AppUiVisibilityTool.NAME || canDiscoverAppUi }
        val status = toolRegistry.permissionStatusProvider?.invoke()
        if (query.isEmpty()) {
            return catalog.stages(searchable.mapTo(mutableSetOf()) { it.name }) +
                "\n下列清单不重复列出 find_tools。就绪和受阻数量见 tool_status。\n" + fullList(searchable, status = status)
        }
        val matches = search(query, searchable)
        if (matches.isEmpty()) {
            val criteria = catalog.criteria
            if (criteria != null && ToolConfigStore.UNREADABLE in criteria.deniedToolNames) {
                return "Tool policies could not be read. Open Settings → Tools to check the tool policy."
            }
            val denied = catalog.registered.values.filter { it.name in criteria?.deniedToolNames.orEmpty() }
            search(query, denied).firstOrNull()?.let { return unavailableToolHint(it, criteria) }
            if (!executionContext.isSubagentContext &&
                search(query, catalog.registered.values.filter { it.hiddenFromSchema }).isNotEmpty()
            ) {
                return "A matching compatibility tool is unavailable. Try another tool."
            }
            if (query.startsWith("mcp_") && catalog.criteria?.mcpServerIds?.isNotEmpty() == true) {
                return "当前目录中没有这项连接工具。请在连接器设置查看连接状态，再检查助手的工具选项和工具批准。"
            }
            return noMatchHint(query, catalog.criteria)
        }
        val screenEnabled = toolRegistry.isScreenAutomationEnabled()
        val directoryRestricted = toolRegistry.hasDirectoryBinding(executionContext.sessionId)
        val matchedNames = matches.mapTo(mutableSetOf()) { it.name }
        val checks = toolRegistry.checkCatalog(catalog, matchedNames, directoryRestricted, executionContext)
        val permissions = toolRegistry.catalogPermissions?.invoke().orEmpty() + toolRegistry.postChannel()
        val granted = permissions.filterValues { it }.keys + status?.toRequirementChannels().orEmpty()
        val evaluated = matches.map { def ->
            val missing = missingRequirementChannels(def.name, granted, permissions.keys)
            val reason = checks.blocked[def.name] ?: authorizationBlock(def.name, status, screenEnabled)
                ?: missing.takeIf { it.isNotEmpty() }?.joinToString { "NOT READY: ${it.englishLabel()}" }
            def to reason
        }
        val ready = evaluated.filter { it.second == null }.map { it.first }
        val blocked = evaluated.filter { it.second != null }
        val loaded = catalog.loadMatches(ready)
        val verifiedSkills = if (toolRegistry.catalogChecks == null) emptySet() else catalog.skills.keys
        val preferred = ready.firstOrNull { def ->
            def.name in loaded && ToolRequirements.isUsable(def.name, granted) &&
                !checks.needsCheck(def, verifiedSkills, executionContext.executionTarget) &&
                matchesRequestedAction(def, query, executionContext.memoryUserText.orEmpty())
        }
        return buildString {
            if (ready.isNotEmpty()) {
                appendLine("Matched ${ready.size} tool(s) in this directory:")
                if (preferred != null) appendLine("首选 ${preferred.name}，用途匹配且已检查的依赖满足。仍需按当前授权执行。")
                ready.forEach { def ->
                    val snippet = def.description.replace('\n', ' ').take(DESCRIPTION_SNIPPET)
                    val availability = if (def.name in loaded) "已加载，执行时按当前授权判定" else "未加载，请重新查找"
                    val note = checks.runtimeHint(def.name) ?: when {
                        def.name == "notify" -> "按优先级复核发布渠道。"
                        def.mcpOrigin != null -> "连接与目标授权待复核。"
                        !ToolRequirements.isUsable(def.name, granted) -> "通道未查。"
                        def.category == "skill" -> "已选择技能，执行时复核版本与授权。"
                        else -> ""
                    }
                    appendLine("- ${def.name}${permissionHint(def.name, status)} [$availability] $note: $snippet")
                }
            }
            if (blocked.isNotEmpty()) {
                if (ready.isNotEmpty()) appendLine()
                appendLine("${blocked.size} matching tool(s) need authorization before use; not loaded:")
                blocked.forEach { (def, reason) ->
                    appendLine("! ${def.name}: ${reason.orEmpty()}")
                }
            }
        }.trimEnd()
    }
}

internal fun unavailableToolHint(tool: ToolRegistry.ToolDef, criteria: ToolSchemaRules.Criteria?): String {
    val name = tool.name
    if (tool.hiddenFromSchema) return "A matching compatibility tool is unavailable. Try another tool."
    if (criteria == null) {
        return if (name == AppUiVisibilityTool.NAME) {
            "A matching interface setting tool is only available in foreground chat."
        } else {
            "A matching tool is unavailable in this context."
        }
    }
    return when {
        ToolConfigStore.UNREADABLE in criteria.deniedToolNames ->
            "Tool policies could not be read. Open Settings → Tools to check the tool policy."
        name in criteria.deniedToolNames ->
            "A matching tool is disabled in tool approval settings. Re-enable it in Settings → Tools."
        name == AppUiVisibilityTool.NAME && !criteria.allowsAppUiVisibility ->
            "A matching interface setting tool is only available in foreground chat."
        !ToolSchemaRules.localSelected(name, criteria.copy(configuredToolIds = emptySet())) ->
            "A matching tool needs its MCP server connected to this assistant. " +
            "Connect or reconnect it in Assistant settings → Tools."
        else ->
            "A matching tool is not enabled for the current assistant. " +
            "Enable it in Assistant settings → Tools."
    }
}
