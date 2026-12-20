package io.zer0.muse.tools

import io.zer0.ai.core.ToolDefinition
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.skill.SkillEntity
import io.zer0.muse.mcp.McpToolName
import kotlinx.serialization.json.Json

/**
 * 「模型本轮真正能调用的工具」的唯一筛选口径。
 *
 * 同一套规则散落在三处时会出现三种数量：function schema 下发
 * （[io.zer0.muse.ui.chat.ChatStreamCoordinator]）、提示词工具索引
 * （[io.zer0.muse.transformer.SystemPromptAssembler]）、find_tools 检索目录
 * （[FindToolsTool]）。提示词与检索目录若各写一套，报出的数量就一定高于真实可调用数量，
 * 模型据此形成错误的能力认知。规则只在这里写一次，三处都调它。
 */
object ToolSchemaRules {
    internal const val UNRESOLVED_SKILL_PREFIX = "unresolved:"

    /** 筛选条件：来自当前助手的工具/技能/MCP 绑定与用户的工具审批策略。 */
    data class Criteria(
        val configuredToolIds: Set<String> = emptySet(),
        val mcpServerIds: Set<String> = emptySet(),
        val configuredSkillIds: Set<String> = emptySet(),
        val deniedToolNames: Set<String> = emptySet(),
        val allowsAppUiVisibility: Boolean = false,
        val assistantId: String? = null,
        val assistantCreatedAt: Long? = null,
        /**
         * 会话级技能收窄结果：null/空集 = 继承助手绑定；非空 = 与 [configuredSkillIds] 求交后的允许集合。
         */
        val sessionSkillIds: Set<String>? = null,
        /** 会话覆盖损坏或交集为空时显式禁用全部技能（不依赖占位 id）。 */
        val skillsDisabledBySession: Boolean = false,
    )

    /**
     * 本地工具是否进入本轮 schema。
     *
     * - 空 [Criteria.configuredToolIds] 保留旧语义（全部内置工具可用）；
     * - find_tools 是分层收窄的补全通道，任何白名单下都保持可用；
     * - 用户显式禁用的工具（ALWAYS_DENY）在暴露层就拦下，不留到执行层再拒绝 ——
     *   否则模型每轮看到工具、调用、被拒，下一轮又调；
     * - 未绑定任何 MCP 服务时，`mcp_<server>__<tool>` 一律不下发。
     */
    fun localSelected(name: String, criteria: Criteria): Boolean {
        if (name == "list_stickers" || name == "send_sticker" || name == "assistant_manage_delete") return false
        if (name == "mcp_login" && criteria.mcpServerIds.none { it.isNotBlank() }) return false
        if (criteria.unreadable || name in criteria.deniedToolNames) return false
        if (name == AppUiVisibilityTool.NAME) return criteria.allowsAppUiVisibility
        val selectedByTool =
            criteria.configuredToolIds.isEmpty() || name in criteria.configuredToolIds ||
                name == FindToolsTool.TOOL_NAME
        val isMcpTool = name.startsWith("mcp_") && name.contains("__")
        val selectedByMcp = !isMcpTool || criteria.mcpServerIds.any { McpToolName.belongsTo(name, it) }
        return selectedByTool && selectedByMcp
    }

    /**
     * 技能是否进入本轮 schema。
     *
     * 与本地工具同名的技能必须剔除：去重后定义保留本地版，若技能还留在路由里，就会
     * 「模型看到本地定义、实际执行技能实现」（参数集不一致、行为语义不一致）。
     * `channel_*` 群聊三件套只在群聊上下文由 ChannelToolFactory 注入，主会话必须剔除，
     * 否则可用技能版以任意 agent 身份向任意群聊发言，绕过身份绑定防护。
     */
    fun skillSelected(id: String, localToolNames: Set<String>, criteria: Criteria): Boolean {
        if (criteria.unreadable) return false
        if (id.startsWith(UNRESOLVED_SKILL_PREFIX) || id in localToolNames || id.startsWith("channel_") || id in criteria.deniedToolNames) return false
        if (id == "mcp_login" || id in MemoryActions.all || id == "list_stickers" || id == "send_sticker") return false
        return sessionSkillSelected(id, criteria) &&
            (criteria.configuredSkillIds.isEmpty() || id in criteria.configuredSkillIds)
    }

    /** 会话级技能收窄：未登记/继承时不限制；显式禁用或不在交集内一律不可选。 */
    fun sessionSkillSelected(id: String, criteria: Criteria): Boolean {
        if (criteria.skillsDisabledBySession) return false
        val session = criteria.sessionSkillIds
        return session.isNullOrEmpty() || id in session
    }

    /**
     * 应用会话级技能覆盖：只收窄、不扩大。
     *
     * - null/空白或合法 `[]`：继承助手筛选；
     * - 非空数组：与助手已选技能取交集（助手未限制时直接使用会话集合）；
     * - 损坏 JSON 或交集为空：显式禁用全部技能，不使用占位 id。
     */
    fun applySessionSkillOverride(criteria: Criteria, sessionSkillIdsJson: String?): Criteria {
        if (sessionSkillIdsJson.isNullOrBlank()) return criteria
        val parsed = runCatching { idListJson.decodeFromString<List<String>>(sessionSkillIdsJson) }.getOrNull()
            ?: return criteria.copy(sessionSkillIds = emptySet(), skillsDisabledBySession = true)
        val sessionSkills = parsed.toSet()
        if (sessionSkills.isEmpty()) return criteria
        val assistantSkills = criteria.configuredSkillIds
        val narrowed = if (assistantSkills.isEmpty()) sessionSkills else assistantSkills intersect sessionSkills
        return criteria.copy(sessionSkillIds = narrowed, skillsDisabledBySession = narrowed.isEmpty())
    }

    /** 把已登记的会话技能收窄（来自 [ToolRegistry.visibilityCriteria]）复用到另一份 criteria 上。 */
    fun applySavedSessionSkills(criteria: Criteria, saved: Criteria?): Criteria {
        if (saved == null) return criteria
        if (saved.skillsDisabledBySession) return criteria.copy(sessionSkillIds = emptySet(), skillsDisabledBySession = true)
        val session = saved.sessionSkillIds
        return if (session.isNullOrEmpty()) criteria else criteria.copy(sessionSkillIds = session, skillsDisabledBySession = false)
    }

    // Preserve corruption even when a caller replaces the per-tool denial set for a new round.
    private val Criteria.unreadable: Boolean
        get() = ToolConfigStore.UNREADABLE in deniedToolNames || ToolConfigStore.UNREADABLE in configuredToolIds

    /** 解析 JSON 字符串数组；异常或空串返回空列表。 */
    fun parseIdList(json: String?): List<String> {
        if (json.isNullOrBlank()) return emptyList()
        return runCatching { idListJson.decodeFromString<List<String>>(json) }.getOrDefault(emptyList())
    }

    /** 根据助手扩展配置与全局禁用表生成统一的工具筛选条件。 */
    fun criteriaFor(assistant: AssistantEntity?, deniedToolNames: Set<String> = emptySet()): Criteria {
        val selection = io.zer0.muse.data.assistant.DefaultAssistantTools.parseSelection(assistant?.toolIdsJson)
        return Criteria(
            configuredToolIds = selection?.toSet() ?: setOf(ToolConfigStore.UNREADABLE),
            mcpServerIds = assistant?.let { parseIdList(it.mcpServerIdsJson).toSet() }.orEmpty(),
            configuredSkillIds = assistant?.let { parseIdList(it.skillIdsJson).toSet() }.orEmpty(),
            deniedToolNames = if (selection == null) deniedToolNames + ToolConfigStore.UNREADABLE else deniedToolNames,
            assistantId = assistant?.id,
            assistantCreatedAt = assistant?.createdAt,
        )
    }

    private val idListJson = Json { ignoreUnknownKeys = true }

    /** 过滤本地工具定义（下发侧与计数侧同一套规则）。 */
    fun selectLocalTools(all: List<ToolDefinition>, criteria: Criteria): List<ToolDefinition> =
        all.filter { localSelected(it.name, criteria) }

    /** 过滤技能（保序去重，再按规则筛选）。 */
    fun selectSkills(all: List<SkillEntity>, localToolNames: Set<String>, criteria: Criteria): List<SkillEntity> =
        all.distinctBy { it.id }.filter { skillSelected(it.id, localToolNames, criteria) }

    /** 本轮 schema 里真正下发的工具名：本地工具优先于同名技能。 */
    fun callableNames(localToolNames: Collection<String>, skillIds: Collection<String>): Set<String> {
        val locals = localToolNames.toSet()
        return locals + skillIds.filterNot { it in locals }
    }

    /** 会话可见目录：[visibleNames] 为 null（未登记，例如子代理等旧路径）时不作收窄。 */
    fun visibleSubset(tools: List<ToolRegistry.ToolDef>, visibleNames: Set<String>?): List<ToolRegistry.ToolDef> =
        if (visibleNames == null) tools else tools.filter { it.name in visibleNames }
}
