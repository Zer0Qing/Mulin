package io.zer0.muse.tools

import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.assistant.AssistantRepository
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * 助手自管理工具集 —— 让助手能创建/修改/删除助手。
 *
 * ## 限权设计（这是全工具面里最敏感的）
 *
 * AI 改助手的配置可能形成越权闭环（例如把自己绑到更多工具上）。
 * 因此本工具集**只开放安全子集**：
 *
 *  | 操作 | 允许修改的字段 | 禁止修改的字段 |
 *  |---|---|---|
 *  | 创建 | name, systemPrompt | toolIdsJson, skillIdsJson, mcpServerIdsJson, modelId, providerId, reasoningLevel 等一切授权/模型字段 |
 *  | 更新 | systemPrompt（人设文案，需用户确认） | toolIdsJson, skillIdsJson, mcpServerIdsJson, modelId, providerId, reasoningLevel |
 *  | 删除 | 无（模型不可删除助手，需用户在助手设置页操作） | 默认助手不可删；不可删自己当前所属助手 |
 *
 * 不允许改绑定（工具/技能/MCP）——那是用户在助手设置页的显式配置，
 * AI 修改会导致越权（给自己挂更多工具）。模型/供应商同理（改了可能产生费用）。
 * 模型传入授权字段时直接拒绝，不静默忽略；创建只写白名单字段，不继承调用方助手
 * 的工具/技能/MCP 授权。新建助手写入显式最小权限（工具仅 find_tools，技能仅一个
 * `unresolved:` 占位，被 ToolSchemaRules 禁用），避免空数组「表示全部」的旧语义把
 * 全部内置工具和技能授予新助手；用户可在助手设置页的「工具与权限」「技能」页恢复。
 * 删除助手属于权限边界变更，工具侧没有可信的用户确认通道，一律拒绝并指引用户到
 * 助手列表长按（或「更多操作」）→「删除」→ 确认对话框操作。
 *
 * 命名统一 `assistant_manage_`。
 */
class AssistantManageTools(
    private val assistantRepository: AssistantRepository,
) {
    companion object {
        private const val TAG = "AssistantManageTools"
        private const val DEFAULT_ASSISTANT_ID = "default"
        internal const val NAME_UPDATE_PERSONA = "assistant_manage_update_persona"
        private const val PERSONA_FIELD = "system_prompt_hash"
        private const val REDACTED_PERSONA = "[人设正文已脱敏]"

        private fun personaScope(assistantId: String): String = "assistant:$assistantId"

        private fun isRedactedPersonaPlaceholder(prompt: String): Boolean =
            prompt == REDACTED_PERSONA || prompt.startsWith("$REDACTED_PERSONA（")

        private const val CONFIRMATION_REQUIRED = "请重新确认这项人设变更。"

        /** 模型不得通过助手管理工具写入的授权/模型字段（参数名或实体字段名均拦）。 */
        internal val AUTHORIZATION_ARG_KEYS = setOf(
            "toolIdsJson", "tool_ids", "toolIds",
            "skillIdsJson", "skill_ids", "skillIds",
            "mcpServerIdsJson", "mcp_server_ids", "mcpServerIds",
            "modelId", "model_id", "providerId", "provider_id",
            "reasoningLevel", "reasoning_level", "temperature", "topP", "maxTokens",
            "toolModelId", "tool_model_id", "knowledgeBaseIdsJson", "knowledgeBaseIds",
            "customHeadersJson", "customBodiesJson", "enabled",
        )
        internal const val AUTHORIZATION_FIELDS_REJECTED = "助手管理工具不能修改工具、技能、MCP 或模型授权字段，请在助手设置页由用户配置。"
        internal const val DELETE_REQUIRES_USER =
            "助手管理工具不能删除助手。请用户在「助手」列表中长按该助手（或点「更多操作」），选择「删除」，并在删除确认对话框中确认。"

        /** 工具侧新建助手的最小工具授权：仅保留工具目录检索入口。 */
        internal val MINIMAL_TOOL_IDS = listOf(FindToolsTool.TOOL_NAME)

        /** 工具侧新建助手的最小技能授权：唯一一项是会被 ToolSchemaRules 禁用的占位，等价于不授予任何技能。 */
        internal val MINIMAL_SKILL_IDS = listOf(ToolSchemaRules.UNRESOLVED_SKILL_PREFIX + "assistant-manage-none")

        private val CREATE_ALLOWED_KEYS = setOf("name", "system_prompt", "assistant_id")

        internal fun redactedApprovalArguments(args: Map<String, Any?>): Map<String, Any?> = buildMap {
            (args["assistant_id"] as? String)?.let { put("assistant_id", it) }
            val length = (args["system_prompt"] as? String)?.length
            put("system_prompt", length?.let { "$REDACTED_PERSONA（$it 字）" } ?: REDACTED_PERSONA)
        }

        internal fun redactedPersonaArgumentsForStorage(arguments: String): String {
            val obj = runCatching { Json.parseToJsonElement(arguments) as? JsonObject }.getOrNull()
            val redacted = redactedApprovalArguments(
                mapOf(
                    "assistant_id" to (obj?.get("assistant_id") as? JsonPrimitive)?.content,
                    "system_prompt" to (obj?.get("system_prompt") as? JsonPrimitive)?.content,
                ),
            )
            return buildJsonObject {
                redacted.forEach { (key, value) -> put(key, value.toString()) }
            }.toString()
        }

        internal suspend fun preparePersonaUpdateApproval(
            assistantRepository: AssistantRepository,
            args: Map<String, String>,
            toolCallId: String?,
            execution: ToolExecutionContext?,
        ): SettingsProposalOutcome {
            val problem = personaArgumentProblem(args)
            if (problem != null) return SettingsProposalOutcome.Denied(problem)
            val id = args.getValue("assistant_id").trim()
            val prompt = args.getValue("system_prompt").trim()
            val generation = ProcessWriteGate.generation
            val snapshot = assistantRepository.personaSnapshot(id)
                ?: return SettingsProposalOutcome.Denied("找不到要修改的助手。")
            val assistant = snapshot.assistant
            if (assistant.systemPrompt == prompt) return SettingsProposalOutcome.NoChange
            val beforeHash = io.zer0.common.Hashing.sha256Hex(assistant.systemPrompt)
            val afterHash = io.zer0.common.Hashing.sha256Hex(prompt)
            val beforeLabel = "已配置（${assistant.systemPrompt.length} 字）"
            val afterLabel = "更新后（${prompt.length} 字，正文已脱敏）"
            val targetName = assistant.name.ifBlank { id }
            val proposal = SettingsChangeProposal(
                toolName = NAME_UPDATE_PERSONA,
                subject = targetName,
                scope = personaScope(id),
                changes = listOf(
                    SettingChange(
                        field = PERSONA_FIELD,
                        label = "人设文案",
                        before = beforeHash,
                        after = afterHash,
                        beforeDisplay = beforeLabel,
                        afterDisplay = afterLabel,
                    ),
                ),
                requested = mapOf(
                    "assistant_id" to id,
                    PERSONA_FIELD to afterHash,
                ),
            )
            val version = SettingsResourceVersion.Persona(
                assistant.createdAt, assistant.updatedAt, assistant.name, snapshot.roleRevision,
            )
            val approval = settingsChangeProposalLedger.put(toolCallId, execution, proposal, version, generation)
                ?: return SettingsProposalOutcome.Denied(CONFIRMATION_REQUIRED)
            val summary = "修改助手「$targetName」（$id）的人设文案：$beforeLabel → $afterLabel"
            return SettingsProposalOutcome.Proposal(proposal, summary, approval)
        }

        private fun personaArgumentProblem(args: Map<String, String>): String? {
            if (args["assistant_id"].isNullOrBlank()) return "请选择要修改的助手。"
            val prompt = args["system_prompt"]?.trim()
            if (prompt.isNullOrEmpty() || isRedactedPersonaPlaceholder(prompt)) return "请提供完整的人设文案。"
            if (args.keys != setOf("assistant_id", "system_prompt")) return "此操作只支持修改人设文案。"
            return null
        }
    }

    fun register(registry: ToolRegistry) {
        registerList(registry)
        registerCreate(registry)
        registerUpdatePersona(registry)
        registerDelete(registry)
    }

    private fun registerList(registry: ToolRegistry) {
        registry.register(
            ToolRegistry.ToolDef(
                name = "assistant_manage_list",
                description = "列出全部助手（id、名称、描述）。用于修改/删除前确认助手 id。",
                parameters = emptyMap(),
                required = emptySet(),
                riskLevel = ToolRiskLevel.SAFE,
            ),
        ) { _ ->
            runBlocking {
                val all = assistantRepository.getAll()
                if (all.isEmpty()) {
                    "没有助手。"
                } else {
                    all.joinToString("\n") { a ->
                        val isDefault = if (a.id == DEFAULT_ASSISTANT_ID) " (默认)" else ""
                        "${a.id} | ${a.name}$isDefault"
                    }
                }
            }
        }
    }

    private fun registerCreate(registry: ToolRegistry) {
        registry.register(
            ToolRegistry.ToolDef(
                name = "assistant_manage_create",
                description = "创建一个新助手（只设置名称和人设文案；新助手只开放工具检索，工具/技能/模型/绑定由用户在设置页配置）。" +
                    "id 可省略（自动生成）。",
                parameters = mapOf(
                    "name" to "助手名称",
                    "system_prompt" to "人设文案（系统提示词）",
                    "assistant_id" to "助手 id（省略时自动生成）",
                ),
                required = setOf("name"),
                riskLevel = ToolRiskLevel.HIGH,
            ),
        ) { args ->
            if (args.keys.any { it in AUTHORIZATION_ARG_KEYS }) {
                Logger.w(TAG, "拒绝创建助手：参数包含授权字段")
                errorJson(AUTHORIZATION_FIELDS_REJECTED)
            } else if (!CREATE_ALLOWED_KEYS.containsAll(args.keys)) {
                errorJson("创建助手只支持 name、system_prompt、assistant_id 参数")
            } else {
                val name = args["name"]?.trim().orEmpty()
                if (name.isBlank()) {
                    errorJson("参数 name 缺失或为空")
                } else {
                    runBlocking {
                        val id = args["assistant_id"]?.trim().takeUnless { it.isNullOrBlank() }
                            ?: "assistant-${System.currentTimeMillis()}"
                        // 只写白名单字段与显式最小授权：不继承调用方授权，也不使用空数组「表示全部」的旧语义。
                        val entity = io.zer0.muse.data.assistant.AssistantEntity(
                            id = id,
                            name = name,
                            systemPrompt = args["system_prompt"]?.trim().orEmpty(),
                            toolIdsJson = assistantRepository.serializeStringList(MINIMAL_TOOL_IDS),
                            skillIdsJson = assistantRepository.serializeStringList(MINIMAL_SKILL_IDS),
                        )
                        // 原子 insertIgnore：并发创建同一 id 时只有一方成功，不会覆盖已有助手。
                        if (!assistantRepository.importIfAbsent(entity)) {
                            val existing = assistantRepository.getById(id)
                            errorJson(
                                if (existing != null) "助手 id=$id 已存在（名称：${existing.name}）"
                                else "助手 id=$id 已存在，未写入。",
                            )
                        } else {
                            Logger.i(TAG, "工具创建助手: $id ($name)")
                            okJson("已创建助手「$name」（id=$id）。新助手只开放工具检索，工具/技能/模型/绑定请到助手设置页配置。")
                        }
                    }
                }
            }
        }
    }

    private fun registerUpdatePersona(registry: ToolRegistry) {
        registry.registerOutcomeWithContext(
            ToolRegistry.ToolDef(
                name = NAME_UPDATE_PERSONA,
                description = "修改一个助手的人设文案（系统提示词）。只允许改人设，" +
                    "不允许改工具绑定/模型/供应商——那些由用户在设置页管理。",
                parameters = mapOf(
                    "assistant_id" to "助手 id",
                    "system_prompt" to "新人设文案",
                ),
                required = setOf("assistant_id", "system_prompt"),
                riskLevel = ToolRiskLevel.HIGH,
            ),
        ) { args, execution ->
            if (execution == null) {
                ToolOutcome.error(errorJson(CONFIRMATION_REQUIRED))
            } else {
                updatePersona(args, execution)
            }
        }
    }

    private suspend fun updatePersona(args: Map<String, String>, execution: ToolExecutionContext): ToolOutcome {
        val claim = settingsChangeProposalLedger.take(NAME_UPDATE_PERSONA, execution)
        personaArgumentProblem(args)?.let { return personaChangeError(it) }
        if (execution.mayExecute?.invoke() == false) return personaChangeError(CONFIRMATION_REQUIRED)
        val id = args.getValue("assistant_id").trim()
        val prompt = args.getValue("system_prompt").trim()
        val snapshot = assistantRepository.personaSnapshot(id)
            ?: return personaChangeError("找不到要修改的助手。请重新确认。")
        val assistant = snapshot.assistant
        if (assistant.systemPrompt == prompt) {
            return personaChangeSuccess("助手「${assistant.name}」（$id）人设未变化，无需写入。")
        }
        if (claim == null) return personaChangeError(CONFIRMATION_REQUIRED)
        val targetHash = io.zer0.common.Hashing.sha256Hex(prompt)
        if (claim.proposal.scope != personaScope(id) ||
            claim.proposal.requested != mapOf("assistant_id" to id, PERSONA_FIELD to targetHash)
        ) {
            return personaChangeError("人设变更与确认内容不一致，请重新确认。")
        }
        val version = SettingsResourceVersion.Persona(
            assistant.createdAt, assistant.updatedAt, assistant.name, snapshot.roleRevision,
        )
        val currentHash = io.zer0.common.Hashing.sha256Hex(assistant.systemPrompt)
        if (claim.version != version ||
            claim.proposal.recheck(mapOf(PERSONA_FIELD to currentHash)) != SettingsChangeCheck.Apply
        ) {
            return personaChangeError("助手资料已变化，请重新确认人设变更。")
        }
        val written = assistantRepository.updatePersonaIfCurrent(snapshot, prompt) {
            execution.mayExecute?.invoke() != false && claim.isCurrent()
        }
        if (!written) return personaChangeError("助手资料或权限已变化，请重新确认人设变更。")
        Logger.i(TAG, "工具改助手人设: $id, ${assistant.systemPrompt.length} -> ${prompt.length} chars")
        return personaChangeSuccess(
            "已修改助手「${assistant.name}」（$id）的人设文案（字数 ${assistant.systemPrompt.length} → ${prompt.length}，正文已隐藏）。",
        )
    }

    private fun personaChangeSuccess(message: String): ToolOutcome = ToolOutcome.ok(okJson(message))

    private fun personaChangeError(message: String): ToolOutcome = ToolOutcome.error(errorJson(message))

    /** 生成脱敏的人设修改审批提案，避免在审批摘要中暴露完整人设正文。 */
    internal suspend fun preparePersonaUpdateApproval(
        args: Map<String, String>,
        toolCallId: String?,
        execution: ToolExecutionContext?,
    ): SettingsProposalOutcome = preparePersonaUpdateApproval(assistantRepository, args, toolCallId, execution)

    private fun registerDelete(registry: ToolRegistry) {
        registry.registerOutcomeWithContext(
            ToolRegistry.ToolDef(
                name = "assistant_manage_delete",
                description = "模型不能删除助手，调用会被拒绝。" +
                    "需要删除时请引导用户：在「助手」列表中长按该助手（或点「更多操作」），选择「删除」，并在删除确认对话框确认。",
                parameters = mapOf(
                    "assistant_id" to "助手 id",
                ),
                required = setOf("assistant_id"),
                riskLevel = ToolRiskLevel.HIGH,
            ),
        ) { args, execution ->
            val id = args["assistant_id"]?.trim().orEmpty()
            Logger.w(
                TAG,
                "拒绝模型删除助手: id=${id.ifBlank { "-" }}, assistant=${execution?.assistantId ?: "-"}, session=${execution?.sessionId ?: "-"}",
            )
            ToolOutcome.error(errorJson(DELETE_REQUIRES_USER))
        }
    }

    private fun okJson(message: String): String = buildJsonObject {
        put("ok", JsonPrimitive(true))
        put("message", JsonPrimitive(message))
    }.toString()

    private fun errorJson(message: String): String = buildJsonObject {
        put("ok", JsonPrimitive(false))
        put("error", JsonPrimitive(message))
    }.toString()
}

/** 注册器：走 Koin 注入，由 ToolRegistrarBootstrapper 统一引导。 */
class AssistantManageToolsRegistrar(
    private val toolRegistry: ToolRegistry,
    private val tools: AssistantManageTools,
) {
    init {
        tools.register(toolRegistry)
    }
}
