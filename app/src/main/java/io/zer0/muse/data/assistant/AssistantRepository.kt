package io.zer0.muse.data.assistant

import android.content.Context
import io.zer0.muse.R
import io.zer0.muse.util.withAppLanguage
import android.net.Uri
import androidx.room.withTransaction
import androidx.datastore.preferences.core.edit
import io.zer0.ai.core.ReasoningLevel
import io.zer0.ai.core.UIMessage
import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.common.resultOf
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.plugin.checkToolPkgSettingsCommit
import io.zer0.muse.tools.AgentCapability
import io.zer0.muse.tools.SkillExecutor
import io.zer0.muse.tools.ToolConfigStore
import io.zer0.muse.tools.ToolRegistry
import io.zer0.muse.data.museSettingsDataStore
import kotlin.uuid.Uuid
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.io.File
import java.io.IOException
import java.util.Locale

/**
 * Assistant 领域模型 + 仓库(Phase 8.2)。
 *
 * 把 [AssistantEntity] 的 JSON 字段(presetMessagesJson / tagsJson / toolIdsJson 等)
 * 反序列化为强类型,供 UI 和 ChatViewModel 使用。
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
        selectionLock.withLock {
            val generation = ProcessWriteGate.generation
            val row = dao.getById(id)?.takeIf { it.toolIdsJson == expected } ?: return@withLock false
            if (ProcessWriteGate.restoring || ids.any { it == ToolConfigStore.UNREADABLE }) return@withLock false
            // Disabling every new entry can reproduce the old seed exactly. Persist intent before the CAS.
            if (ids.isNotEmpty()) {
                context.museSettingsDataStore.edit { prefs ->
                    val key = DefaultAssistantTools.edits
                    if (!ProcessWriteGate.restoring && generation == ProcessWriteGate.generation) {
                        prefs[key] = prefs[key].orEmpty() + DefaultAssistantTools.owner(row)
                    }
                }
            }
            !ProcessWriteGate.restoring && generation == ProcessWriteGate.generation &&
                dao.updateToolIdsIfCurrent(id, expected, serializeStringList(ids)) == 1
        }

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
            if (kind == AssistantExtensionKind.QUICK_MESSAGE) {
                val existingIds = parseQuickMessageIds(current)
                for (id in selection - existingIds.toSet()) {
                    val message = db.quickMessageDao().getById(id) ?: return@withTransaction false
                    if (message.scope != "assistant" || message.assistantId != assistantId) return@withTransaction false
                }
            }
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

    private val openingStore by lazy { AssistantOpeningStore(context) }

    internal fun observeHomeVisibility(owners: List<AssistantOpeningOwner>): Flow<Map<AssistantOpeningOwner, Boolean>> =
        context.museSettingsDataStore.data.map { preferences ->
            buildMap {
                for (owner in owners) preferences[owner.homeVisibilityKey()]?.let { put(owner, it) }
            }
        }.distinctUntilChanged()

    internal suspend fun withCurrentWorkspaceOwner(
        owner: AssistantOpeningOwner,
        generation: Long,
        change: suspend () -> Boolean,
    ): Boolean = selectionLock.withLock {
        if (dao.getById(owner.id)?.takeIf { it.enabled }?.openingOwner != owner ||
            ProcessWriteGate.restoring || ProcessWriteGate.generation != generation
        ) return@withLock false
        change()
    }

    internal suspend fun saveHomeVisibility(owner: AssistantOpeningOwner, visible: Boolean, generation: Long): Boolean =
        selectionLock.withLock {
            if (ProcessWriteGate.restoring || ProcessWriteGate.generation != generation ||
                dao.getById(owner.id)?.takeIf { it.enabled }?.openingOwner != owner
            ) return@withLock false
            var saved = false
            context.museSettingsDataStore.edit { preferences ->
                if (!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation &&
                    dao.getById(owner.id)?.takeIf { it.enabled }?.openingOwner == owner
                ) {
                    preferences[owner.homeVisibilityKey()] = visible
                    saved = true
                }
            }
            saved
        }

    internal fun observeOpening(owner: AssistantOpeningOwner, onlyEnabled: Boolean = false): Flow<AssistantOpening> =
        combine(dao.observeById(owner.id), openingStore.observe(owner)) { assistant, opening ->
            if (assistant != null && assistant.openingOwner == owner && (!onlyEnabled || assistant.enabled)) {
                opening
            } else {
                AssistantOpening(visible = false)
            }
        }

    internal suspend fun saveOpening(
        owner: AssistantOpeningOwner,
        expected: AssistantOpening,
        replacement: AssistantOpening,
        expectedGeneration: Long,
    ): Boolean = selectionLock.withLock {
        if (ProcessWriteGate.restoring || ProcessWriteGate.generation != expectedGeneration) return@withLock false
        if (dao.getById(owner.id)?.openingOwner != owner) return@withLock false
        openingStore.save(owner, expected, replacement.copy(text = replacement.text.trim()))
    }

    internal suspend fun importIfAbsent(assistant: AssistantEntity): Boolean = dao.insertIgnore(assistant) != -1L

    internal suspend fun createAssistant(name: String): String {
        val draft = withContext(Dispatchers.IO) {
            AssistantEntity(id = Uuid.random().toString(), name = name, systemPrompt = loadDefaultPrompt())
        }
        requireNotNull(database).withTransaction {
            val ordered = dao.getAll()
            val lastIndex = ordered.lastOrNull()?.sortIndex ?: -1
            val sortIndex = if (lastIndex == Int.MAX_VALUE) {
                // 保留现有相对顺序，并为新行腾出可用序号。
                ordered.forEachIndexed { index, assistant ->
                    if (assistant.sortIndex != index) dao.upsert(assistant.copy(sortIndex = index))
                }
                ordered.size
            } else {
                lastIndex + 1
            }
            saveWithRoleHistory(null, draft.copy(sortIndex = sortIndex))
        }
        return draft.id
    }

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

    internal data class PersonaSnapshot(val assistant: AssistantEntity, val roleRevision: Long?)

    internal suspend fun personaSnapshot(id: String): PersonaSnapshot? {
        val db = database ?: return dao.getById(id)?.let { PersonaSnapshot(it, null) }
        return db.withTransaction {
            dao.getById(id)?.let { PersonaSnapshot(it, db.assistantRoleRevisionDao().latestId(id)) }
        }
    }

    internal suspend fun updatePersonaIfCurrent(
        expected: PersonaSnapshot,
        replacement: String,
        canWrite: suspend () -> Boolean,
    ): Boolean {
        val before = expected.assistant
        val nextUpdatedAt = maxOf(System.currentTimeMillis(), before.updatedAt + 1)
        val db = database
        if (db == null) {
            return canWrite() && dao.updatePersonaIfCurrent(
                before.id, before.createdAt, before.name, before.systemPrompt, replacement, before.updatedAt, nextUpdatedAt,
            ) == 1
        }
        return db.withTransaction {
            val current = dao.getById(before.id) ?: return@withTransaction false
            if (current.createdAt != before.createdAt || current.updatedAt != before.updatedAt ||
                current.name != before.name || current.systemPrompt != before.systemPrompt ||
                db.assistantRoleRevisionDao().latestId(before.id) != expected.roleRevision || !canWrite()
            ) return@withTransaction false
            saveWithRoleHistory(current, current.copy(systemPrompt = replacement, updatedAt = nextUpdatedAt))
            true
        }
    }

    internal suspend fun saveDefaultModel(
        id: String,
        createdAt: Long,
        expectedGeneration: Long,
        model: io.zer0.ai.core.ModelReference,
    ): Boolean = requireNotNull(database).withTransaction {
        if (ProcessWriteGate.restoring || ProcessWriteGate.generation != expectedGeneration) return@withTransaction false
        val current = dao.getById(id)?.takeIf { it.enabled && it.createdAt == createdAt } ?: return@withTransaction false
        if (current.providerId != model.providerId || current.modelId != model.modelId) {
            saveWithRoleHistory(
                current,
                current.copy(providerId = model.providerId, modelId = model.modelId, updatedAt = System.currentTimeMillis()),
            )
        }
        true
    }

    internal suspend fun cloneAssistant(assistantId: String, cloneId: String, cloneName: (String) -> String) {
        val db = requireNotNull(database)
        db.withTransaction {
            val source = dao.getById(assistantId) ?: return@withTransaction
            val now = System.currentTimeMillis()
            dao.upsert(source.copy(id = cloneId, name = cloneName(source.name), createdAt = now, updatedAt = now))
        }
    }

    internal suspend fun saveTextChanges(assistantId: String, changes: List<AssistantTextChange>, expectedGeneration: Long): Boolean {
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

    internal suspend fun editRegexRule(assistantId: String, edit: AssistantRegexEdit, expectedGeneration: Long): AssistantRegexWrite {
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
        val references = (
            listOf(path) + equivalentPaths.flatMap {
                listOf(it.absolutePath, "file://${it.absolutePath}", Uri.fromFile(it).toString())
            }
            ).distinct()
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

    private suspend fun saveWithRoleHistory(
        previous: AssistantEntity?,
        assistant: AssistantEntity,
        replacingCard: Boolean = false,
    ) {
        if (previous != null && previous.enabled != assistant.enabled) io.zer0.muse.tools.DelegationPermission.invalidate(assistant.id)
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
            revisions.trim(assistant.id, ROLE_HISTORY_LIMIT)
        }
        val memoryChanged = previous != null &&
            (previous.memoryEnabled != assistant.memoryEnabled || previous.useGlobalMemory != assistant.useGlobalMemory)
        val targetChanged = previous != null &&
            (previous.enabled != assistant.enabled || previous.openingOwner != assistant.openingOwner || replacingCard)
        val changedAt = if (memoryChanged) System.currentTimeMillis() else previous?.memoryPolicyChangedAt ?: assistant.memoryPolicyChangedAt
        val next = assistant.copy(memoryPolicyChangedAt = changedAt)
        if (memoryChanged || targetChanged) {
            io.zer0.memory.runtime.ConversationMemoryAuthorization.changeAssistant(assistant.id) { dao.upsert(next) }
        } else {
            dao.upsert(next)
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

    internal suspend fun withMcpBindingsTransaction(change: suspend () -> Unit) {
        val db = database
        if (db == null) {
            change()
        } else {
            db.withTransaction {
                check(!ProcessWriteGate.restoring)
                change()
            }
        }
    }

    internal suspend fun updateMcpTrialAccess(assistant: AssistantEntity, serverIds: Set<String>, toolIds: Set<String>): Boolean =
        DefaultAssistantTools.parseSelection(assistant.toolIdsJson) != null && dao.updateMcpTrialAccess(
            id = assistant.id,
            expectedServerIds = assistant.mcpServerIdsJson,
            expectedToolIds = assistant.toolIdsJson,
            serverIds = serializeStringList(serverIds.toList()),
            toolIds = serializeStringList(toolIds.toList()),
        ) == 1

    /** 删除已不存在的 MCP server 绑定，避免 orphan id 和 id 复用后的意外复活。 */
    suspend fun removeMcpServerBinding(serverId: String) = withMcpBindingsTransaction {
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

    private val selectionLock = Mutex()

    internal suspend fun insertToolPkgCard(card: AssistantEntity, authorize: suspend () -> Unit) {
        requireNotNull(database).withTransaction {
            authorize()
            check(dao.getById(card.id) == null) { "Character card already exists" }
            saveWithRoleHistory(null, card)
            checkToolPkgSettingsCommit()
        }
    }

    internal suspend fun replaceToolPkgCard(before: AssistantEntity, after: AssistantEntity, authorize: suspend () -> Unit) {
        requireNotNull(database).withTransaction {
            authorize()
            check(dao.getById(before.id) == before) { "Character card changed while awaiting approval" }
            saveWithRoleHistory(before, after, replacingCard = true)
            checkToolPkgSettingsCommit()
        }
    }

    internal suspend fun deleteUnusedToolPkgCard(card: AssistantEntity, authorize: suspend () -> Unit) {
        selectionLock.withLock {
            val db = requireNotNull(database)
            db.withTransaction {
                authorize()
                check(dao.getById(card.id) == card) { "Character card changed while awaiting approval" }
                check(requireNotNull(settings).getDefaultAssistantId() != card.id) { "Clear the active card before deleting it" }
                check(!db.sessionDao().hasAnySessionForAssistant(card.id)) { "This character card already has chats" }
                io.zer0.memory.runtime.ConversationMemoryAuthorization.changeAssistant(card.id) {
                    dao.deleteById(card.id)
                }
                checkToolPkgSettingsCommit()
            }
        }
    }

    internal suspend fun selectToolPkgCard(expected: String, target: AssistantEntity, authorize: suspend () -> Unit) =
        selectionLock.withLock {
            authorize()
            check(target.enabled && dao.getById(target.id) == target) { "Character card changed while awaiting approval" }
            requireNotNull(settings).selectToolPkgDefaultAssistant(expected, target.openingOwner)
            migrateSelectedTools(target.id)
        }

    internal suspend fun selectDefault(id: String): Unit = selectionLock.withLock {
        val selected = dao.getById(id)
        if (settings != null && selected?.enabled == true) {
            settings.saveDefaultAssistant(selected.openingOwner)
            migrateSelectedTools(id)
        }
    }

    internal suspend fun move(id: String, delta: Int) {
        require(delta == -1 || delta == 1)
        requireNotNull(database).withTransaction {
            val ordered = dao.getAll().toMutableList()
            val index = ordered.indexOfFirst { it.id == id }
            if (index < 0 || index + delta !in ordered.indices) return@withTransaction
            ordered.add(index + delta, ordered.removeAt(index))
            // 旧数据可能多项同序号，统一重排才能在重新查询后保留相邻顺序。
            ordered.forEachIndexed { position, row ->
                if (row.sortIndex != position) dao.upsert(row.copy(sortIndex = position))
            }
        }
    }

    suspend fun delete(id: String): Unit = selectionLock.withLock {
        val prefs = settings
        if (prefs == null) {
            deleteRowsAndMemory(id)
            return@withLock
        }
        val all = dao.getAll()
        val target = all.firstOrNull { it.id == id } ?: return@withLock
        val current = prefs.getDefaultAssistantId()
        val successor = all.firstOrNull { it.id != id && it.enabled }
        check(all.size > 1 && (successor != null || (!target.enabled && current != id))) {
            context.getString(io.zer0.muse.R.string.persona_enable_another)
        }
        // 偏好与数据库不能共用事务，只有记录仍存在时才回滚指针。
        withContext(NonCancellable) {
            if (current == id) prefs.saveDefaultAssistant(requireNotNull(successor).openingOwner)
            try {
                deleteRowsAndMemory(id)
            } catch (error: Exception) {
                if (current == id && dao.getById(id) != null && prefs.getDefaultAssistantId() == successor?.id) {
                    prefs.saveDefaultAssistant(target.openingOwner)
                }
                throw error
            }
            if (current == id) migrateSelectedTools(requireNotNull(successor).id)
        }
    }

    private suspend fun deleteRowsAndMemory(id: String) = io.zer0.memory.runtime.ConversationMemoryAuthorization.changeAssistant(id) {
        io.zer0.muse.tools.DelegationPermission.invalidate(id)
        val openingOwner = dao.getById(id)?.openingOwner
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
        openingOwner?.let { owner ->
            resultOf { openingStore.delete(owner) }.onError { _, error ->
                Logger.w("AssistantRepo", "Could not remove opening settings for a deleted assistant", error)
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
    suspend fun setEnabled(id: String, enabled: Boolean): Unit = selectionLock.withLock {
        if (dao.getById(id)?.enabled != enabled) {
            io.zer0.memory.runtime.ConversationMemoryAuthorization.changeAssistant(id) {
                dao.setEnabled(id, enabled)
            }
        }
        io.zer0.muse.tools.DelegationPermission.invalidate(id)
        val prefs = settings ?: return@withLock
        val current = prefs.getDefaultAssistantId()
        if (dao.getById(current)?.enabled != true) {
            dao.getAll().firstOrNull { it.enabled }?.let {
                prefs.saveDefaultAssistant(it.openingOwner)
                migrateSelectedTools(it.id)
            }
        } else if (current == id && enabled) {
            migrateSelectedTools(id)
        }
    }

    suspend fun count(): Int = dao.count()

    // Only the public built-in registration snapshot is process-wide. Choices belong to assistant rows.
    private var startupCatalog: List<String>? = null

    suspend fun ensureDefaultExists(preferredDefaultId: String? = null, catalogToolIds: List<String>? = null): String =
        selectionLock.withLock {
            catalogToolIds?.takeIf { it.isNotEmpty() }?.let { startupCatalog = DefaultAssistantTools.seed(it) }
            val generation = ProcessWriteGate.generation
            val preferred = settings?.getDefaultAssistantId()?.takeIf { it.isNotBlank() } ?: preferredDefaultId
            if (ProcessWriteGate.restoring || ProcessWriteGate.generation != generation) {
                return@withLock preferred ?: BUILT_IN_ASSISTANT_ID
            }
            val selected = if (database != null) {
                database.withTransaction { prepareDefaultAssistant(preferred, startupCatalog) }
            } else {
                prepareDefaultAssistant(preferred, startupCatalog)
            }
            if (!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation) {
                if (settings != null && preferred != selected) {
                    dao.getById(selected)?.takeIf { it.enabled }?.let { settings.saveDefaultAssistant(it.openingOwner) }
                }
                migrateSelectedTools(selected, generation)
            }
            selected
        }

    private suspend fun prepareDefaultAssistant(preferredId: String?, catalogToolIds: List<String>?): String {
        reconcileBuiltInAssistant()
        val allSkillIds = SkillExecutor.BUILT_IN_SKILLS.map { it.id }
        if (dao.count() == 0) {
            val createdAt = System.currentTimeMillis()
            dao.insertIgnore(
                AssistantEntity(
                    id = BUILT_IN_ASSISTANT_ID,
                    createdAt = createdAt,
                    updatedAt = createdAt,
                    name = builtInDisplayName(),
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
        return preferredId?.takeIf { it.isNotBlank() && dao.getById(it)?.enabled == true }
            ?: dao.getById(BUILT_IN_ASSISTANT_ID)?.takeIf { it.enabled }?.id
            ?: dao.getAll().firstOrNull { it.enabled }?.id
            ?: dao.getAll().firstOrNull()?.id
            ?: BUILT_IN_ASSISTANT_ID
    }

    private suspend fun migrateSelectedTools(id: String, generation: Long = ProcessWriteGate.generation) {
        if (ProcessWriteGate.restoring || ProcessWriteGate.generation != generation) return
        val row = dao.getById(id)?.takeIf { it.enabled } ?: return
        val ids = parseToolIds(row)
        val seed = DefaultAssistantTools.legacySeed(ids, startupCatalog, parseMcpServerIds(row)) ?: return
        val explicit = context.museSettingsDataStore.data.first()[DefaultAssistantTools.edits].orEmpty()
        if (DefaultAssistantTools.owner(row) in explicit) return
        val tools = serializeStringList(ids + (DefaultAssistantTools.defaults - ids.toSet()))
        if (database == null) {
            dao.updateToolIdsIfCurrent(id, row.toolIdsJson, tools)
        } else database.withTransaction {
            if (ProcessWriteGate.restoring || ProcessWriteGate.generation != generation) return@withTransaction
            val live = dao.getById(id) ?: return@withTransaction
            if (!live.enabled || live.createdAt != row.createdAt || live.toolIdsJson != row.toolIdsJson) return@withTransaction
            if (id == BUILT_IN_ASSISTANT_ID && seed.needsSkillUpgrade(parseSkillIds(live))) {
                val skills = serializeStringList(SkillExecutor.BUILT_IN_SKILLS.map { it.id })
                dao.upsert(live.copy(toolIdsJson = tools, skillIdsJson = skills))
            } else {
                dao.updateToolIdsIfCurrent(id, row.toolIdsJson, tools)
            }
        }
    }

    private val namePreferences get() = context.getSharedPreferences("muse_migration", Context.MODE_PRIVATE)

    internal suspend fun reconcileAfterRestore(preferredDefaultId: String) {
        // A replacement may reuse an ID for an unrelated row. Never follow a stale local pointer.
        val owner = dao.getById(preferredDefaultId)?.openingOwner
        settings?.discardReplacedDefault(preferredDefaultId, owner)
        ensureDefaultExists(preferredDefaultId)
    }

    private suspend fun reconcileBuiltInAssistant() {
        if (ProcessWriteGate.restoring) return
        migrateDefaultDisplayName()
        migrateDefaultPromptIfNeeded()
    }

    private suspend fun migrateDefaultDisplayName() {
        val current = dao.getById(BUILT_IN_ASSISTANT_ID) ?: return
        val displayName = builtInDisplayName()
        if (current.name == displayName || current.name !in LEGACY_DEFAULT_NAMES ||
            namePreferences.getLong(KEY_DEFAULT_NAME_EDITED_AT_CREATION, Long.MIN_VALUE) == current.createdAt
        ) {
            return
        }

        // The local edit flag does not travel with a backup. Even another shipped name can be a user choice.
        val profiles = database?.assistantRoleRevisionDao()?.profilesFor(current.id) ?: return
        if (profiles.size >= ROLE_HISTORY_LIMIT || profiles.isEmpty() && !isUntouchedDefaultSeed(current)) return
        if (profiles.any { encoded ->
                resultOf { AppJson.decodeFromString<AssistantRoleProfile>(encoded).name }
                    .onError { _, _ -> Logger.w("AssistantRepo", "Unable to verify the previous assistant name") }
                    .getOrNull() != current.name
            }
        ) {
            return
        }
        dao.renameUneditedDefault(current.name, current.createdAt, displayName)
    }

    private fun isUntouchedDefaultSeed(assistant: AssistantEntity): Boolean {
        if (assistant.createdAt <= 0 || assistant.updatedAt != assistant.createdAt ||
            assistant.avatarImageUrl != "android.resource://${context.packageName}/$BUILT_IN_ASSISTANT_AVATAR_PATH"
        ) {
            return false
        }
        val shippedPrompt = DefaultPersonaTemplate.entries.any { it.fallback == assistant.systemPrompt } ||
            DefaultPersonaTemplate.matchLegacy(assistant.systemPrompt) != null
        return shippedPrompt && assistant.summary.isEmpty() && assistant.avatarEmoji.isEmpty() &&
            assistant.personaDefinition.isEmpty() && assistant.thinkingChain.isEmpty() &&
            assistant.messageTemplate.isEmpty() && assistant.presetMessagesJson == "[]" && assistant.roleVoiceSettingsJson.isEmpty()
    }

    private fun builtInDisplayName(): String {
        val language = settings?.getLanguageSync().orEmpty()
        if (language.isBlank() || language.equals("system", ignoreCase = true) ||
            language.startsWith("zh", ignoreCase = true)
        ) {
            return BUILT_IN_ASSISTANT_NAME
        }
        return context.withAppLanguage(language).resources.getString(R.string.assistant_repo_default_name)
    }

    fun loadDefaultPrompt(): String = loadDefaultPrompt(
        DefaultPersonaTemplate.forNewAssistant(settings?.getLanguageSync(), Locale.getDefault().toLanguageTag()),
    )

    private fun loadDefaultPrompt(template: DefaultPersonaTemplate): String {
        val text = try {
            context.assets.open(template.assetPath).bufferedReader().use { it.readText() }
        } catch (_: IOException) {
            Logger.w("AssistantRepo", "Default persona asset unavailable for ${template.language}")
            return template.fallback
        }
        if (text.isBlank()) {
            Logger.w("AssistantRepo", "Default persona asset is blank for ${template.language}")
            return template.fallback
        }
        return text.replace("\r\n", "\n").trimEnd('\n')
    }

    private suspend fun migrateDefaultPromptIfNeeded() {
        val current = dao.getById(BUILT_IN_ASSISTANT_ID) ?: return
        val template = DefaultPersonaTemplate.matchLegacy(current.systemPrompt) ?: return
        // Choosing or restoring an old prompt is itself an edit when history records a different prompt.
        val revisions = database?.assistantRoleRevisionDao()?.profilesFor(current.id).orEmpty()
        if (revisions.any { encoded ->
                resultOf { AppJson.decodeFromString<AssistantRoleProfile>(encoded).systemPrompt }
                    .onError { _, _ -> Logger.w("AssistantRepo", "Unable to verify the previous default persona") }
                    .getOrNull() != current.systemPrompt
            }
        ) {
            return
        }
        dao.replaceDefaultPrompt(current.createdAt, current.systemPrompt, loadDefaultPrompt(template))
    }

    companion object {
        private const val ROLE_HISTORY_LIMIT = 20
        internal const val BUILT_IN_ASSISTANT_ID = "default"
        internal const val BUILT_IN_ASSISTANT_NAME = "小聆"
        internal const val BUILT_IN_ASSISTANT_AVATAR_PATH = "drawable/default_assistant_avatar"
        private const val KEY_DEFAULT_NAME_EDITED_AT_CREATION = "default_assistant_name_edited_creation"
        private val LEGACY_DEFAULT_NAMES = setOf(
            BUILT_IN_ASSISTANT_NAME,
            "Xiaoling",
            "默认助手",
            "Default Assistant",
            "デフォルトのアシスタント",
            "기본 어시스턴트",
            "Помощник по умолчанию",
            "Asistente predeterminado",
            "Assistente padrão",
            "Mulin",
        )

        const val DEFAULT_SYSTEM_PROMPT = PERSONA_ZH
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
    fun parseToolIds(entity: AssistantEntity): List<String> =
        DefaultAssistantTools.parseSelection(entity.toolIdsJson) ?: listOf(ToolConfigStore.UNREADABLE)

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

    private fun encodeRemainingKnowledgeSelection(libraries: List<String>, folders: List<Pair<String, String>>): Pair<String, String> =
        if (libraries.isEmpty() && folders.isEmpty()) {
            MISSING_KNOWLEDGE_SELECTION to "[]"
        } else {
            serializeStringList(libraries) to serializeStringList(encodeKnowledgeFolderScopes(folders))
        }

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
