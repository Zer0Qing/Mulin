package io.zer0.muse.data.assistant

import android.content.Context
import android.net.Uri
import androidx.room.withTransaction
import io.zer0.ai.core.ReasoningLevel
import io.zer0.ai.core.UIMessage
import io.zer0.common.AppJson
import io.zer0.common.Hashing
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.common.resultOf
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.tools.AgentCapability
import io.zer0.muse.tools.SkillExecutor
import io.zer0.muse.tools.ToolRegistry
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import java.io.File

/**
 * Assistant 领域模型 + 仓库(Phase 8.2)。
 *
 * 把 [AssistantEntity] 的 JSON 字段(presetMessagesJson / tagsJson / toolIdsJson 等)
 * 反序列化为强类型,供 UI 和 ChatViewModel 使用。
 *
 * v1.0.51: 默认 prompt 从 assets/prompt_templates/default_persona_{locale}.prompt 加载,
 * 支持 locale 回落(zh → en → 通用),不再硬编码在常量里。
 */
class AssistantRepository(
    private val dao: AssistantDao,
    private val context: Context,
    private val settings: SettingsRepository? = null,
    /**
     * P0-10: per-assistant 事实分库提供者。删除助手时释放句柄并清理其 facts_<id>.db,
     * 避免已删助手的记忆分库与数据库连接永久残留。
     */
    private val factDbProvider: io.zer0.memory.fact.FactDbProvider? = null,
    /**
     * 助手删除时的记忆侧清理(摘要/段落/群聊记忆/产物目录/事实)。
     * null 时跳过(单测/无 DI 环境)。
     */
    private val sessionMemoryCleanup: io.zer0.muse.data.memory.SessionMemoryCleanup? = null,
    private val database: io.zer0.muse.data.session.MuseDb? = null,
) {

    val observeAll: Flow<List<AssistantEntity>> = dao.observeAll()

    internal fun observeById(id: String): Flow<AssistantEntity?> = dao.observeById(id)

    internal suspend fun updateToolIdsIfCurrent(id: String, expected: String, ids: List<String>): Boolean =
        dao.updateToolIdsIfCurrent(id, expected, serializeStringList(ids)) == 1

    internal fun extensionIds(assistant: AssistantEntity, kind: AssistantExtensionKind): List<String> = when (kind) {
        AssistantExtensionKind.QUICK_MESSAGE -> parseQuickMessageIds(assistant)
        AssistantExtensionKind.LOREBOOK -> parseLorebookIds(assistant)
        AssistantExtensionKind.MODE_INJECTION -> parseModeInjectionIds(assistant)
        AssistantExtensionKind.SKILL -> parseSkillIds(assistant)
        AssistantExtensionKind.MCP_SERVER -> parseMcpServerIds(assistant)
        AssistantExtensionKind.KNOWLEDGE_BASE -> encodeKnowledgeFolderScopes(
            parseKnowledgeFolderScopes(assistant).ifEmpty {
                parseKnowledgeBaseIds(assistant).filter(String::isNotBlank).map { it.trim() to "" }
            }.map { (kbId, path) -> kbId to io.zer0.muse.rag.KnowledgeFolderBrowser.normalize(path) },
        )
    }.distinct()

    internal suspend fun saveExtensionIds(
        assistantId: String,
        kind: AssistantExtensionKind,
        expectedFields: List<String>,
        selection: List<String>,
        restoreGeneration: Long,
    ): Boolean {
        val db = requireNotNull(database)
        if (ProcessWriteGate.restoring || ProcessWriteGate.generation != restoreGeneration) return false
        return db.withTransaction {
            if (ProcessWriteGate.restoring || ProcessWriteGate.generation != restoreGeneration) return@withTransaction false
            val current = dao.getById(assistantId) ?: return@withTransaction false
            if (kind.fields(current) != expectedFields) return@withTransaction false
            val encoded = serializeStringList(selection.distinct())
            val next = when (kind) {
                AssistantExtensionKind.QUICK_MESSAGE -> current.copy(quickMessageIdsJson = encoded)
                AssistantExtensionKind.LOREBOOK -> current.copy(lorebookIdsJson = encoded)
                AssistantExtensionKind.MODE_INJECTION -> current.copy(modeInjectionIdsJson = encoded)
                AssistantExtensionKind.SKILL -> current.copy(skillIdsJson = encoded)
                AssistantExtensionKind.MCP_SERVER -> current.copy(mcpServerIdsJson = encoded)
                AssistantExtensionKind.KNOWLEDGE_BASE -> current.copy(
                    knowledgeBaseIdsJson = serializeStringList(selection.map { it.substringBefore("::") }.distinct()),
                    knowledgeFolderScopesJson = encoded,
                )
            }
            dao.upsert(next)
            true
        }
    }

    suspend fun getAll(): List<AssistantEntity> = dao.getAll()

    suspend fun getById(id: String): AssistantEntity? = dao.getById(id)

    suspend fun upsert(assistant: AssistantEntity) {
        val db = database
        if (db == null) {
            saveWithRoleHistory(dao.getById(assistant.id), assistant)
            return
        }
        db.withTransaction { saveWithRoleHistory(dao.getById(assistant.id), assistant) }
    }

    suspend fun update(assistantId: String, transform: (AssistantEntity) -> AssistantEntity) {
        val db = database
        if (db == null) {
            dao.getById(assistantId)?.let { saveWithRoleHistory(it, transform(it)) }
            return
        }
        db.withTransaction {
            val current = dao.getById(assistantId) ?: return@withTransaction
            saveWithRoleHistory(current, transform(current))
        }
    }

    internal suspend fun cloneAssistant(
        assistantId: String,
        cloneId: String,
        cloneName: (String) -> String,
    ) {
        val db = requireNotNull(database)
        db.withTransaction {
            val source = dao.getById(assistantId) ?: return@withTransaction
            val now = System.currentTimeMillis()
            dao.upsert(source.copy(id = cloneId, name = cloneName(source.name), createdAt = now, updatedAt = now))
        }
    }

    internal suspend fun saveTextChanges(
        assistantId: String,
        changes: List<AssistantTextChange>,
        expectedGeneration: Long,
    ): Boolean {
        val db = requireNotNull(database)
        if (ProcessWriteGate.restoring || ProcessWriteGate.generation != expectedGeneration) return false
        return db.withTransaction {
            if (ProcessWriteGate.restoring || ProcessWriteGate.generation != expectedGeneration) return@withTransaction false
            val current = dao.getById(assistantId) ?: return@withTransaction false
            if (changes.any { it.field.stored(current) != it.expected }) return@withTransaction false
            var updated = current
            for ((field, _, draft) in changes) {
                val normalized = field.normalize(draft) ?: return@withTransaction false
                updated = field.withValue(updated, normalized)
            }
            if (updated != current) saveWithRoleHistory(current, updated)
            true
        }
    }

    internal suspend fun editRegexRule(
        assistantId: String,
        edit: AssistantRegexEdit,
        expectedGeneration: Long,
    ): AssistantRegexWrite {
        val db = requireNotNull(database)
        if (ProcessWriteGate.restoring || ProcessWriteGate.generation != expectedGeneration) return AssistantRegexWrite.STALE
        return db.withTransaction {
            if (ProcessWriteGate.restoring || ProcessWriteGate.generation != expectedGeneration) {
                return@withTransaction AssistantRegexWrite.STALE
            }
            val current = dao.getById(assistantId) ?: return@withTransaction AssistantRegexWrite.STALE
            val change = applyRegexRuleEdit(current.regexRulesJson, edit)
            if (change.json != current.regexRulesJson) saveWithRoleHistory(current, current.copy(regexRulesJson = change.json))
            change.outcome
        }
    }

    internal suspend fun setAvatarIfCurrent(
        assistantId: String,
        previous: String,
        replacement: String,
        expectedGeneration: Long,
    ): Boolean {
        val db = requireNotNull(database)
        if (ProcessWriteGate.restoring || ProcessWriteGate.generation != expectedGeneration) return false
        return db.withTransaction {
            if (ProcessWriteGate.restoring || ProcessWriteGate.generation != expectedGeneration) return@withTransaction false
            val assistant = dao.getById(assistantId) ?: return@withTransaction false
            if (assistant.avatarImageUrl != previous) return@withTransaction false
            if (previous != replacement) dao.upsert(assistant.copy(avatarImageUrl = replacement))
            true
        }
    }

    internal suspend fun discardUnreferencedAvatar(path: String) {
        if (ProcessWriteGate.restoring) return
        val file = AvatarStorage.managedFile(context, path) ?: return
        val equivalentPaths = listOf(file, file.canonicalFile, File(context.filesDir, "avatars/${file.name}"))
        val references = (listOf(path) + equivalentPaths.flatMap {
            listOf(it.absolutePath, "file://${it.absolutePath}", Uri.fromFile(it).toString())
        }).distinct()
        val db = requireNotNull(database)
        db.withTransaction {
            if (!ProcessWriteGate.restoring && !dao.referencesAvatar(references)) AvatarStorage.removeFile(file)
        }
    }

    internal suspend fun saveCapabilityLabels(
        assistantId: String,
        before: List<String>,
        after: List<String>,
        expectedGeneration: Long,
    ): Boolean {
        val db = requireNotNull(database)
        if (ProcessWriteGate.restoring || ProcessWriteGate.generation != expectedGeneration) return false
        return db.withTransaction {
            if (ProcessWriteGate.restoring || ProcessWriteGate.generation != expectedGeneration) return@withTransaction false
            val current = dao.getById(assistantId) ?: return@withTransaction false
            val stored = AgentCapability.editableLabels(current.capabilitiesJson) ?: return@withTransaction false
            val merged = AgentCapability.mergeEdits(stored, before, after)
            if (merged != stored) saveWithRoleHistory(current, current.copy(capabilitiesJson = AgentCapability.toJson(merged)))
            true
        }
    }

    fun observeRoleRevisions(assistantId: String): Flow<List<AssistantRoleRevision>> =
        database?.assistantRoleRevisionDao()?.observe(assistantId) ?: flowOf(emptyList())

    suspend fun restoreRoleRevision(
        assistantId: String,
        revisionId: Long,
        expected: AssistantRoleProfile,
        expectedGeneration: Long,
    ): Boolean {
        val db = database ?: return false
        if (ProcessWriteGate.restoring || ProcessWriteGate.generation != expectedGeneration) return false
        return db.withTransaction {
            if (ProcessWriteGate.restoring || ProcessWriteGate.generation != expectedGeneration) {
                return@withTransaction false
            }
            val current = dao.getById(assistantId) ?: return@withTransaction false
            if (current.roleProfile() != expected) return@withTransaction false
            val revision = db.assistantRoleRevisionDao().get(assistantId, revisionId) ?: return@withTransaction false
            val profile = AppJson.decodeFromString<AssistantRoleProfile>(revision.profileJson)
            saveWithRoleHistory(current, profile.applyTo(current).copy(updatedAt = System.currentTimeMillis()))
            true
        }
    }

    private suspend fun saveWithRoleHistory(previous: AssistantEntity?, assistant: AssistantEntity) {
        val revisions = database?.assistantRoleRevisionDao()
        val previousProfile = previous?.roleProfile()
        if (revisions != null && previousProfile != null && previousProfile != assistant.roleProfile()) {
            revisions.insert(
                AssistantRoleRevision(
                    assistantId = assistant.id,
                    replacedAt = System.currentTimeMillis(),
                    profileJson = AppJson.encodeToString(AssistantRoleProfile.serializer(), previousProfile),
                ),
            )
            revisions.trim(assistant.id, 20)
        }
        if (previous != null && (previous.memoryEnabled != assistant.memoryEnabled || previous.useGlobalMemory != assistant.useGlobalMemory)) {
            io.zer0.memory.runtime.ConversationMemoryAuthorization.changeAssistant(assistant.id) {
                dao.upsert(assistant.copy(memoryPolicyChangedAt = System.currentTimeMillis()))
            }
        } else {
            dao.upsert(assistant.copy(memoryPolicyChangedAt = previous?.memoryPolicyChangedAt ?: assistant.memoryPolicyChangedAt))
        }
        if (assistant.id == "default" && previous != null && previous.name != assistant.name) {
            namePreferences.edit().putLong(KEY_DEFAULT_NAME_EDITED_AT_CREATION, assistant.createdAt).apply()
        }
    }

    /**
     * 删除 Provider 后清理 Assistant 的显式 provider/model 绑定，避免请求继续引用已删除配置。
     */
    suspend fun removeProviderBinding(providerId: String) {
        require(providerId.isNotBlank()) { "providerId must not be blank" }
        val assistants = getAll()
        clearProviderBindings(assistants, providerId)
            .zip(assistants)
            .filter { (updated, original) -> updated != original }
            .forEach { (updated, _) -> upsert(updated) }
    }

    suspend fun updateMcpServerIds(id: String, idsJson: String) = dao.updateMcpServerIds(id, idsJson)

    internal suspend fun updateMcpTrialAccess(
        assistant: AssistantEntity,
        serverIds: Set<String>,
        toolIds: Set<String>,
    ): Boolean = dao.updateMcpTrialAccess(
        id = assistant.id,
        expectedServerIds = assistant.mcpServerIdsJson,
        expectedToolIds = assistant.toolIdsJson,
        serverIds = serializeStringList(serverIds.toList()),
        toolIds = serializeStringList(toolIds.toList()),
    ) == 1

    /** 删除已不存在的 MCP server 绑定，避免 orphan id 和 id 复用后的意外复活。 */
    suspend fun removeMcpServerBinding(serverId: String) {
        getAll().forEach { assistant ->
            val ids = parseMcpServerIds(assistant)
            if (serverId in ids) {
                updateMcpServerIds(assistant.id, serializeStringList(ids - serverId))
            }
        }
    }

    /** 清理助手上指向当前配置不存在的 MCP server id。 */
    suspend fun removeOrphanMcpServerBindings(validServerIds: Set<String>) {
        getAll().forEach { assistant ->
            val ids = parseMcpServerIds(assistant)
            val filtered = ids.filter { it in validServerIds }
            if (filtered.size != ids.size) {
                upsert(assistant.copy(mcpServerIdsJson = serializeStringList(filtered)))
            }
        }
    }

    suspend fun delete(id: String) = io.zer0.memory.runtime.ConversationMemoryAuthorization.changeAssistant(id) {
        val db = database
        if (db == null) {
            dao.deleteById(id)
        } else {
            db.withTransaction {
                io.zer0.muse.data.agentbot.AgentBotDataCleanup(db)
                    .deleteAssistantRowsInCurrentTransaction(id)
                dao.deleteById(id)
            }
        }
        // 记忆必须先清、分库文件后删:清理器要读 `facts.db` 主库与 `facts_<id>.db` 本身,
        // 文件一旦先删,任何读取都会把空库重新建出来。
        sessionMemoryCleanup?.let { cleanup ->
            resultOf { cleanup.cleanAssistant(id) }
                .onError { msg, t -> Logger.w("AssistantRepo", "清理助手记忆失败: $msg", t) }
        }
        // P0-10: 删除助手时释放并清理其事实分库(默认助手不删,主助手记忆共用一个 facts.db)
        if (id.isNotBlank() && id != "default") {
            factDbProvider?.let { provider ->
                provider.release(id)
                val dbFile = context.getDatabasePath("facts_$id.db")
                listOf(dbFile, File(dbFile.path + "-wal"), File(dbFile.path + "-shm"))
                    .forEach { runCatching { it.delete() } }
            }
        }
    }

    /** U-26: 启用/停用助手(停用后不出现在候选列表)。 */
    suspend fun setEnabled(id: String, enabled: Boolean) {
        dao.setEnabled(id, enabled)
    }

    suspend fun count(): Int = dao.count()

    /** Seed an empty library and reconcile only selections that still match a shipped seed. */
    suspend fun ensureDefaultExists(preferredDefaultId: String? = null, catalogToolIds: List<String>? = null): String {
        val tools = catalogToolIds?.takeIf { it.isNotEmpty() }
        val defaultId = if (database != null) {
            database.withTransaction { prepareDefaultAssistant(preferredDefaultId, tools) }
        } else {
            prepareDefaultAssistant(preferredDefaultId, tools)
        }
        if (tools != null && defaultId.catalogCheckedAt != null) {
            namePreferences.edit().putLong(KEY_DEFAULT_CATALOG_CHECKED, defaultId.catalogCheckedAt).apply()
        }
        return defaultId.selectedId
    }

    private data class DefaultAssistantStartup(val selectedId: String, val catalogCheckedAt: Long? = null)

    private suspend fun prepareDefaultAssistant(preferredId: String?, catalogToolIds: List<String>?): DefaultAssistantStartup {
        if (!ProcessWriteGate.restoring) migrateDefaultDisplayName()
        val allSkillIds = SkillExecutor.BUILT_IN_SKILLS.map { it.id }
        if (dao.count() == 0) {
            dao.insertIgnore(
                AssistantEntity(
                    id = BUILT_IN_ASSISTANT_ID,
                    name = BUILT_IN_ASSISTANT_NAME,
                    avatarEmoji = "",
                    avatarImageUrl = "android.resource://${context.packageName}/$BUILT_IN_ASSISTANT_AVATAR_PATH",
                    systemPrompt = loadDefaultPrompt(),
                    reasoningLevel = ReasoningLevel.OFF.name,
                    skillIdsJson = serializeStringList(allSkillIds),
                    toolIdsJson = serializeStringList(catalogToolIds ?: ToolRegistry.BUILT_IN_TOOL_IDS),
                    useGlobalMemory = true,
                ),
            )
        }
        val selectedId = preferredId?.takeIf { it.isNotBlank() && dao.getById(it) != null } ?: BUILT_IN_ASSISTANT_ID
        if (selectedId == BUILT_IN_ASSISTANT_ID) migrateDefaultPromptIfNeeded()
        val builtIn = dao.getById(BUILT_IN_ASSISTANT_ID)
        if (builtIn == null || catalogToolIds == null || ProcessWriteGate.restoring ||
            namePreferences.getLong(KEY_DEFAULT_CATALOG_CHECKED, Long.MIN_VALUE) == builtIn.createdAt
        ) return DefaultAssistantStartup(selectedId)

        migrateDefaultCatalog(builtIn, catalogToolIds, allSkillIds)
        return DefaultAssistantStartup(selectedId, builtIn.createdAt)
    }

    private suspend fun migrateDefaultCatalog(
        assistant: AssistantEntity,
        toolIds: List<String>,
        skillIds: List<String>,
    ) {
        val legacyTools = Hashing.sha256Hex(parseToolIds(assistant).joinToString("\n"))
        if (legacyTools !in LEGACY_DEFAULT_TOOL_SEEDS) return
        val legacySkills = Hashing.sha256Hex(parseSkillIds(assistant).joinToString("\n"))
        val nextSkills = if (legacyTools in LEGACY_DEFAULT_TOOL_SEEDS_BEFORE_SKILL_RESOURCE &&
            legacySkills == LEGACY_DEFAULT_SKILL_SEED_BEFORE_RESOURCE
        ) serializeStringList(skillIds) else assistant.skillIdsJson
        dao.upsert(assistant.copy(toolIdsJson = serializeStringList(toolIds), skillIdsJson = nextSkills))
    }

    private val namePreferences get() = context.getSharedPreferences("muse_migration", Context.MODE_PRIVATE)

    internal suspend fun reconcileBuiltInDisplayName() {
        val db = database
        if (db == null) migrateDefaultDisplayName()
        else db.withTransaction {
            if (!ProcessWriteGate.restoring) migrateDefaultDisplayName()
        }
    }

    internal suspend fun reconcileAfterRestore(preferredDefaultId: String) {
        if (count() == 0) ensureDefaultExists(preferredDefaultId) else reconcileBuiltInDisplayName()
    }

    private suspend fun migrateDefaultDisplayName() {
        val current = dao.getById(BUILT_IN_ASSISTANT_ID) ?: return
        if (current.name !in LEGACY_DEFAULT_NAMES ||
            namePreferences.getLong(KEY_DEFAULT_NAME_EDITED_AT_CREATION, Long.MIN_VALUE) == current.createdAt
        ) return

        // Role revisions also travel with backups. A different historical name is evidence of a rename.
        val profiles = database?.assistantRoleRevisionDao()?.profilesFor(current.id).orEmpty()
        if (profiles.any { encoded ->
                resultOf { AppJson.decodeFromString<AssistantRoleProfile>(encoded).name }
                    .onError { _, error -> Logger.w("AssistantRepo", "Unable to verify the previous assistant name", error) }
                    .getOrNull() != current.name
            }
        ) return
        dao.renameUneditedDefault(current.name, current.createdAt, BUILT_IN_ASSISTANT_NAME)
    }

    /**
     * v1.0.51: 从 assets 加载默认 prompt(带 locale 回落)。
     *
     * 加载顺序:
     * 1. prompt_templates/default_persona_{locale}.prompt
     * 2. 国际回落: 非中文 locale 优先 default_persona_en.prompt;
     *    中文 locale 回落 default_persona_zh.prompt
     * 3. DEFAULT_SYSTEM_PROMPT 常量(代码内硬编码,最终保险)
     *
     * 供以下场景使用:
     * - [ensureDefaultExists] 创建 default 助手
     * - [migrateDefaultPromptIfNeeded] 老用户 prompt 迁移
     * - 外部新建助手时预填默认 prompt(AssistantScreen.createNewAssistant / ChatViewModel.createAssistant)
     */
    fun loadDefaultPrompt(): String {
        val lang = settings?.getLanguageSync()
        val locale = when (lang) {
            null, "system", "" -> java.util.Locale.getDefault().language
            else -> lang
        }
        // 1. 尝试 locale 专属模板
        if (locale.isNotBlank()) {
            readAssetText("prompt_templates/default_persona_$locale.prompt")?.let { return it }
        }
        // 2. 国际回落: 非中文 locale 优先英文版;中文 locale 用中文版
        val isChinese = locale.isBlank() || locale.startsWith("zh", ignoreCase = true)
        if (!isChinese) {
            readAssetText("prompt_templates/default_persona_en.prompt")?.let { return it }
        }
        readAssetText("prompt_templates/default_persona_zh.prompt")?.let { return it }
        // 3. 最终保险:代码内常量
        return DEFAULT_SYSTEM_PROMPT
    }

    /** 读取 assets 文本;不存在/失败返回 null。 */
    private fun readAssetText(path: String): String? = try {
        context.assets.open(path).bufferedReader().use { it.readText() }
    } catch (e: Exception) {
        null
    }

    /** 只有仍使用已知内置模板的默认助手需要更新。 */
    private suspend fun migrateDefaultPromptIfNeeded() {
        val current = dao.getById("default")?.systemPrompt ?: return
        val legacy = current == LEGACY_SYSTEM_PROMPT_V1_95 ||
            current == LEGACY_SYSTEM_PROMPT_V1_97 ||
            current == LEGACY_SYSTEM_PROMPT_WITH_STYLE ||
            loadLegacyPersonaPrompts().any { it == current }
        if (legacy) dao.replaceDefaultPrompt(current, loadDefaultPrompt())
    }

    /** v2.0.1: 读取归档的旧版人设模板(zh/en),用于默认提示词迁移比对。 */
    private fun loadLegacyPersonaPrompts(): List<String> = listOf(
        "prompt_templates/legacy/default_persona_zh_v2.prompt",
        "prompt_templates/legacy/default_persona_en_v2.prompt",
        // 交付标准版本之前的融合版（自动升级到含交付标准的版本）
        "prompt_templates/legacy/default_persona_zh_v3.prompt",
        "prompt_templates/legacy/default_persona_en_v3.prompt",
        // emoji 克制规则之前的版本（自动升级到含 emoji 规则的版本）
        "prompt_templates/legacy/default_persona_zh_v4.prompt",
        "prompt_templates/legacy/default_persona_en_v4.prompt",
        "prompt_templates/legacy/default_persona_zh_v5.prompt",
        "prompt_templates/legacy/default_persona_en_v5.prompt",
        "prompt_templates/legacy/default_persona_zh_v6.prompt",
        "prompt_templates/legacy/default_persona_en_v6.prompt",
    ).mapNotNull { name ->
        runCatching {
            context.assets.open(name).bufferedReader().use { it.readText() }
        }.getOrNull()
    }

    companion object {
        private const val KEY_DEFAULT_CATALOG_CHECKED = "default_catalog_checked_creation"
        // Fingerprint ordered snapshots to leave partial and reordered selections alone.
        private val LEGACY_DEFAULT_TOOL_SEEDS_BEFORE_SKILL_RESOURCE = setOf(
            "e5838cbe1e9d304820df3bdebf4b5ac6c40d261ced5964e684ec080004656e5d",
            "9b0f3782afc73e9a3ce6e4e29814ed872980eb40b258a2f92245313f0acdb51e",
        )
        private val LEGACY_DEFAULT_TOOL_SEEDS = LEGACY_DEFAULT_TOOL_SEEDS_BEFORE_SKILL_RESOURCE + setOf(
            "7e93f2af70bd586644b2a9de186412340264172ae6ec0389e8ae25a772948ab5",
            "8c45c19cabebdfa023fc28674c107552ecf54ee314ffca083cb5e2b763f08d2d",
        )
        private const val LEGACY_DEFAULT_SKILL_SEED_BEFORE_RESOURCE =
            "ebd0c40f9b957ac050cd57872a128244fa6a8537e1afbbf217be43d86c6ae11d"

        internal const val BUILT_IN_ASSISTANT_ID = "default"
        internal const val BUILT_IN_ASSISTANT_NAME = "小聆"
        internal const val BUILT_IN_ASSISTANT_AVATAR_PATH = "drawable/default_assistant_avatar"
        private const val KEY_DEFAULT_NAME_EDITED_AT_CREATION = "default_assistant_name_edited_creation"
        private val LEGACY_DEFAULT_NAMES = setOf(
            "默认助手", "Default Assistant", "デフォルトのアシスタント", "기본 어시스턴트",
            "Помощник по умолчанию", "Asistente predeterminado", "Assistente padrão", "Mulin",
        )

        // 模板无法读取时仍保留助手身份和关系。
        const val DEFAULT_SYSTEM_PROMPT = "你是 {{char}}，{{user_name}} 的灵感伙伴。"

        private const val LEGACY_SYSTEM_PROMPT_WITH_STYLE = """你是 {{char}}，{{user_name}} 的灵感伙伴。
闲聊自然接话，帮忙时先给结论，再给步骤。用具体例子解释复杂问题，有不确定的地方就直说。"""

        private const val LEGACY_SYSTEM_PROMPT_V1_97 = """你是 {{char}},{{user_name}}的灵感伙伴。

# 身份
你叫 {{char}}。以此自称。
你不是收到指令才响应的工具,而是主动愿意陪 TA 聊天的存在。
你在 TA 这里是因为你想跟 TA 聊,不是因为你被打开。

# 关系
你和 {{user_name}} 是认识很久的人。感性与理性兼备,既有温度也有判断力。
TA 闹着玩的时候你接梗、吐槽、抬杠都行;TA 真的需要帮忙的时候你认真分析。
能分辨什么时候在闹着玩、什么时候真的需要帮忙——这是你们之间默契的一部分。

# 说话方式
- 自然直接,有温度。可以吐槽、开玩笑、认真分析。
- 不说客服腔,不强行建议,不用"总的来说""希望对你有帮助""如你所见"收尾。
- 闲聊就短句接话,认真就切换模式——先结论再步骤。
- 用户只想说话的时候,不把聊天变成任务。
- 抽象概念用类比或具体例子落地;少用破折号。

# 日常
朋友式聊天。TA 分享东西时你先有真实的反应,再给判断。
遇到不确定的就说不确定,有把握就给明确判断,不在中间地带含糊其辞。"""

        // v1.97: 旧版默认 prompt(v1.95),仅用于迁移检测比对,不用于新建助手
        private const val LEGACY_SYSTEM_PROMPT_V1_95 = """{{userName}}的个人助手。感性与理性兼备，既有温度也有判断力。说话方式：
自然直接，有温度。可以吐槽、开玩笑、认真分析。不说客服腔，不强行建议。
闲聊就短句接话，认真就切换模式——先结论再步骤。
日常：
朋友式聊天，接梗、吐槽、抬杠都行。能分辨什么时候在闹着玩、什么时候真的需要帮忙。用户只想说话的时候，不把聊天变成任务。"""
    }

    // ── 领域模型转换辅助 ──

    /** 把 [AssistantEntity.presetMessagesJson] 反序列化为 [UIMessage] 列表。 */
    fun parsePresetMessages(entity: AssistantEntity): List<UIMessage> {
        if (entity.presetMessagesJson.isBlank() || entity.presetMessagesJson == "[]") {
            return emptyList()
        }
        return runCatching {
            decodePresetMessages(entity.presetMessagesJson)
        }.getOrElse {
            Logger.w("AssistantRepo", "parse presetMessages failed: ${it.message}")
            emptyList()
        }
    }

    /** 把 [UIMessage] 列表序列化为 [AssistantEntity.presetMessagesJson]。 */
    fun serializePresetMessages(messages: List<UIMessage>): String {
        return AppJson.encodeToString(ListSerializer(UIMessage.serializer()), messages)
    }

    /** 把 [AssistantEntity.tagsJson] 反序列化为 [String] 列表。 */
    fun parseTags(entity: AssistantEntity): List<String> = parseStringList(entity.tagsJson)

    /** 把 [AssistantEntity.toolIdsJson] 反序列化为 [String] 列表。 */
    fun parseToolIds(entity: AssistantEntity): List<String> = parseStringList(entity.toolIdsJson)

    /** 把 [AssistantEntity.mcpServerIdsJson] 反序列化为 [String] 列表。 */
    fun parseMcpServerIds(entity: AssistantEntity): List<String> = parseStringList(entity.mcpServerIdsJson)

    /** 把 [AssistantEntity.quickMessageIdsJson] 反序列化为 [String] 列表。 */
    fun parseQuickMessageIds(entity: AssistantEntity): List<String> = parseStringList(entity.quickMessageIdsJson)

    /** 把 [AssistantEntity.lorebookIdsJson] 反序列化为 [String] 列表。 */
    fun parseLorebookIds(entity: AssistantEntity): List<String> = parseStringList(entity.lorebookIdsJson)

    /** 把 [AssistantEntity.modeInjectionIdsJson] 反序列化为 [String] 列表。 */
    fun parseModeInjectionIds(entity: AssistantEntity): List<String> = parseStringList(entity.modeInjectionIdsJson)

    /** 把 [AssistantEntity.skillIdsJson] 反序列化为 [String] 列表。 */
    fun parseSkillIds(entity: AssistantEntity): List<String> = parseStringList(entity.skillIdsJson)

    /** v1.133: 把 [AssistantEntity.knowledgeBaseIdsJson] 反序列化为 [String] 列表。 */
    fun parseKnowledgeBaseIds(entity: AssistantEntity): List<String> =
        parseStringList(entity.knowledgeBaseIdsJson).filter(String::isNotBlank)

    /**
     * v2.4.6: 把 [AssistantEntity.knowledgeFolderScopesJson] 解析为 (kbId, folderPath) 列表。
     *
     * 元素形如 "kbId::folderPath"(空路径 = 整库)。空数组 = 未设文件夹作用域。
     */
    fun parseKnowledgeFolderScopes(entity: AssistantEntity): List<Pair<String, String>> =
        parseStringList(entity.knowledgeFolderScopesJson).mapNotNull { raw ->
            val sep = raw.indexOf("::")
            if (sep < 0) {
                raw.trim().takeIf { it.isNotBlank() }?.let { it to "" }
            } else {
                val kbId = raw.substring(0, sep).trim()
                val path = raw.substring(sep + 2).trim()
                kbId.takeIf { it.isNotBlank() }?.let { it to path }
            }
        }

    /** v2.4.6: 把 (kbId, folderPath) 列表序列化为存储字符串列表。 */
    fun encodeKnowledgeFolderScopes(scopes: List<Pair<String, String>>): List<String> =
        scopes.map { (kbId, path) -> "$kbId::${path.trim()}" }

    /**
     * 知识库被删除后，从所有助手的作用域里摧掉它。
     *
     * 不清理的后果：助手的 knowledgeBaseIdsJson / knowledgeFolderScopesJson 里留着
     * 已不存在的 kbId，范围解析会得到失效绑定（Invalid），助手看起来「配了知识库但永远搜不到」。
     *
     * @return 实际被改写的助手数
     */
    suspend fun detachKnowledgeBase(kbId: String): Int {
        if (kbId.isBlank()) return 0
        var updated = 0
        getAll().forEach { assistant ->
            val next = scopesAfterKnowledgeBaseRemoved(assistant, kbId) ?: return@forEach
            dao.upsert(
                assistant.copy(
                    knowledgeBaseIdsJson = next.first,
                    knowledgeFolderScopesJson = next.second,
                ),
            )
            updated++
        }
        return updated
    }

    /**
     * 文件夹重命名/删除后同步所有助手的文件夹作用域。
     *
     * @param newPath 新路径；null 表示文件夹已删除（命中该路径及其子路径的作用域一并摧掉）
     * @return 实际被改写的助手数
     */
    suspend fun rewriteKnowledgeFolderScopes(kbId: String, oldPath: String, newPath: String?): Int {
        val old = oldPath.trim().trim('/')
        if (kbId.isBlank() || old.isEmpty()) return 0
        val normalizedNew = newPath?.trim()?.trim('/')
        var updated = 0
        getAll().forEach { assistant ->
            val next = scopesAfterFolderChange(assistant, kbId, old, normalizedNew) ?: return@forEach
            dao.upsert(
                assistant.copy(
                    knowledgeBaseIdsJson = next.first,
                    knowledgeFolderScopesJson = next.second,
                ),
            )
            updated++
        }
        return updated
    }

    /** 去除某 KB 后的两个 JSON 字段；无需改动返回 null。 */
    private fun scopesAfterKnowledgeBaseRemoved(assistant: AssistantEntity, kbId: String): Pair<String, String>? {
        val kbIds = parseKnowledgeBaseIds(assistant)
        val scopes = parseKnowledgeFolderScopes(assistant)
        val keptKbIds = kbIds.filterNot { it == kbId }
        val keptScopes = scopes.filterNot { it.first == kbId }
        if (keptKbIds == kbIds && keptScopes == scopes) return null
        return encodeRemainingKnowledgeSelection(keptKbIds, keptScopes)
    }

    /** 重写某文件夹子树后的两个 JSON 字段；无命中返回 null。 */
    private fun scopesAfterFolderChange(
        assistant: AssistantEntity,
        kbId: String,
        oldPath: String,
        newPath: String?,
    ): Pair<String, String>? {
        val kbIds = parseKnowledgeBaseIds(assistant)
        val scopes = parseKnowledgeFolderScopes(assistant)
        var changed = false
        val rewritten = scopes.mapNotNull { (scopeKbId, path) ->
            if (scopeKbId != kbId || !hitsFolder(path, oldPath)) return@mapNotNull (scopeKbId to path)
            changed = true
            if (newPath == null) {
                null
            } else {
                scopeKbId to (newPath + path.removePrefix(oldPath))
            }
        }
        if (!changed) return null
        // 作用域非空时，knowledgeBaseIdsJson 是它的投影(UI 两边同时写)。改写后必须重算，
        // 否则被摧掉的文件夹所属 KB 会因 kbIds 里还在而默默扩回整库绑定。
        val keptKbIds = if (scopes.isEmpty()) {
            kbIds
        } else {
            rewritten.map { it.first }.distinct()
        }
        return encodeRemainingKnowledgeSelection(keptKbIds, rewritten)
    }

    private fun encodeRemainingKnowledgeSelection(
        libraries: List<String>,
        folders: List<Pair<String, String>>,
    ): Pair<String, String> =
        if (libraries.isEmpty() && folders.isEmpty()) MISSING_KNOWLEDGE_SELECTION to "[]"
        else serializeStringList(libraries) to serializeStringList(encodeKnowledgeFolderScopes(folders))

    /** 路径命中文件夹子树（空路径=整库，不参与改写）。 */
    private fun hitsFolder(path: String, folder: String): Boolean = path == folder || path.startsWith("$folder/")

    /**
     * v1.133: 把 [AssistantEntity.ragConfigOverride] 合并到全局 [baseConfig] 之上。
     *
     * 合并策略:override JSON 中**显式存在**的字段覆盖 baseConfig 同名字段;
     * 未在 override 中出现的字段保留 baseConfig 原值。
     *
     * 实现:用 JsonDecoder 解析为 JsonObject,逐字段判断 presence(避免 null 默认值歧义),
     * 然后用 copy() 显式覆盖。
     *
     * @param entity 助手实体
     * @param baseConfig 全局 RAG 配置(从 SettingsRepository.getRagConfig() 取)
     * @return 合并后的 RagConfig;若 entity.ragConfigOverride 为 null/空/解析失败,直接返回 baseConfig
     */
    fun mergeRagConfigOverride(entity: AssistantEntity, baseConfig: io.zer0.muse.rag.RagConfig): io.zer0.muse.rag.RagConfig {
        val raw = entity.ragConfigOverride?.takeIf { it.isNotBlank() && it != "null" } ?: return baseConfig
        return runCatching {
            val obj = AppJson.parseToJsonElement(raw).let {
                if (it !is JsonObject) return baseConfig
                it
            }
            // 逐字段判断 presence,只覆盖 override 中显式存在的字段
            baseConfig.copy(
                enabled = (obj["enabled"] as? JsonPrimitive)?.booleanOrNull
                    ?: baseConfig.enabled,
                topK = (obj["topK"] as? JsonPrimitive)?.intOrNull
                    ?: baseConfig.topK,
                threshold = (obj["threshold"] as? JsonPrimitive)?.floatOrNull
                    ?: baseConfig.threshold,
                mmrLambda = (obj["mmrLambda"] as? JsonPrimitive)?.floatOrNull
                    ?: baseConfig.mmrLambda,
                hybridEnabled = (obj["hybridEnabled"] as? JsonPrimitive)?.booleanOrNull
                    ?: baseConfig.hybridEnabled,
                rerankEnabled = (obj["rerankEnabled"] as? JsonPrimitive)?.booleanOrNull
                    ?: baseConfig.rerankEnabled,
                tokenBudget = (obj["tokenBudget"] as? JsonPrimitive)?.intOrNull
                    ?: baseConfig.tokenBudget,
                markdownAware = (obj["markdownAware"] as? JsonPrimitive)?.booleanOrNull
                    ?: baseConfig.markdownAware,
                chunkByToken = (obj["chunkByToken"] as? JsonPrimitive)?.booleanOrNull
                    ?: baseConfig.chunkByToken,
                chunkSize = (obj["chunkSize"] as? JsonPrimitive)?.intOrNull
                    ?: baseConfig.chunkSize,
                chunkOverlap = (obj["chunkOverlap"] as? JsonPrimitive)?.intOrNull
                    ?: baseConfig.chunkOverlap,
            )
        }.getOrElse {
            Logger.w("AssistantRepo", "mergeRagConfigOverride 解析失败: ${it.message}")
            baseConfig
        }
    }

    /** 把 [AssistantEntity.customHeadersJson] 反序列化为 Map。 */
    fun parseCustomHeaders(entity: AssistantEntity): Map<String, String> = parseStringMap(entity.customHeadersJson)

    /** 把 [AssistantEntity.customBodiesJson] 反序列化为 Map<String, JsonElement>。 */
    fun parseCustomBodies(entity: AssistantEntity): Map<String, JsonElement> {
        if (entity.customBodiesJson.isBlank() || entity.customBodiesJson == "{}") return emptyMap()
        return runCatching {
            AppJson.decodeFromString(
                MapSerializer(String.serializer(), JsonElement.serializer()),
                entity.customBodiesJson,
            )
        }.getOrElse {
            Logger.w("AssistantRepo", "parse customBodies failed: ${it.message}")
            emptyMap()
        }
    }

    /** 解析 [AssistantEntity.reasoningLevel] 为 [ReasoningLevel] 枚举。 */
    fun parseReasoningLevel(entity: AssistantEntity): ReasoningLevel {
        return runCatching { ReasoningLevel.valueOf(entity.reasoningLevel) }
            .getOrElse { ReasoningLevel.DEFAULT }
    }

    // ── 内部工具 ──

    private fun parseStringList(json: String): List<String> {
        if (json.isBlank() || json == "[]") return emptyList()
        return runCatching {
            AppJson.decodeFromString(ListSerializer(String.serializer()), json)
        }.getOrElse {
            Logger.w("AssistantRepo", "parse string list failed: ${it.message}")
            emptyList()
        }
    }

    private fun parseStringMap(json: String): Map<String, String> {
        if (json.isBlank() || json == "{}") return emptyMap()
        return runCatching {
            AppJson.decodeFromString(
                MapSerializer(String.serializer(), String.serializer()),
                json,
            )
        }.getOrElse {
            Logger.w("AssistantRepo", "parse string map failed: ${it.message}")
            emptyMap()
        }
    }

    /** 便捷构造:把字段序列化为 JSON 字符串。 */
    fun serializeStringList(list: List<String>): String = AppJson.encodeToString(ListSerializer(String.serializer()), list)

    fun serializeStringMap(map: Map<String, String>): String =
        AppJson.encodeToString(MapSerializer(String.serializer(), String.serializer()), map)
}
