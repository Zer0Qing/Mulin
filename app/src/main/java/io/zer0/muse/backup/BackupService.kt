@file:Suppress("TooGenericExceptionCaught", "ThrowsCount")

package io.zer0.muse.backup

import android.content.Context
import android.net.Uri
import androidx.room.withTransaction
import io.zer0.memory.fact.FactDb
import io.zer0.memory.space.MemorySpaceEntity
import io.zer0.memory.fact.FACT_DB_VERSION
import io.zer0.memory.fact.FactEntity
import io.zer0.memory.fact.replaceFactsFromBackup
import io.zer0.memory.summary.CompiledSectionEntity
import io.zer0.memory.summary.ScopedCompiledSectionEntity
import io.zer0.memory.summary.DailyStateEntity
import io.zer0.memory.summary.MemoryDb
import io.zer0.memory.summary.MEMORY_DB_VERSION
import io.zer0.memory.summary.SessionSummaryEntity
import io.zer0.memory.summary.ContextCheckpointEntity
import io.zer0.muse.R
import io.zer0.common.AppJson
import io.zer0.muse.data.SecureKeyStore
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.SettingsSnapshotPolicy
import io.zer0.muse.data.computenode.RemoteComputeNodeEntity
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.stats.AutoBackupHelper
import io.zer0.muse.data.stats.AutoBackupLogDao
import io.zer0.muse.data.stats.AutoBackupLogEntity
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.isLegacyMiniFavoriteContainer
import io.zer0.muse.data.session.MessageEntity
import io.zer0.muse.data.session.MessageImageStore
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.DataStoreUserPersonaStore
import io.zer0.muse.data.assistant.UserPersonaBackup
import io.zer0.muse.data.lorebook.LorebookEntity
import io.zer0.muse.data.skill.SkillEntity
import io.zer0.muse.data.artifact.ArtifactEntity
import io.zer0.muse.data.quickmsg.QuickMessageEntity
import io.zer0.muse.data.promptinjection.PromptInjectionEntity
import io.zer0.muse.data.session.FolderEntity
import io.zer0.muse.data.groupchat.GroupChatEntity
import io.zer0.muse.data.groupchat.GroupChatMessageEntity
import io.zer0.muse.data.schedule.ScheduledTaskCreationEntity
import io.zer0.muse.data.schedule.ScheduledTaskEntity
import io.zer0.muse.data.schedule.ScheduledTaskExecutionEntity
import io.zer0.muse.data.knowledge.KnowledgeDocEntity
import io.zer0.muse.data.assistant.AssistantRoleRevision
import io.zer0.muse.data.knowledge.KnowledgeStudyTopicEntity
import io.zer0.muse.data.knowledge.KnowledgeChunkEntity
import io.zer0.muse.data.experience.ExperienceEntity
import io.zer0.muse.data.milestone.MilestoneEntity
import io.zer0.muse.data.agentdm.AgentMessageEntity
// P0-10: 此前缺失的会话域实体(备份补齐)
import io.zer0.muse.data.session.ConversationEventEntity
import io.zer0.muse.data.session.ConversationTurnEntity
import io.zer0.muse.data.session.MessagePartEntity
import io.zer0.muse.data.session.MessageOutboxEntity
// P0-10: 其余缺失的用户数据实体(翻译历史/知识库/子线程/工具轮/分支头/群聊记忆)
import io.zer0.muse.data.knowledge.KnowledgeBaseEntity
import io.zer0.muse.data.session.ToolRoundEntity
import io.zer0.muse.data.session.SessionBranchHeadEntity
import io.zer0.muse.data.groupchat.GroupChatMemoryEntity
import io.zer0.muse.data.subagent.SubagentThreadEntity
import io.zer0.muse.ui.translate.TranslateHistoryEntity
import io.zer0.common.Hashing
import io.zer0.common.Logger
import io.zer0.common.resultOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.BufferedInputStream
import java.io.BufferedWriter
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipInputStream

/**
 * Phase 5-I: 备份导出/导入服务。
 *
 * Phase 7 扩展:纳入 memory.db + facts.db 全量数据(4 张表)。
 * Phase 8.9 扩展:增加 S3 / WebDAV 云端上传/下载。
 * Phase 12 扩展:全表备份(MuseDb 全部用户数据表 + DataStore 设置快照)。
 *
 * 设计:
 *  - 用 SAF (Storage Access Framework) 让用户选择导出/导入位置
 *  - JSON 格式序列化所有会话 + 消息 + memory 数据 + 扩展表
 *  - 版本号字段 [Backup.version] 便于后续迁移
 *  - 三个独立 Room DB(MuseDb/MemoryDb/FactDb)分别开事务
 *  - 云备份:本地序列化 → 字节 → CloudBackupService.uploadBackupWithLatest
 *  - 云恢复:CloudBackupService.downloadLatestBackup → 字节 → 反序列化导入
 *
 * 限制:
 *  - 大数据量(10000+ 消息)JSON 一次性序列化可能 OOM,留后续分片
 *  - 不含图片二进制(只存 URL,URL 可能失效)
 */
internal suspend fun <T> withBackupImportWriteGate(context: Context? = null, block: suspend () -> T): T {
    require(io.zer0.common.ProcessWriteGate.begin()) {
        if (io.zer0.common.ProcessWriteGate.requiresRecovery) {
            "备份恢复失败，写入已暂停。请重启应用以修复数据。"
        } else {
            "已有备份导入或恢复正在进行，请勿重复操作"
        }
    }
    io.zer0.memory.runtime.DefaultMemoryWriteGate.shared.open()
    return try {
        if (context != null) io.zer0.muse.intent.TaskerRunStore.invalidateForRestore(context)
        block()
    } finally {
        io.zer0.memory.runtime.DefaultMemoryWriteGate.shared.close()
        io.zer0.common.ProcessWriteGate.end()
    }
}

@Suppress(
    "LongParameterList",
    "TooGenericExceptionCaught",
    "ThrowsCount",
) // 依赖注入构造与跨存储恢复需要保留显式边界，避免大范围行为变更。
class BackupService(
    private val db: MuseDb,
    private val memoryDb: MemoryDb,
    private val factDb: FactDb,
    private val cloudBackupService: CloudBackupService,
    private val settings: SettingsRepository,
    /** F-04: 备份记录持久化(诊断页可见 + 读回校验失败分类记录)。 */
    private val autoBackupLogDao: AutoBackupLogDao,
    /** v1.0.74: 导入后重建 FTS 索引(直插消息绕过 FTS 同步)。 */
    private val sessionRepository: io.zer0.muse.data.session.SessionRepository,
    /** 跨数据库恢复阶段账本；不保存备份正文或敏感设置值。 */
    private val restoreJournal: RestoreJournal,
    /** 跨进程保留目标备份与导入前恢复点。 */
    private val restoreStagingStore: RestoreStagingStore,
    /** F-27: 应用上下文 — 定位数据库文件路径与临时解压目录。 */
    private val context: Context,
    /** F-27: 事实存储 — 自动备份恢复后重建 facts FTS 索引。 */
    private val factStore: io.zer0.memory.fact.FactStore,
    /** P0-10: 分库提供者 — 子助手事实库(facts_<id>.db)的枚举/写入。 */
    private val factDbProvider: io.zer0.memory.fact.FactDbProvider,
    /** 恢复成功后清理旧消息不再引用的图片 sidecar。 */
    private val messageImageStore: MessageImageStore,
    /** 恢复后使 RagService 的派生 HNSW 状态失效；null 兼容测试/旧装配。 */
    private val ragIndexInvalidator: (suspend () -> Unit)? = null,
    /**
     * B-23: 单 JSON 备份体量上限(字节)。
     *
     * 该上限仅作用于"确实需要全量解析"的路径(单 JSON 备份必须整份 decode 到内存,
     * 否则恶意/损坏备份会把进程 OOM)。保持向后兼容,默认仍为 64MB;
     * 若业务确实存在超过该体量的合法单 JSON 备份,允许通过构造参数调大。
     * NDJSON 路径走流式逐行解析,不消耗该上限(天然防 OOM)。
     */
    private val singleJsonMaxBytes: Long = MAX_SINGLE_JSON_BACKUP_BYTES,
    private val afterRestore: suspend () -> Unit = {},
    private val prepareGroupAttachments: suspend () -> Unit = {},
    private val reconcileRestoredAssistants: suspend () -> Unit = {},
) {
    /**
     * 最近一次导入的可读摘要，供 UI 在完成后如实展示。
     *
     * 放在服务上而不是返回值里：`import` 的返回类型 `Pair<Int, Int>` 被界面、
     * 云端恢复、测试多处依赖，改成新类型会牵连一大片无关代码；
     * 而"这次导入了什么"本质上是给用户看的结果快照，读一次就该被丢弃。
     */
    @Volatile
    var lastImportSummary: BackupImportSummary? = null
        private set
    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
    }

    private val imageTransfer by lazy { BackupImageTransfer(context.filesDir, context.packageName) }

    private suspend fun invalidateRagAfterRestore() {
        resultOf { ragIndexInvalidator?.invoke() }
            .onError { msg, _ -> Logger.w("BackupService", "恢复后 HNSW 索引失效处理失败: $msg") }
    }

    private suspend fun runAfterRestoreRecovery(mode: BackupImportMode = BackupImportMode.OVERWRITE) {
        if (mode == BackupImportMode.OVERWRITE) {
            resultOf { io.zer0.muse.ui.chat.PendingCallReceiptStore.onDatabaseReplaced(context) }
                .onError { _, error -> Logger.w("BackupService", "Pending conversation cleanup failed", error) }
        }
        resultOf { reconcileRestoredAssistants() }
            .onError { _, error -> Logger.w("BackupService", "恢复后默认助手检查失败", error) }
        resultOf { io.zer0.muse.quicktask.QuickTaskStore(context).reconcileReminders() }
            .onError { msg, _ -> Logger.w("BackupService", "恢复后提醒对账失败: $msg") }
        resultOf { io.zer0.muse.widget.MuseWidgetRefresher.refreshAll(context) }
            .onError { msg, _ -> Logger.w("BackupService", "恢复后小组件刷新失败: $msg") }
        resultOf { afterRestore() }
            .onError { msg, _ -> Logger.w("BackupService", "恢复后调度回调失败: $msg") }
    }

    /**
     * 备份数据结构。
     *
     * version=1: 仅 sessions + messages(Phase 5-I)
     * version=2: 含 memory 数据(Phase 7)— 新字段带默认值,兼容旧备份导入
     * version=3: 全表备份(Phase 12)— 新增所有 MuseDb 用户数据表 + DataStore 设置快照
     */
    @Serializable
    data class Backup(
        val version: Int = 5,
        val exportedAt: Long,
        // ── 原有字段(v1/v2) ──
        val sessions: List<SessionEntity>,
        val messages: List<MessageEntity>,
        val sessionSummaries: List<SessionSummaryEntity> = emptyList(),
        val contextCheckpoints: List<ContextCheckpointEntity> = emptyList(),
        val dailyStates: List<DailyStateEntity> = emptyList(),
        val compiledSections: List<CompiledSectionEntity> = emptyList(),
        val scopedCompiledSections: List<ScopedCompiledSectionEntity> = emptyList(),
        val facts: List<FactEntity> = emptyList(),
        // ── v3 新增: MuseDb 扩展表 ──
        val assistants: List<AssistantEntity> = emptyList(),
        val assistantRoleRevisions: List<AssistantRoleRevision> = emptyList(),
        val lorebooks: List<LorebookEntity> = emptyList(),
        val skills: List<SkillEntity> = emptyList(),
        val artifacts: List<ArtifactEntity> = emptyList(),
        val quickMessages: List<QuickMessageEntity> = emptyList(),
        val promptInjections: List<PromptInjectionEntity> = emptyList(),
        val folders: List<FolderEntity> = emptyList(),
        val groupChats: List<GroupChatEntity> = emptyList(),
        val groupChatMessages: List<GroupChatMessageEntity> = emptyList(),
        val scheduledTasks: List<ScheduledTaskEntity> = emptyList(),
        val scheduledTaskExecutions: List<ScheduledTaskExecutionEntity> = emptyList(),
        val scheduledTaskCreations: List<ScheduledTaskCreationEntity> = emptyList(),
        val knowledgeDocs: List<KnowledgeDocEntity> = emptyList(),
        val knowledgeStudyTopics: List<KnowledgeStudyTopicEntity> = emptyList(),
        val knowledgeChunks: List<KnowledgeChunkEntity> = emptyList(),
        val experiences: List<ExperienceEntity> = emptyList(),
        val milestones: List<MilestoneEntity> = emptyList(),
        val agentMessages: List<AgentMessageEntity> = emptyList(),
        // ── P0-10: 此前缺失的实体(换机恢复丢数据)──
        val quickNotes: List<io.zer0.muse.data.quicknote.QuickNoteEntity> = emptyList(),
        val worldBookEntries: List<io.zer0.muse.worldbook.WorldBookEntryEntity> = emptyList(),
        val conversationEvents: List<ConversationEventEntity> = emptyList(),
        val conversationTurns: List<ConversationTurnEntity> = emptyList(),
        val conversationCommandReceipts: List<io.zer0.muse.data.conversation.ConversationCommandReceiptEntity> = emptyList(),
        val conversationSelections: List<io.zer0.muse.data.conversation.ConversationSelectionEntity> = emptyList(),
        val conversationDisplaySlots: List<io.zer0.muse.data.conversation.ConversationDisplaySlotEntity> = emptyList(),
        val messageParts: List<MessagePartEntity> = emptyList(),
        val messageOutboxes: List<MessageOutboxEntity> = emptyList(),
        // P0-10: 子助手分库事实(facts_<id>.db)— assistantId → facts
        val scopedFacts: Map<String, List<FactEntity>> = emptyMap(),
        // P0-10: 其余此前缺失的用户数据实体(换机恢复丢数据)
        val translateHistories: List<TranslateHistoryEntity> = emptyList(),
        val knowledgeBases: List<KnowledgeBaseEntity> = emptyList(),
        // v2.4.6: 知识库文件夹(含空文件夹) — 用户数据,随备份迁移
        val knowledgeFolders: List<io.zer0.muse.data.knowledge.KnowledgeFolderEntity> = emptyList(),
        val subagentThreads: List<SubagentThreadEntity> = emptyList(),
        val toolRounds: List<ToolRoundEntity> = emptyList(),
        val sessionBranchHeads: List<SessionBranchHeadEntity> = emptyList(),
        /** v2.6.7（P1-1）: 角色关系状态 — 用户资产，换机必须保留。 */
        val assistantRelationships: List<io.zer0.muse.data.relationship.AssistantRelationshipEntity> = emptyList(),
        /** v2.6.7: 会话待办 — 用户资产（"我记下了"不能换机就丢）。 */
        val sessionTodos: List<io.zer0.muse.data.todo.SessionTodoEntity> = emptyList(),
        /**
         * v2.6.9: 牵挂账本 —— 助手记着「以后要问他的事」。
         *
         * 这是主动消息的燃料，也是这个助手与这个用户之间关系的具体内容。
         * 不备份等于换机后它把你说过的事全忘光，而那正是它显得像人的部分。
         */
        val pendingThoughts: List<io.zer0.muse.data.proactive.PendingThoughtEntity> = emptyList(),
        /** v2.6.9: 结果账 —— 点开/回复/划掉的历史，亲密度是从这里学出来的。 */
        val proactiveOutcomes: List<io.zer0.muse.data.proactive.ProactiveOutcomeEntity> = emptyList(),
        /** v2.6.9: 关系亲密度与主动等级。 */
        val proactiveRelations: List<io.zer0.muse.data.proactive.ProactiveRelationEntity> = emptyList(),
        /** backlog 的待派发账本；恢复时废弃旧 claim lease。 */
        val proactiveBacklogDispatches: List<io.zer0.muse.data.proactive.ProactiveBacklogDispatchEntity> = emptyList(),
        /** backlog 的全局最早派发时间。 */
        val proactiveBacklogSchedule: List<io.zer0.muse.data.proactive.ProactiveBacklogScheduleEntity> = emptyList(),
        /** v2.6.21: 单个会话的主动消息静音偏好。 */
        val sessionProactivePreferences: List<io.zer0.muse.proactive.SessionProactivePreferenceEntity> = emptyList(),
        /** AgentBot: 任务、运行、审批、事件与发布状态，恢复后由启动对账处理旧 lease。 */
        val botBindings: List<io.zer0.muse.data.agentbot.BotBindingEntity> = emptyList(),
        val botTasks: List<io.zer0.muse.data.agentbot.BotTaskEntity> = emptyList(),
        val botTaskRuns: List<io.zer0.muse.data.agentbot.TaskRunEntity> = emptyList(),
        val botTaskSteps: List<io.zer0.muse.data.agentbot.TaskStepEntity> = emptyList(),
        val botEvents: List<io.zer0.muse.data.agentbot.BotEventEntity> = emptyList(),
        val botApprovals: List<io.zer0.muse.data.agentbot.ApprovalRequestEntity> = emptyList(),
        val botPublications: List<io.zer0.muse.data.agentbot.PublicationOutboxEntity> = emptyList(),
        val botAnnotations: List<io.zer0.muse.data.agentbot.BotAnnotationEntity> = emptyList(),
        val botMessageCards: List<io.zer0.muse.data.agentbot.BotMessageCardEntity> = emptyList(),
        val botRoutines: List<io.zer0.muse.data.agentbot.BotRoutineEntity> = emptyList(),
        val routineWorkflows: List<io.zer0.muse.data.agentbot.RoutineWorkflowRun> = emptyList(),
        /** v2.7.x: 帮你跟进（Watcher）—— 换机后仍要盯住同一件事。 */
        val agentWatchers: List<io.zer0.muse.data.agentbot.AgentWatcherEntity> = emptyList(),
        /** v2.7.x: 长期目标（Goal）—— 里程碑与进度是用户资产。 */
        val agentGoals: List<io.zer0.muse.data.agentbot.AgentGoalEntity> = emptyList(),
        /** Linux 轻量云电脑节点；includeSecrets=false 时两个凭据列为空。 */
        val remoteComputeNodes: List<RemoteComputeNodeEntity> = emptyList(),
        /**
         * v2.7.x(E2): 术语表 —— 用户确认过的黑话与新词。

         * 词本身可以从历史消息里重抽，"这条我确认过"不能。不接备份等于
         * 换机后助手把用户的既定说法全忘掉，而那正是术语这个功能的全部价值。
         */
        val sessionTerms: List<io.zer0.muse.data.terms.SessionTermEntity> = emptyList(),
        val groupChatMemories: List<GroupChatMemoryEntity> = emptyList(),
        /**
         * v2.6.8: 卡片实体（`card_entities`）。
         *
         * 卡片停靠后即离开消息流，消息里只剩一条占位条；不备份这一表，换机后
         * 所有停靠卡与悬浮卡永久丢失，且无法从消息重建（消息只存了一个 cardId 引用）。
         * 线格式用 [CardEntityRecord]，与 Room 实体解耦，理由见该类的说明。
         */
        val cardEntities: List<CardEntityRecord> = emptyList(),
        /**
         * Media Studio 生成记录与资产行，换机不丢收藏与提示词。
         *
         * 只带行不带文件本体：图片/视频文件走 [BackupBinaryFiles] 的 `media_studio/` 前缀，
         * 受单文件与目录容量上限约束。文件被裁掉时 [io.zer0.muse.data.media.MediaGenAssetEntity.remoteUrl]
         * 仍是原始远程地址，行还在就能重新取回。
         */
        val mediaGenTasks: List<io.zer0.muse.data.media.MediaGenTaskEntity> = emptyList(),
        val mediaGenAssets: List<io.zer0.muse.data.media.MediaGenAssetEntity> = emptyList(),
        // ── v3 新增: DataStore 设置快照 ──
        val settingsSnapshot: Map<String, String> = emptyMap(),
        // ── v4 新增: 文件型存储快照(文件名 → 内容)──
        // 覆盖渠道/连接器/批注/收件箱/插件注册表与配置;凭据字段本身已是密文。
        val fileStores: Map<String, String> = emptyMap(),
        // ── v4.1 新增: 目录型文件快照(相对 filesDir 的路径 → Base64 内容)──
        // 覆盖 note_attachments/(笔记附件)与 avatar/(头像私有副本);
        // 这两类此前完全不进备份,恢复后引用全失效。见 [BackupBinaryFiles]。
        // 旧备份无此字段时反序列化为空 map,恢复照常;新备份被旧版本读取时该字段被忽略。
        val binaryFiles: Map<String, String> = emptyMap(),
        /**
         * R9: 知识库 V2 便携备份（完整 revision/目录/绑定/legacy chunks）。
         * 旧备份无此字段时为 null，恢复照常；新备份被旧版本读取时该字段被忽略。
         */
        val knowledgeV2Portable: io.zer0.muse.knowledge.backup.KnowledgePortableBackup? = null,
        val includesUserInbox: Boolean = false,
    )

    /** 空备份保护需要覆盖所有导出表,不能只检查 sessions/messages。 */
    private fun Backup.hasAnyData(): Boolean = sessions.isNotEmpty() || messages.isNotEmpty() || sessionSummaries.isNotEmpty() ||
        contextCheckpoints.isNotEmpty() ||
        dailyStates.isNotEmpty() || compiledSections.isNotEmpty() || scopedCompiledSections.isNotEmpty() ||
        facts.isNotEmpty() || assistants.isNotEmpty() || assistantRoleRevisions.isNotEmpty() || lorebooks.isNotEmpty() || skills.isNotEmpty() ||
        artifacts.isNotEmpty() || quickMessages.isNotEmpty() || promptInjections.isNotEmpty() ||
        folders.isNotEmpty() || groupChats.isNotEmpty() || groupChatMessages.isNotEmpty() ||
        scheduledTasks.isNotEmpty() || scheduledTaskExecutions.isNotEmpty() || scheduledTaskCreations.isNotEmpty() ||
        knowledgeDocs.isNotEmpty() || knowledgeStudyTopics.isNotEmpty() ||
        knowledgeChunks.isNotEmpty() || experiences.isNotEmpty() || milestones.isNotEmpty() ||
        agentMessages.isNotEmpty() || quickNotes.isNotEmpty() || worldBookEntries.isNotEmpty() ||
        conversationEvents.isNotEmpty() || conversationTurns.isNotEmpty() ||
        conversationCommandReceipts.isNotEmpty() || conversationSelections.isNotEmpty() ||
        conversationDisplaySlots.isNotEmpty() || messageParts.isNotEmpty() ||
        messageOutboxes.isNotEmpty() || scopedFacts.isNotEmpty() ||
        translateHistories.isNotEmpty() || knowledgeBases.isNotEmpty() || knowledgeFolders.isNotEmpty() ||
        subagentThreads.isNotEmpty() ||
        toolRounds.isNotEmpty() || sessionBranchHeads.isNotEmpty() || assistantRelationships.isNotEmpty() ||
        sessionTodos.isNotEmpty() ||
        pendingThoughts.isNotEmpty() || proactiveOutcomes.isNotEmpty() || proactiveRelations.isNotEmpty() ||
        proactiveBacklogDispatches.isNotEmpty() || proactiveBacklogSchedule.isNotEmpty() ||
        sessionProactivePreferences.isNotEmpty() || sessionTerms.isNotEmpty() ||
        botBindings.isNotEmpty() || botTasks.isNotEmpty() || botTaskRuns.isNotEmpty() ||
        botTaskSteps.isNotEmpty() || botEvents.isNotEmpty() || botApprovals.isNotEmpty() ||
        botPublications.isNotEmpty() || botAnnotations.isNotEmpty() ||
        botMessageCards.isNotEmpty() || botRoutines.isNotEmpty() ||
        agentWatchers.isNotEmpty() || agentGoals.isNotEmpty() ||
        remoteComputeNodes.isNotEmpty() ||
        groupChatMemories.isNotEmpty() ||
        cardEntities.isNotEmpty() ||
        mediaGenTasks.isNotEmpty() || mediaGenAssets.isNotEmpty() ||
        settingsSnapshot.isNotEmpty() || fileStores.isNotEmpty() || binaryFiles.isNotEmpty() ||
        knowledgeV2Portable?.docs?.isNotEmpty() == true

    private fun Backup.isLegacyProviderSettingsOnly(): Boolean =
        version == 3 && KEY_PROVIDERS_SETTING in settingsSnapshot && knowledgeV2Portable == null && routineWorkflows.isEmpty() &&
            !copy(settingsSnapshot = emptyMap()).hasAnyData()

    /**
     * 导出全部会话 + 消息 + memory 数据到指定 URI。
     * @return 导出的会话数 + 消息数(用于 UI 提示)
     */
    suspend fun export(context: Context, uri: Uri, includeSecrets: Boolean = false): Pair<Int, Int> {
        // P0-1: 密码失效(Keystore 丢失)时拒绝降级为明文导出,提示重新设置而非静默明文写盘
        requireBackupPasswordAvailable(context)
        withContext(Dispatchers.IO) { ArchivePrivacy.requireReplaceable(context.filesDir) }
        val cutoff = sessionRepository.trashRetentionCutoff()
        val backup = buildBackup(includeSecrets, cutoff)
        val text = json.encodeToString(Backup.serializer(), backup)
        // F-28: 本地导出在配置了备份密码时使用与云备份相同的加密格式(MENC),兑现
        // "备份文件加密,只有你的密码能解开"的产品承诺;未配置密码时保持明文兼容旧流程。
        val password = settings.cloudBackupConfigFlow.first().backupPassword
        withContext(Dispatchers.IO) {
            if (password.isEmpty()) {
                check(!includeSecrets) { "导出凭据需要设置备份密码。" }
                ArchivePrivacy.requireSafe(json.parseToJsonElement(text), protectedOutput = false)
            }
            val data = text.toByteArray(Charsets.UTF_8)
            check(text.lineSequence().all { it.length <= MAX_PORTABLE_LINE_CHARS } && withinConfigurableLimit(data.size.toLong(), 0)) {
                "单 JSON 文件超出恢复限制，请改用流式备份。"
            }
            val payload = if (password.isNotEmpty()) BackupCrypto.encrypt(data, password) else data
            check(withinConfigurableLimit(payload.size.toLong(), 0)) { "文件超出恢复限制，请改用流式备份。" }
            payload.inputStream().use { publishArchive(context, uri, it) }
        }
        sessionRepository.purgeOldDeletedSessions(cutoff)
        return backup.sessions.size to backup.messages.size
    }

    /**
     * 从指定 URI 导入备份。
     *
     * [mode] 决定语义：
     * - [BackupImportMode.OVERWRITE]：清空三库全部表 → 写入备份（既有行为，逐字节不变）。
     * - [BackupImportMode.MERGE]：只把对话记录换新 id 后并入本机，不动助手/设置/记忆（详见 [BackupMergeImporter]）。
     * @param backupPassword B-8: 导入加密备份时的用户输入密码;为空时回退到云端备份配置中的密码。
     * @return 导入的会话数 + 消息数
     */
    suspend fun import(
        context: Context,
        uri: Uri,
        backupPassword: String? = null,
        mode: BackupImportMode = BackupImportMode.OVERWRITE,
    ): Pair<Int, Int> = withContext(Dispatchers.IO) {
        val imported = withBackupImportWriteGate(context) {
            val rawInput = context.contentResolver.openInputStream(uri)
                ?: error(context.getString(R.string.backup_cannot_read, uri))
            withPortableBackupReader(context, rawInput, backupPassword) { reader, _ ->
                importReader(context, reader, mode)
            }
        }
        runAfterRestoreRecovery(mode)
        imported
    }

    internal suspend fun prepareImport(context: Context, uri: Uri, password: String?): PreparedBackupImport =
        prepareBackupFile(context.cacheDir) { file ->
            val input = context.contentResolver.openInputStream(uri)
                ?: error(context.getString(R.string.backup_cannot_read, uri))
            val scratch = BackupScratch(file)
            var archiveBytes = 0L
            input.use { source ->
                scratch.write { output ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    val bounded = BoundedBackupInput(source)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = bounded.read(buffer)
                        if (count < 0) break
                        check(context.cacheDir.usableSpace >= BACKUP_FREE_SPACE_RESERVE + count) { "备份缓存空间不足" }
                        output.write(buffer, 0, count)
                        archiveBytes += count
                    }
                }
            }
            withPortableBackupReader(context, scratch.input(), password) { reader, resolvedPassword ->
                PreparedBackupImport(file, readImportPreview(context, reader).copy(archiveBytes = archiveBytes), resolvedPassword, scratch)
            }
        }

    internal suspend fun deleteCloudArchive(expected: CloudBackupConfig, fileName: String): Boolean {
        if (!CloudBackupService.isArchiveName(fileName)) return false
        val config = settings.cloudBackupConfigFlow.first()
        if (expected.operationConfig() != config.operationConfig()) return false
        return cloudBackupService.deleteBackup(expected, fileName)
    }

    internal suspend fun prepareCloudImport(fileName: String?, expected: CloudBackupConfig? = null): PreparedBackupImport =
        prepareBackupFile(context.cacheDir) { file ->
            val config = settings.cloudBackupConfigFlow.first()
            check(expected == null || config.operationConfig() == expected.operationConfig())
            check(cloudBackupService.downloadBackupTo(config, fileName, file)) { "Cloud backup could not be downloaded" }
            val archiveBytes = file.length()
            val archiveDigest = Hashing.sha256Hex(file)
            file.inputStream().buffered().use { input ->
                val password = config.backupPassword.takeIf { BackupCrypto.isEncrypted(readBackupHeader(input)) }
                BoundedBackupInput(openCloudBackup(input, config)).backupReader().use { reader ->
                    PreparedBackupImport(file, readImportPreview(context, reader).copy(archiveBytes = archiveBytes), password) {
                        val matches = withCloudBackupFile { checked ->
                            config.operationConfig() == settings.cloudBackupConfigFlow.first().operationConfig() &&
                                cloudBackupService.downloadBackupTo(config, fileName, checked) &&
                                matchesStandardBackupCopy(checked, archiveBytes, archiveDigest) &&
                                config.operationConfig() == settings.cloudBackupConfigFlow.first().operationConfig()
                        }
                        if (!matches) throw BackupRestoreChanged()
                    }
                }
            }
        }

    internal suspend fun deviceBackupVault(): DeviceBackupVault = deviceBackupVault(settings.cloudBackupConfigFlow.first())

    private suspend fun deviceBackupVault(config: CloudBackupConfig): DeviceBackupVault = withContext(Dispatchers.IO) {
        val publication = requireNotNull(cloudBackupService.deviceBackupPublication(config)) { "Cloud backup is not configured" }
        DeviceBackupVault(deviceStateDirectory(context.noBackupFilesDir, config), publication, config, AndroidDeviceBackupIdentity::open)
    }

    internal suspend fun usesDeviceBackups(config: CloudBackupConfig): Boolean = withContext(Dispatchers.IO) {
        if (!config.isConfigured) return@withContext false
        val directory = deviceStateDirectory(context.noBackupFilesDir, config)
        File(directory, "checkpoint.json").exists() || File(directory, "pending.json").exists()
    }

    internal suspend fun prepareDeviceBackup(vault: DeviceBackupVault, kit: DeviceBackupRecoveryKit, includeSecrets: Boolean): String =
        vault.prepareNewVault(kit) { writeDeviceBackupArchive(it, includeSecrets) }

    internal suspend fun prepareDeviceBackup(vault: DeviceBackupVault, change: DeviceBackupAccessChange, includeSecrets: Boolean): String =
        vault.prepareChange(change) { writeDeviceBackupArchive(it, includeSecrets) }

    private suspend fun writeDeviceBackupArchive(output: OutputStream, includeSecrets: Boolean) {
        val writer = output.bufferedWriter(Charsets.UTF_8)
        writeNdJson(writer, includeSecrets, protectedOutput = true)
        writer.flush()
    }

    internal suspend fun checkDeviceTarget(vault: DeviceBackupVault) {
        check(vault.target?.operationConfig() == settings.cloudBackupConfigFlow.first().operationConfig())
    }

    internal suspend fun prepareDeviceCloudImport(vault: DeviceBackupVault, kit: DeviceBackupRecoveryKit? = null): PreparedBackupImport =
        prepareBackupFile(context.cacheDir) { file ->
            checkDeviceTarget(vault)
            val password = vault.downloadForRestore(file, kit)
            val digest = Hashing.sha256Hex(file)
            withPortableBackupReader(context, file.inputStream(), password) { reader, resolvedPassword ->
                PreparedBackupImport(file, readImportPreview(context, reader).copy(archiveBytes = file.length()), resolvedPassword) {
                    checkDeviceTarget(vault)
                    vault.requireRestoreAccess(digest, kit)
                }
            }
        }

    private suspend fun prepareBackupFile(cacheDir: File, stage: suspend (File) -> PreparedBackupImport): PreparedBackupImport {
        var staged: File? = null
        try {
            val prepared = withContext(Dispatchers.IO) {
                val file = BackupPreviewFiles.create(cacheDir)
                staged = file
                stage(file)
            }
            currentCoroutineContext().ensureActive()
            staged = null
            return prepared
        } finally {
            staged?.let(::deletePreparedBackupFile)
        }
    }

    internal suspend fun inspectSelectiveRestore(prepared: PreparedBackupImport): Map<SelectiveBackupCategory, BackupCategoryDifference> =
        withContext(Dispatchers.IO) {
            val file = prepared.previewFile()
            withPortableBackupReader(context, prepared.open(file), prepared.password) { reader, _ ->
                val firstLine = readBackupFirstLine(context, reader)
                withValidatedPortableBackup(firstLine, backupLines(reader)) { manifest, records ->
                    val contentTypes = SelectiveBackupCategory.entries.filter { category ->
                        category !in setOf(SelectiveBackupCategory.CHATS, SelectiveBackupCategory.NOTES) &&
                            category.recordTypes.any { (manifest.counts[ndjsonTypeToMetaKey.getValue(it)] ?: 0) > 0 }
                    }.toSet()
                    SelectiveBackupRestore(db).preview(records) +
                        ScopedBackupContent(db, factDb, settings).preview(records, contentTypes)
                }
            }
        }

    internal suspend fun importPrepared(context: Context, prepared: PreparedBackupImport, mode: BackupImportMode): Pair<Int, Int> =
        importPrepared(context, prepared, BackupRestoreChoice(mode))

    internal suspend fun importPrepared(
        context: Context,
        prepared: PreparedBackupImport,
        choice: BackupRestoreChoice,
    ): Pair<Int, Int> {
        val progress = currentCoroutineContext()[RestoreProgress]
        progress?.report(0)
        val file = prepared.claimFile()
        val mode = choice.mode
        try {
            require(!prepared.preview.isLegacy || mode == BackupImportMode.OVERWRITE) {
                context.getString(R.string.settings_backup_merge_unsupported)
            }
            return withContext(Dispatchers.IO) {
                if (choice.selective == null) prepared.validateAccess()
                val imported = withBackupImportWriteGate(context) {
                    withPortableBackupReader(context, prepared.open(file), prepared.password) { reader, _ ->
                        val selection = choice.selective
                        if (selection == null) {
                            require(!prepared.preview.selectiveOnly) { "Scoped backup requires a restore selection" }
                            importReader(context, reader, mode)
                        } else {
                            require(mode == BackupImportMode.MERGE && !prepared.preview.isLegacy)
                            val firstLine = readBackupFirstLine(context, reader)
                            withValidatedPortableBackup(firstLine, backupLines(reader)) { _, records ->
                                prepared.validateAccess()
                                val summary = ScopedBackupContent(db, factDb, settings).restore(records, selection) { title ->
                                    context.getString(R.string.ui107_backup_copy_title, title)
                                }
                                lastImportSummary = summary
                                summary.sessions to summary.messages
                            }
                        }
                    }
                }
                if (choice.selective == null) {
                    runAfterRestoreRecovery(mode)
                } else {
                    resultOf { io.zer0.muse.widget.MuseWidgetRefresher.refreshAll(context) }
                        .onError { _, error -> Logger.w("BackupService", "Could not refresh widgets after scoped restore", error) }
                }
                progress?.report(100)
                imported
            }
        } finally {
            deletePreparedBackupFile(file)
        }
    }

    private suspend fun <T> withPortableBackupReader(
        context: Context,
        input: InputStream,
        backupPassword: String?,
        read: suspend (BackupLineReader, String?) -> T,
    ): T = BoundedBackupInput(input).buffered().use { buffered ->
        val header = readBackupHeader(buffered)
        when {
            BackupCrypto.isEncrypted(header) -> {
                val password = backupPassword?.takeIf { it.isNotEmpty() }
                    ?: settings.cloudBackupConfigFlow.first().backupPassword
                if (password.isEmpty()) {
                    throw BackupPasswordRequired(context.getString(R.string.backup_encrypted_need_password))
                }
                BoundedBackupInput(decryptBackup(buffered, header, password)).backupReader().use { read(it, password) }
            }
            header.size >= 4 && header[0] == 'P'.code.toByte() && header[1] == 'K'.code.toByte() -> {
                ZipInputStream(buffered).use { zip ->
                    val expanded = BoundedBackupInput(zip)
                    val discard = ByteArray(DEFAULT_BUFFER_SIZE)
                    var entry = zip.nextEntry
                    while (entry != null && (entry.isDirectory || !isBackupEntry(entry.name))) {
                        while (expanded.read(discard) >= 0) currentCoroutineContext().ensureActive()
                        entry = zip.nextEntry
                    }
                    checkNotNull(entry) { context.getString(R.string.backup_format_unrecognized) }
                    expanded.backupReader().use { read(it, null) }
                }
            }
            else -> buffered.backupReader().use { read(it, null) }
        }
    }

    private suspend fun readImportPreview(context: Context, reader: BackupLineReader): PortableBackupPreview {
        val firstLine = readBackupFirstLine(context, reader)
        val meta = readBackupMeta(firstLine)
        if (meta != null) {
            val records = backupLines(reader)
            val manifest = BackupStreamFiles.Staging(context.cacheDir, context.filesDir).use { staged ->
                validatePortableRecords(firstLine, records, staged)
            }
            val selective = isSelectiveBackupVersion(manifest.version)
            val counts = if (selective) manifest.counts else manifest.counts + backupDeclaredCounts(meta, QUICK_TASK_COUNT_KEYS)
            return PortableBackupPreview(
                exportedAt = (meta["exportedAt"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull(),
                counts = counts.toBackupImportSummary(),
                isLegacy = false,
                hasSettings = (counts["settings"] ?: 0) > 0,
                selectiveOnly = selective,
            )
        }
        val backup = readLegacyBackup(context, reader, firstLine)
        return PortableBackupPreview(
            exportedAt = backup.exportedAt,
            counts = backup.toImportSummary(),
            isLegacy = true,
            hasSettings = backup.settingsSnapshot.isNotEmpty(),
            settingsOnly = backup.isLegacyProviderSettingsOnly(),
        )
    }

    private fun readBackupFirstLine(context: Context, reader: BackupLineReader): String =
        generateSequence { reader.readLine() }.firstOrNull { it.isNotBlank() }
            ?: error(context.getString(R.string.backup_format_unrecognized))

    private fun readBackupMeta(firstLine: String): JsonObject? =
        resultOf { json.decodeFromString(JsonObject.serializer(), firstLine) }.getOrNull()
            ?.takeIf { (it["type"] as? JsonPrimitive)?.content == "meta" }

    private fun readBackupHeader(input: BufferedInputStream): ByteArray {
        val header = ByteArray(5)
        input.mark(header.size)
        var read = 0
        while (read < header.size) {
            val count = input.read(header, read, header.size - read)
            if (count < 0) break
            read += count
        }
        input.reset()
        return header.copyOf(read)
    }

    private fun decryptBackup(input: BufferedInputStream, header: ByteArray, password: String): InputStream {
        val version = header.getOrNull(4)?.toInt()
        if (version == FramedBackupCrypto.VERSION) {
            java.io.DataInputStream(input).readFully(ByteArray(header.size))
            return FramedBackupCrypto.decryptingStream(input, password)
        }
        require(version == 1) { "Unsupported encrypted backup version" }
        val bytes = ByteArrayOutputStream()
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            val total = bytes.size().toLong() + count
            check(total <= singleJsonMaxBytes) { singleJsonTooLargeConfiguredMessage(total) }
            bytes.write(buffer, 0, count)
        }
        return BackupCrypto.decrypt(bytes.toByteArray(), password).inputStream()
    }

    /** 识别本地备份 ZIP 中可能承载全量数据的 JSON/NDJSON 文件。 */
    private fun isBackupEntry(name: String): Boolean {
        val lower = name.lowercase()
        val fileName = lower.substringAfterLast('/')
        // ZIP 常带 manifest/metadata 文件,这些文件不是 Muse 全量备份正文。
        if (fileName.startsWith("manifest.") || fileName.startsWith("metadata.") || fileName == "index.json") {
            return false
        }
        return lower.endsWith(".json") || lower.endsWith(".ndjson") || lower.contains("backup")
    }

    private suspend fun importReader(context: Context, reader: BackupLineReader): Pair<Int, Int> =
        importReader(context, reader, BackupImportMode.OVERWRITE)

    /**
     * 从已定位到正文开头的 reader 导入单 JSON 或 NDJSON。
     *
     * [mode] 只影响 NDJSON 正文（当前导出格式）；单 JSON 旧备份一律按覆盖处理，
     * 因为它没有可安全重映射的引用关系，强行合并会产生悬空外键。
     */
    private suspend fun importReader(context: Context, reader: BackupLineReader, mode: BackupImportMode): Pair<Int, Int> {
        reader.use { source ->
            val firstLine = readBackupFirstLine(context, source)
            if (readBackupMeta(firstLine) != null) {
                val imported = importPortableRecords(sequenceOf(firstLine) + backupLines(source), mode)
                warmUpRoomAfterImport()
                return imported
            }
            if (mode == BackupImportMode.MERGE) {
                // 旧单 JSON 备份没有可安全重映射的引用关系，合并会造悬空外键，
                // 因此明确拒绝而不是静默退化成覆盖（静默覆盖会删掉用户全部数据）。
                error(context.getString(R.string.settings_backup_merge_unsupported))
            }
            val backup = readLegacyBackup(context, source, firstLine)
            lastImportSummary = backup.toImportSummary()
            val imported = applyBackup(backup)
            if (!backup.isLegacyProviderSettingsOnly()) warmUpRoomAfterImport()
            return imported
        }
    }

    internal suspend fun importPortableRecords(lines: Sequence<String>, mode: BackupImportMode): Pair<Int, Int> {
        val iterator = lines.iterator()
        val firstLine = if (iterator.hasNext()) iterator.next() else error("备份文件为空")
        return withValidatedPortableBackup(firstLine, iterator.asSequence()) { validated, file ->
            require(!isSelectiveBackupVersion(validated.version)) { "Scoped backup requires a restore selection" }
            if (mode == BackupImportMode.MERGE) {
                applyNdJsonMerge(file)
            } else {
                applyNdJsonStreamingWithImageCleanup(file, validated.version)
            }
        }
    }

    private suspend fun backupLines(reader: BackupLineReader): Sequence<String> {
        val coroutine = currentCoroutineContext()
        return generateSequence {
            coroutine.ensureActive()
            reader.readLine()
        }
    }

    private suspend fun <T> withValidatedPortableBackup(
        firstLine: String,
        records: Sequence<String>,
        allowEmpty: Boolean = false,
        apply: suspend (PortableBackupManifest, File) -> T,
    ): T {
        val file = File.createTempFile("portable-restore-", ".ndjson", context.cacheDir)
        try {
            val scratch = BackupScratch(file)
            val progress = currentCoroutineContext()[RestoreProgress]?.takeUnless { allowEmpty }
            progress?.expected = readPortableManifest(decodeBackupRecord(firstLine)).counts.values.sumOf { it.toLong() }
            var validatedLines = 0L
            val manifest = scratch.writeText { writer ->
                BackupStreamFiles.Staging(context.cacheDir, context.filesDir).use { staged ->
                    validatePortableRecords(firstLine, records, staged, allowEmpty) { line ->
                        progress?.part(++validatedLines, 0, 34)
                        check(context.cacheDir.usableSpace >= BACKUP_FREE_SPACE_RESERVE) { "备份缓存空间不足" }
                        writer.write(line)
                        writer.newLine()
                    }
                }
            }
            progress?.expected = validatedLines
            progress?.report(35)
            return scratch.consume { apply(manifest, it) }
        } finally {
            if (!file.delete()) Logger.w("BackupService", "无法清除备份预检临时文件")
        }
    }

    private fun readLegacyBackup(context: Context, reader: BackupLineReader, firstLine: String): Backup {
        val text = readSingleJsonWithLimit(reader, firstLine)
        val backup = resultOf { json.decodeFromString(Backup.serializer(), text) }
            .onError { _, error -> Logger.w("BackupService", "单 JSON 备份解析失败: ${error?.javaClass?.simpleName}") }
            .getOrNull()
            ?: error(context.getString(R.string.backup_format_unrecognized))
        check(backup.hasAnyData()) { "空备份文件,已拒绝导入" }
        require(backup.version in 1..5) { "不支持的单 JSON 备份版本：${backup.version}" }
        backup.fileStores[PERSONA_BACKUP_RECORD]?.let(::validatePersonaBackup)
        return backup
    }

    private fun Backup.toImportSummary(): BackupImportSummary {
        val quickTasks = fileStores[QUICK_TASK_RECORD]?.let(io.zer0.muse.quicktask.QuickTaskStore::decodeSnapshot)
        return BackupImportSummary(
            sessions = sessions.size,
            messages = messages.size,
            assistants = assistants.size,
            knowledgeDocs = knowledgeDocs.size,
            scheduledTasks = scheduledTasks.size,
            quickNotes = quickNotes.size,
            groupChats = groupChats.size,
            providersIncluded = settingsSnapshot.containsKey(KEY_PROVIDERS_SETTING),
            mcpServersIncluded = countPortableMcpServers(settingsSnapshot),
            mcpCredentialsOmitted = settingsSnapshot[SettingsSnapshotPolicy.MCP_CREDENTIALS_OMITTED_KEY] == "true",
            settingsKeys = settingsSnapshot.size,
            quickTaskReceipts = quickTasks?.receipts?.size ?: 0,
            quickTaskTemplates = quickTasks?.templates?.size ?: 0,
            quickTaskMaterials = quickTasks?.materials?.size ?: 0,
        )
    }

    /**
     * B-25: 读取单 JSON 备份文本并做体量上限校验。
     *
     * 逐行读入时按 UTF-8 字节累计 [第一行 + 后续行],一旦超过 [MAX_SINGLE_JSON_BACKUP_BYTES]
     * 立即抛 [IllegalArgumentException] 给出明确上限,不再静默读入整份超大文本。
     *
     * @param reader 已消费过 [firstLine] 的 reader(首行在格式识别阶段读出)
     * @param firstLine 已读出的首个非空行(计入体量)
     */
    private fun readSingleJsonWithLimit(reader: BackupLineReader, firstLine: String): String {
        var cumulative = firstLine.toByteArray(Charsets.UTF_8).size.toLong()
        check(withinConfigurableLimit(cumulative, 0L)) {
            singleJsonTooLargeConfiguredMessage(cumulative)
        }
        return buildString {
            appendLine(firstLine)
            while (true) {
                val line = reader.readLine() ?: break
                cumulative += line.toByteArray(Charsets.UTF_8).size.toLong()
                check(withinConfigurableLimit(cumulative, 0L)) {
                    singleJsonTooLargeConfiguredMessage(cumulative)
                }
                appendLine(line)
            }
        }
    }

    /**
     * B-23: 以可配置的 [singleJsonMaxBytes] 为上限判断单 JSON 备份体量是否仍在允许范围内。
     * [MAX_SINGLE_JSON_BACKUP_BYTES] 是向后兼容的默认上限,构造参数可调大以兼容更大合法备份。
     */
    private fun withinConfigurableLimit(cumulativeUtf8Bytes: Long, additionalUtf8Bytes: Long): Boolean =
        cumulativeUtf8Bytes <= singleJsonMaxBytes - additionalUtf8Bytes

    /** B-23: 生成单 JSON 备份超限错误信息,反映实例配置的实际上限(默认 64MB)。 */
    private fun singleJsonTooLargeConfiguredMessage(cumulativeUtf8Bytes: Long): String =
        "单 JSON 备份体量 ${(cumulativeUtf8Bytes + 1024 * 1024 - 1) / (1024 * 1024)}MB 超过上限 " +
            "${singleJsonMaxBytes / (1024 * 1024)}MB,已拒绝导入"

    /**
     * Phase 11.2.2: 流式分片导出(NDJSON 格式)。
     *
     * 解决大数据量(10000+ 消息)一次性 JSON 序列化 OOM 问题。
     * 格式:首行 meta({type:"meta",version,counts...}),后续每行一条记录。
     *
     * @return 导出的会话数 + 消息数
     */
    suspend fun exportStreaming(context: Context, uri: Uri, includeSecrets: Boolean = false): Pair<Int, Int> {
        val report = exportStreamingWithReport(context, uri, includeSecrets)
        return report.sessions to report.messages
    }

    internal fun publishArchive(context: Context, uri: Uri, source: InputStream) {
        if (uri.scheme == "file") {
            io.zer0.muse.data.AtomicFileStore.write(File(requireNotNull(uri.path))) { output -> source.copyTo(output) }
            return
        }
        // SAF CreateDocument supplies a fresh destination. A provider may return an existing document.
        val resolver = context.contentResolver
        check(resolver.openInputStream(uri)?.use { it.read() == -1 } == true) {
            "目标文件已有内容或无法核实，请选择新文件。"
        }
        resolver.openOutputStream(uri, "wt")?.use { source.copyTo(it) }
            ?: error(context.getString(R.string.backup_cannot_write, uri))
    }

    /** 本地 SAF 导出结果；跳过统计不暴露具体路径或资产内容。 */
    data class ExportReport(
        val sessions: Int,
        val messages: Int,
        val skippedBinaryFiles: Int,
        val skippedBinaryBytes: Long,
    )

    /**
     * 本地明文 NDJSON 导出，并返回可能被容量/读取限制跳过的私有文件聚合统计。
     * 云端密码仅保护云备份，不影响此处的用户明文确认导出。
     */
    suspend fun exportStreamingWithReport(context: Context, uri: Uri, includeSecrets: Boolean = false): ExportReport =
        withContext(Dispatchers.IO) {
            check(!includeSecrets) { "导出凭据需要设置备份密码。" }
            val result = publishBackup(BackupScratch(BackupPreviewFiles.create(context.cacheDir)), { publishArchive(context, uri, it) }) { os ->
                BufferedWriter(OutputStreamWriter(os, Charsets.UTF_8)).use { writer ->
                    val wrote = writeNdJson(writer, includeSecrets)
                    writer.flush()
                    Logger.i("BackupService", "流式导出完成: ${wrote.sessions} 会话, ${wrote.messages} 消息")
                    wrote
                }
            }
            result.retentionCutoff?.let { sessionRepository.purgeOldDeletedSessions(it) }
            ExportReport(
                sessions = result.sessions,
                messages = result.messages,
                skippedBinaryFiles = result.skippedBinaryFiles.skippedFiles,
                skippedBinaryBytes = result.skippedBinaryFiles.skippedBytes,
            )
        }

    internal suspend fun estimateBackup(categories: Set<SelectiveBackupCategory>): BackupExportEstimate = withContext(Dispatchers.IO) {
        var bytes = 0L
        val sink = object : java.io.OutputStream() {
            override fun write(value: Int) { bytes++ }
            override fun write(source: ByteArray, offset: Int, length: Int) { bytes += length }
        }
        val summary = sink.bufferedWriter(Charsets.UTF_8).use { output ->
            if (categories.isEmpty()) writeNdJsonSnapshot(output, recoveryPoint = false, estimateOnly = true)
            else writeSelectiveBackup(output, categories, allowEmpty = true)
        }
        BackupExportEstimate(bytes, summary.sessions, summary.messages, summary.quickNotes, summary.scopedEntries)
    }

    internal suspend fun exportSelectedBackup(
        context: Context,
        uri: Uri,
        categories: Set<SelectiveBackupCategory>,
        includeSecrets: Boolean,
        password: String,
    ): ExportReport = withContext(Dispatchers.IO) {
        require(password.isEmpty() || password.isNotBlank()) { "备份密码不能只含空格。" }
        require(!includeSecrets || (categories.isEmpty() && password.length >= 8))
        val summary = publishBackup(BackupScratch(BackupPreviewFiles.create(context.cacheDir)), { publishArchive(context, uri, it) }) { output ->
            val stream = if (password.isEmpty()) output else FramedBackupCrypto.encryptingStream(output, password)
            stream.bufferedWriter(Charsets.UTF_8).use { writer ->
                if (categories.isEmpty()) writeNdJson(writer, includeSecrets, protectedOutput = password.isNotEmpty())
                else writeSelectiveBackup(writer, categories, protectedOutput = password.isNotEmpty())
            }
        }
        summary.retentionCutoff?.let { sessionRepository.purgeOldDeletedSessions(it) }
        ExportReport(summary.sessions, summary.messages, summary.skippedBinaryFiles.skippedFiles, summary.skippedBinaryFiles.skippedBytes)
    }

    private suspend fun writeSelectiveBackup(
        output: BufferedWriter,
        categories: Set<SelectiveBackupCategory>,
        allowEmpty: Boolean = false,
        protectedOutput: Boolean = false,
    ): NdJsonExportSummary {
        require(categories.isNotEmpty())
        val file = BackupPreviewFiles.create(context.cacheDir)
        val coroutine = currentCoroutineContext()
        try {
            val scratch = BackupScratch(file)
            val counts = scratch.writeText { writer ->
                val records = PortableExportRecords(writer, scoped = true, protectedOutput = protectedOutput || allowEmpty) {
                    coroutine.ensureActive()
                    check(context.cacheDir.usableSpace >= BACKUP_FREE_SPACE_RESERVE) { "Backup cache is full" }
                }
                db.withTransaction {
                    if (SelectiveBackupCategory.CHATS in categories) writeSelectableChats(records)
                    if (SelectiveBackupCategory.ASSISTANTS in categories) {
                        records.writeAll("assistant", db.assistantDao().getAll().map { it.portableProfile() }, AssistantEntity.serializer())
                    }
                    if (SelectiveBackupCategory.LIBRARIES in categories) writeScopedLibraries(records)
                    if (SelectiveBackupCategory.NOTES in categories) {
                        forEachBackupIdPage("quick_notes", "id") { ids ->
                            val notes = ids.mapNotNull { db.quickNoteDao().getById(it) }
                                .filter { it.isSelectableNote() }.map { it.portableText() }
                            records.writeAll("quickNote", notes, io.zer0.muse.data.quicknote.QuickNoteEntity.serializer())
                        }
                    }
                }
                if (SelectiveBackupCategory.MEMORY in categories) {
                    factDb.withTransaction {
                        val memories = factDb.factDao().getByScopeAndSpace("main", "default")
                            .filter { it.isScopedMemory() }.map { it.portableMemory() }
                        records.writeAll("fact", memories, FactEntity.serializer())
                    }
                }
                if (SelectiveBackupCategory.PREFERENCES in categories) {
                    val snapshot = settings.exportSettingsSnapshot().portableAppearance()
                    if (snapshot.isNotEmpty()) records.writeAll("settings", listOf(snapshot), scopedPreferencesSerializer)
                }
                records.counts.toMap()
            }
            check(allowEmpty || counts.values.any { it > 0 }) {
                "No records in the selected backup scope"
            }
            check(file.length() <= MAX_PORTABLE_BYTES - 1024) { "Backup exceeds size limit" }
            val meta = buildJsonObject {
                put("type", "meta")
                put("version", SCOPED_CONTENT_BACKUP_VERSION)
                put("exportedAt", System.currentTimeMillis())
                portableRequiredCounts(SCOPED_CONTENT_BACKUP_VERSION).forEach { put(it, counts[it] ?: 0) }
            }
            val digest = BackupRecordDigest()
            fun appendRecord(line: String) {
                digest.add(line)
                output.write(line)
                output.write("\n")
            }
            appendRecord(meta.toString())
            scratch.input().backupReader().use { reader ->
                backupLines(reader).forEach(::appendRecord)
            }
            output.write(buildJsonObject {
                put("type", PORTABLE_TRAILER)
                put("sha256", digest.finish())
            }.toString())
            output.write("\n")
            return NdJsonExportSummary(
                sessions = counts["sessions"] ?: 0,
                messages = counts["messages"] ?: 0,
                facts = 0,
                quickNotes = counts["quickNotes"] ?: 0,
                groupChatMessages = 0,
                skippedBinaryFiles = BackupBinaryFiles.SkipStats(),
                scopedEntries = counts.filterKeys { it !in setOf("sessions", "messages", "quickNotes", "knowledgeBases") }.values.sum(),
            )
        } finally {
            deletePreparedBackupFile(file)
        }
    }

    private suspend fun writeScopedLibraries(records: PortableExportRecords) {
        val libraries = db.knowledgeBaseDao().getAll().associateBy { it.id }
        val written = mutableSetOf<String>()
        forEachBackupIdPage("knowledge_docs", "id") { ids ->
            val docs = db.knowledgeDocDao().getByIds(ids).filter {
                it.kbId in libraries && it.isScopedLibraryText() && db.knowledgeV2Dao().getDoc(it.id) == null
            }
            records.writeAll("knowledgeDoc", docs.map { it.portableLibraryText() }, KnowledgeDocEntity.serializer())
            val newLibraries = docs.map { it.kbId }.distinct().filter(written::add)
            records.writeAll(
                "knowledgeBase", newLibraries.map { libraries.getValue(it).portableLibrary() }, KnowledgeBaseEntity.serializer(),
            )
        }
    }

    private suspend fun writeSelectableChats(records: PortableExportRecords) {
        val sessions = mutableSetOf<String>()
        forEachBackupIdPage("sessions", "id") { ids ->
            val selected = db.sessionDao().getByIds(ids).filter { it.isSelectableHistory() }
            selected.mapTo(sessions) { it.id }
            records.writeAll("session", selected.map { it.portableHistory() }, SessionEntity.serializer())
        }
        forEachBackupIdPage("messages", "id") { ids ->
            val selected = db.messageDao().getByIds(ids)
                .filter { it.sessionId in sessions && it.isSelectableHistory() }
                .map { it.portableHistory(it.scopedImages(File(context.filesDir, "muse_images"))) }
                .filter { it.isSelectableHistory() }
            records.writeAll("message", selected, MessageEntity.serializer())
        }
    }

    /**
     * B-25: NDJSON 全量数据拉取 + 逐行写入的公共实现。
     *
     * 由 [exportStreaming](本地 SAF 文件)与 [exportToCloud](云端字节流)复用。
     * 逐条序列化逐行写出,消息按会话分批拉取,不整份 buildBackup + encodeToString,
     * 避免"Backup 全量对象 + 巨串 + 字节数组"三份内存同时驻留导致的 OOM。
     *
     * @return 各主要表计数(供调用方打印规模诊断日志)
     */
    private suspend fun writeNdJson(
        output: BufferedWriter,
        includeSecrets: Boolean = false,
        protectedOutput: Boolean = false,
    ): NdJsonExportSummary = writeNdJsonSnapshot(output, includeSecrets, recoveryPoint = false, protectedOutput = protectedOutput)

    private suspend fun writeNdJsonSnapshot(
        output: BufferedWriter,
        includeSecrets: Boolean = false,
        recoveryPoint: Boolean,
        estimateOnly: Boolean = false,
        protectedOutput: Boolean = false,
    ): NdJsonExportSummary {
        // 回滚副本逐行保留，对外副本仅在快照中过滤已过保留期的会话。
        val cutoff = if (recoveryPoint) null else sessionRepository.trashRetentionCutoff()
        if (!estimateOnly && !recoveryPoint) {
            ArchivePrivacy.requireReplaceable(context.filesDir)
            prepareGroupAttachments()
        }
        val file = File.createTempFile("portable-backup-", ".ndjson", context.cacheDir)
        try {
            val fileStores = readFileStores()
            val quickTasks = fileStores[QUICK_TASK_RECORD]?.let(io.zer0.muse.quicktask.QuickTaskStore::decodeSnapshot)
            val inboxFiles = quickTasks?.materials.orEmpty().flatMapTo(mutableSetOf()) { it.files.map { file -> file.hash } }
            val exportImages = if (recoveryPoint) null else imageTransfer.Export()
            val settingsSnapshot = settings.exportSettingsSnapshot(includeSecrets)
            val coroutine = currentCoroutineContext()
            val scratch = BackupScratch(file)
            val counts = scratch.writeText { writer ->
                val records = PortableExportRecords(writer, images = exportImages, protectedOutput = protectedOutput || estimateOnly) {
                    coroutine.ensureActive()
                    check(context.cacheDir.usableSpace >= BACKUP_FREE_SPACE_RESERVE) { "备份缓存空间不足" }
                }
                writePortableFileStores(records, fileStores)
                db.withTransaction {
                    if (cutoff != null) records.expiredSessions = db.sessionDao().listIdsDeletedBefore(cutoff).toSet()
                    writePortableMuseRecords(records)
                }
                writePortableMemoryRecords(records)
                writePortableSettingsRecords(records, settingsSnapshot)
                records.counts.toMap()
            }
            val binaryFiles = BackupBinaryFiles.listForStreaming(context.filesDir).filter { (path, _) ->
                includedInboxFile(path, inboxFiles) && exportImages?.include(path) != false
            }
            check(file.length() <= MAX_PORTABLE_BYTES) { "备份内容超过大小限制" }
            val meta = buildJsonObject {
                put("type", "meta")
                put("version", PORTABLE_BACKUP_VERSION)
                put("includesUserInbox", true)
                put("exportedAt", System.currentTimeMillis())
                for (key in ndjsonTypeToMetaKey.values.toSet()) {
                    put(key, if (key == "binaryFiles") binaryFiles.size else counts[key] ?: 0)
                }
                put("quickTaskReceipts", quickTasks?.receipts?.size ?: 0)
                put("quickTaskTemplates", quickTasks?.templates?.size ?: 0)
                put("quickTaskMaterials", quickTasks?.materials?.size ?: 0)
            }

            val digest = BackupRecordDigest()
            var exportedBytes = 0L
            val writer = object : BufferedWriter(output) {
                override fun write(str: String, off: Int, len: Int) {
                    check(off == 0 && len == str.length) { "备份记录必须整行写入" }
                    require(len <= MAX_PORTABLE_LINE_CHARS) { "备份单条记录超过大小限制" }
                    exportedBytes += digest.add(str)
                    check(exportedBytes < MAX_PORTABLE_BYTES - 256) { "备份内容超过大小限制" }
                    super.write(str, off, len)
                }

                override fun newLine() = super.write("\n", 0, 1)
            }
            writer.write(meta.toString())
            writer.newLine()
            scratch.input().backupReader().use { reader ->
                while (true) {
                    coroutine.ensureActive()
                    val line = reader.readLine() ?: break
                    writer.write(line)
                    writer.newLine()
                }
            }
            binaryFiles.forEach { (path, content) -> BackupStreamFiles.write(writer, path, content, protectedOutput || estimateOnly) }
            writer.flush()
            output.write(
                buildJsonObject {
                    put("type", PORTABLE_TRAILER)
                    put("sha256", digest.finish())
                }.toString(),
            )
            output.newLine()
            return NdJsonExportSummary(
                sessions = counts["sessions"] ?: 0,
                messages = counts["messages"] ?: 0,
                facts = counts["facts"] ?: 0,
                quickNotes = counts["quickNotes"] ?: 0,
                groupChatMessages = counts["groupChatMessages"] ?: 0,
                skippedBinaryFiles = BackupBinaryFiles.SkipStats(),
                retentionCutoff = cutoff,
            )
        } finally {
            if (!file.delete()) Logger.w("BackupService", "无法清除便携备份临时文件")
        }
    }

    private fun writePortableFileStores(records: PortableExportRecords, fileStores: Map<String, String>) {
        // Step 2.5: v4 文件型存储(小体积,直接内联写入)
        fileStores.forEach { (name, content) ->
            val line = buildJsonObject {
                put("type", "fileStore")
                put("name", name)
                put("content", content)
            }
            records.write("fileStore", line)
        }
    }

    private suspend fun writePortableMuseRecords(records: PortableExportRecords) {
        forEachBackupIdPage("sessions", "id") { ids ->
            records.writeAll("session", ids.mapNotNull { db.sessionDao().getById(it) }, SessionEntity.serializer())
        }
        forEachBackupIdPage("messages", "id") { ids ->
            records.writeAll("message", db.messageDao().getByIds(ids), MessageEntity.serializer())
        }
        val backlogSnapshot = snapshotBacklogForBackup(System.currentTimeMillis())
        records.writeAll("assistant", db.assistantDao().getAll(), AssistantEntity.serializer())
        records.writeAll("assistantRoleRevision", db.assistantRoleRevisionDao().getAll(), AssistantRoleRevision.serializer())
        records.writeAll("lorebook", db.lorebookDao().getAll(), LorebookEntity.serializer())
        records.writeAll("skill", db.skillDao().getAll(), SkillEntity.serializer())
        records.writeAll("artifact", db.artifactDao().getAll(), ArtifactEntity.serializer())
        records.writeAll("quickMessage", db.quickMessageDao().getAll(), QuickMessageEntity.serializer())
        records.writeAll("promptInjection", db.promptInjectionDao().getAll(), PromptInjectionEntity.serializer())
        records.writeAll("folder", db.folderDao().getAll(), FolderEntity.serializer())
        records.writeAll("groupChat", db.groupChatDao().getAll(), GroupChatEntity.serializer())
        forEachBackupIdPage("group_chat_messages", "id") { ids ->
            records.writeAll(
                "groupChatMessage",
                ids.mapNotNull { db.groupChatMessageDao().getById(it) },
                GroupChatMessageEntity.serializer(),
            )
        }
        records.writeAll("scheduledTask", db.scheduledTaskDao().getAll(), ScheduledTaskEntity.serializer())
        records.writeAll("scheduledTaskExecution", db.scheduledTaskExecutionDao().getAll(), ScheduledTaskExecutionEntity.serializer())
        records.writeAll("scheduledTaskCreation", db.scheduledTaskDao().getAllCreations(), ScheduledTaskCreationEntity.serializer())
        records.writeAll("knowledgeDoc", db.knowledgeDocDao().getAll(), KnowledgeDocEntity.serializer())
        records.writeAll("knowledgeStudyTopic", db.knowledgeStudyTopicDao().getAll(), KnowledgeStudyTopicEntity.serializer())
        forEachBackupIdPage("knowledge_chunks", "id") { ids ->
            records.writeAll("knowledgeChunk", db.knowledgeChunkDao().getByIds(ids), KnowledgeChunkEntity.serializer())
        }
        records.writeAll("experience", db.experienceDao().getAll(), ExperienceEntity.serializer())
        records.writeAll("milestone", db.milestoneDao().getAll(), MilestoneEntity.serializer())
        records.writeAll("agentMessage", db.agentMessageDao().getAll(), AgentMessageEntity.serializer())
        records.writeAll("quickNote", db.quickNoteDao().getAll(), io.zer0.muse.data.quicknote.QuickNoteEntity.serializer())
        records.writeAll("worldBookEntry", db.worldBookDao().getAll(), io.zer0.muse.worldbook.WorldBookEntryEntity.serializer())
        forEachBackupIdPage("conversation_events", "eventId") { ids ->
            records.writeAll(
                "conversationEvent",
                ids.mapNotNull { db.conversationEventDao().getByEventId(it) },
                ConversationEventEntity.serializer(),
            )
        }
        forEachBackupIdPage("conversation_turns", "turnId") { ids ->
            records.writeAll(
                "conversationTurn",
                ids.mapNotNull { db.conversationTurnDao().getById(it) },
                ConversationTurnEntity.serializer(),
            )
        }
        forEachBackupIdPage("message_parts", "messageId") { ids ->
            records.writeAll("messagePart", db.messagePartDao().getByMessages(ids), MessagePartEntity.serializer())
        }
        forEachBackupIdPage("message_outbox", "id") { ids ->
            records.writeAll("messageOutbox", ids.mapNotNull { db.messageOutboxDao().getById(it) }, MessageOutboxEntity.serializer())
        }
        records.writeAll("translateHistory", db.translateHistoryDao().getAll(), TranslateHistoryEntity.serializer())
        records.writeAll("knowledgeBase", db.knowledgeBaseDao().getAll(), KnowledgeBaseEntity.serializer())
        records.writeAll(
            "knowledgeFolder",
            db.knowledgeFolderDao().getAll(),
            io.zer0.muse.data.knowledge.KnowledgeFolderEntity.serializer(),
        )
        val knowledgeV2Portable = io.zer0.muse.knowledge.backup.KnowledgePortableBackupService(
            v2Dao = db.knowledgeV2Dao(),
            folderDao = db.knowledgeFolderV2Dao(),
            jobDao = db.knowledgeJobDao(),
        ).export()
        if (knowledgeV2Portable.docs.isNotEmpty()) {
            val line = buildJsonObject {
                put("type", "knowledgeV2Portable")
                put(
                    "data",
                    json.encodeToJsonElement(
                        io.zer0.muse.knowledge.backup.KnowledgePortableBackup.serializer(),
                        knowledgeV2Portable,
                    ),
                )
            }
            records.write("knowledgeV2Portable", line)
        }
        records.writeAll("subagentThread", db.subagentThreadDao().getAll(), SubagentThreadEntity.serializer())
        records.writeAll("toolRound", db.toolRoundDao().getAll(), ToolRoundEntity.serializer())
        records.writeAll("sessionBranchHead", db.sessionBranchHeadDao().getAll(), SessionBranchHeadEntity.serializer())
        records.writeAll(
            "conversationCommandReceipt",
            db.conversationCommandReceiptDao().getAll(),
            io.zer0.muse.data.conversation.ConversationCommandReceiptEntity.serializer(),
        )
        records.writeAll(
            "conversationSelection",
            db.conversationSelectionDao().getAll(),
            io.zer0.muse.data.conversation.ConversationSelectionEntity.serializer(),
        )
        records.writeAll(
            "conversationDisplaySlot",
            db.conversationDisplaySlotDao().getAll(),
            io.zer0.muse.data.conversation.ConversationDisplaySlotEntity.serializer(),
        )
        records.writeAll("groupChatMemory", db.groupChatMemoryDao().getAll(), GroupChatMemoryEntity.serializer())
        records.writeAll("cardEntity", db.cardEntityDao().getAll().map { it.toRecord() }.inDockOrder(), CardEntityRecord.serializer())
        records.writeAll(
            "mediaGenTask",
            db.mediaGenDao().getAllTasks(),
            io.zer0.muse.data.media.MediaGenTaskEntity.serializer(),
        )
        records.writeAll(
            "mediaGenAsset",
            db.mediaGenDao().getAllAssets(),
            io.zer0.muse.data.media.MediaGenAssetEntity.serializer(),
        )
        records.writeAll(
            "sessionTodo",
            db.sessionTodoDao().getAll(),
            io.zer0.muse.data.todo.SessionTodoEntity.serializer(),
        )
        records.writeAll(
            "pendingThought",
            db.pendingThoughtDao().getAll(),
            io.zer0.muse.data.proactive.PendingThoughtEntity.serializer(),
        )
        records.writeAll(
            "sessionTerm",
            db.sessionTermDao().getAll(),
            io.zer0.muse.data.terms.SessionTermEntity.serializer(),
        )
        records.writeAll(
            "proactiveOutcome",
            db.proactiveOutcomeDao().getAll(),
            io.zer0.muse.data.proactive.ProactiveOutcomeEntity.serializer(),
        )
        records.writeAll(
            "proactiveRelation",
            db.proactiveRelationDao().getAll(),
            io.zer0.muse.data.proactive.ProactiveRelationEntity.serializer(),
        )
        records.writeAll(
            "proactiveBacklogDispatch",
            backlogSnapshot.dispatches,
            io.zer0.muse.data.proactive.ProactiveBacklogDispatchEntity.serializer(),
        )
        records.writeAll(
            "proactiveBacklogSchedule",
            backlogSnapshot.schedule,
            io.zer0.muse.data.proactive.ProactiveBacklogScheduleEntity.serializer(),
        )
        records.writeAll(
            "sessionProactivePreference",
            db.sessionProactivePreferenceDao().getAll(),
            io.zer0.muse.proactive.SessionProactivePreferenceEntity.serializer(),
        )
        records.writeAll("botBinding", db.botBindingDao().getAll(), io.zer0.muse.data.agentbot.BotBindingEntity.serializer())
        records.writeAll("botTask", db.botTaskDao().getAll(), io.zer0.muse.data.agentbot.BotTaskEntity.serializer())
        records.writeAll("botTaskRun", db.taskRunDao().getAll(), io.zer0.muse.data.agentbot.TaskRunEntity.serializer())
        records.writeAll("botTaskStep", db.taskStepDao().getAll(), io.zer0.muse.data.agentbot.TaskStepEntity.serializer())
        records.writeAll("botEvent", db.botEventDao().getAll(), io.zer0.muse.data.agentbot.BotEventEntity.serializer())
        records.writeAll("botApproval", db.approvalRequestDao().getAll(), io.zer0.muse.data.agentbot.ApprovalRequestEntity.serializer())
        records.writeAll(
            "botPublication",
            db.publicationOutboxDao().getAll(),
            io.zer0.muse.data.agentbot.PublicationOutboxEntity.serializer(),
        )
        records.writeAll("botAnnotation", db.botAnnotationDao().getAll(), io.zer0.muse.data.agentbot.BotAnnotationEntity.serializer())
        records.writeAll("botMessageCard", db.botMessageCardDao().getAll(), io.zer0.muse.data.agentbot.BotMessageCardEntity.serializer())
        records.writeAll("botRoutine", db.botRoutineDao().getAll(), io.zer0.muse.data.agentbot.BotRoutineEntity.serializer())
        records.writeAll("routineWorkflow", db.routineWorkflowRunDao().getAll(), io.zer0.muse.data.agentbot.RoutineWorkflowRun.serializer())
        records.writeAll("agentWatcher", db.agentWatcherDao().getAll(), io.zer0.muse.data.agentbot.AgentWatcherEntity.serializer())
        records.writeAll("agentGoal", db.agentGoalDao().getAll(), io.zer0.muse.data.agentbot.AgentGoalEntity.serializer())
        records.writeAll(
            "remoteComputeNode",
            sanitizeRemoteComputeNodesForExport(db.remoteComputeNodeDao().getAll(), includeSecrets = false),
            RemoteComputeNodeEntity.serializer(),
        )
        records.writeAll(
            "assistantRelationship",
            db.assistantRelationshipDao().getAll(),
            io.zer0.muse.data.relationship.AssistantRelationshipEntity.serializer(),
        )
    }

    private suspend fun writePortableMemoryRecords(records: PortableExportRecords) {
        records.writeAll("summary", memoryDb.sessionSummaryDao().getAll(), SessionSummaryEntity.serializer())
        records.writeAll("contextCheckpoint", memoryDb.contextCheckpointDao().getAll(), ContextCheckpointEntity.serializer())
        records.writeAll("dailyState", memoryDb.dailyStateDao().getAll(), DailyStateEntity.serializer())
        records.writeAll("compiledSection", memoryDb.compiledSectionDao().getAll(), CompiledSectionEntity.serializer())
        records.writeAll("scopedCompiledSection", memoryDb.scopedCompiledSectionDao().getAll(), ScopedCompiledSectionEntity.serializer())
        records.writeAll("fact", factDb.factDao().getAll(), FactEntity.serializer())
    }

    private suspend fun writePortableSettingsRecords(records: PortableExportRecords, settingsSnapshot: Map<String, String>) {
        // P0-10: 子助手分库 — 每库一行,data 为该库全量 facts
        listScopedFactDbIds().forEach { id ->
            val line = buildJsonObject {
                put("type", "scopedFact")
                put("scope", id)
                put(
                    "data",
                    json.encodeToJsonElement(
                        ListSerializer(FactEntity.serializer()),
                        readScopedFacts(id),
                    ),
                )
            }
            records.write("scopedFact", line)
        }

        // Step 8: 写设置快照
        if (settingsSnapshot.isNotEmpty()) {
            val line = buildJsonObject {
                put("type", "settings")
                put(
                    "data",
                    json.encodeToJsonElement(
                        MapSerializer(
                            String.serializer(),
                            String.serializer(),
                        ),
                        settingsSnapshot,
                    ),
                )
            }
            records.write("settings", line)
        }
    }

    private suspend fun forEachBackupIdPage(table: String, column: String, write: suspend (List<String>) -> Unit) {
        var after: String? = null
        while (true) {
            currentCoroutineContext().ensureActive()
            val predicate = if (after == null) "" else "WHERE $column > ?"
            val args = after?.let { arrayOf<Any>(it) } ?: emptyArray()
            val query = androidx.sqlite.db.SimpleSQLiteQuery(
                "SELECT DISTINCT $column FROM $table $predicate ORDER BY $column LIMIT 32",
                args,
            )
            val ids = db.query(query).use { cursor ->
                buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }
            }
            if (ids.isEmpty()) return
            write(ids)
            after = ids.last()
        }
    }

    private class PortableExportRecords(
        private val writer: BufferedWriter,
        private val scoped: Boolean = false,
        private val images: BackupImageTransfer.Export? = null,
        private val protectedOutput: Boolean,
        private val checkBudget: () -> Unit,
    ) {
        val counts = mutableMapOf<String, Int>()
        var expiredSessions: Set<String> = emptySet()
        private val expiredMessages = mutableSetOf<String>()
        private val expiredTurns = mutableSetOf<String>()
        private var bufferedChars = 0L

        fun write(type: String, record: JsonObject) {
            checkBudget()
            if (expiredSessions.isNotEmpty()) {
                val data = record["data"] as? JsonObject
                fun field(key: String) = (data?.get(key) as? JsonPrimitive)?.contentOrNull
                if (type == "session" && field("id") in expiredSessions) return
                if (type == "subagentThread" && field("parentSessionId") in expiredSessions) return
                if (type in SESSION_RECORDS && field("sessionId") in expiredSessions) {
                    if (type == "message") field("id")?.let(expiredMessages::add)
                    if (type == "conversationTurn") field("turnId")?.let(expiredTurns::add)
                    return
                }
                if (type == "messagePart" && field("messageId") in expiredMessages) return
                if (type == "toolRound" && field("turnId") in expiredTurns) return
            }
            ArchivePrivacy.requireSafe(record, protectedOutput)
            images?.record(type, record)
            val line = record.toString()
            require(line.length <= MAX_PORTABLE_LINE_CHARS) { "备份单条记录超过大小限制：$type" }
            if (isBufferedBackupRecord(type) || scoped && type !in SelectiveBackupCategory.CHATS.recordTypes &&
                type !in SelectiveBackupCategory.NOTES.recordTypes
            ) {
                bufferedChars += line.length
                check(bufferedChars <= MAX_BUFFERED_RECORD_CHARS) { "备份中的跨库存储内容超过恢复内存预算" }
            }
            writer.write(line)
            writer.newLine()
            val key = ndjsonTypeToMetaKey.getValue(type)
            counts[key] = (counts[key] ?: 0) + 1
        }

        fun <T> writeAll(type: String, items: List<T>, serializer: kotlinx.serialization.KSerializer<T>) {
            for (item in items) {
                write(
                    type,
                    buildJsonObject {
                        put("type", type)
                        put("data", AppJson.encodeToJsonElement(serializer, item))
                    },
                )
            }
        }
    }

    private data class NdJsonExportSummary(
        val sessions: Int,
        val messages: Int,
        val facts: Int,
        val quickNotes: Int = 0,
        val groupChatMessages: Int,
        val skippedBinaryFiles: BackupBinaryFiles.SkipStats,
        val scopedEntries: Int = 0,
        val retentionCutoff: Long? = null,
    )

    /**
     * B-32: [writeNdJson] 在单一 [MuseDb] 事务内读出的一致快照。
     * 事务提交后据此流式写出 NDJSON;持有实体对象列表(轻量)而不持有序列化巨串,
     * 兼顾一致快照与流式导出防 OOM 的目标。
     */
    /**
     * v1.104: 流式解析 NDJSON 备份并分批插入 DB。
     *
     * 解决大备份(10000+ 消息)导入时全量累积 List 导致 OOM 的问题:
     *  - 逐行解析,按 type 分发到对应批次 buffer
     *  - buffer 达 [IMPORT_BATCH] 时用 withTransaction 分批插入并清空
     *  - 内存峰值 = 一批记录(约几百条),而非全量
     *  - 容错:跳过无法解析的行(继续后续记录,部分恢复)
     *
     * @return 导入的会话数 + 消息数
     */
    private suspend fun inspectLegacyNdJson(file: File, version: Int): LegacyMiniFavoriteRestore {
        val isolated = LegacyMiniFavoriteRestore(imageTransfer)
        val contextOnlySources = mutableSetOf<String>()
        val progress = currentCoroutineContext()[RestoreProgress]
        var scanned = 0L
        forEachMergeRecord(file) { type, record ->
            progress?.part(++scanned, 35, 49)
            when (type) {
                "session" -> isolated.register(json.decodeFromJsonElement(SessionEntity.serializer(), record.getValue("data")))
                "conversationTurn" -> if (version in 1..7) {
                    val turn = json.decodeFromJsonElement(ConversationTurnEntity.serializer(), record.getValue("data"))
                    isolated.inspectLegacyTurn(turn.turnId, turn.sessionId)
                }
                "message" -> {
                    val data = record["data"] as? JsonObject
                    if ((data?.get("contextOnly") as? JsonPrimitive)?.contentOrNull == "true") {
                        val message = json.decodeFromJsonElement(MessageEntity.serializer(), requireNotNull(data))
                        message.requireContextOnlyState()
                        contextOnlySources += message.sessionId
                    }
                }
                else -> Unit
            }
        }
        if (version in 1..7) isolated.enableLegacyLinkRepair()
        contextOnlySources.forEach(isolated::requireContextOnlySource)
        if (isolated.hasIsolatedSources) {
            forEachMergeRecord(file) { type, record ->
                when (type) {
                    "message" -> isolated.registerMessage(
                        json.decodeFromJsonElement(MessageEntity.serializer(), record.getValue("data")), context.packageName,
                    )
                    "messageOutbox" -> isolated.registerOutbox(json.decodeFromJsonElement(MessageOutboxEntity.serializer(), record.getValue("data")), retained = false)
                    "conversationTurn" -> {
                        val turn = json.decodeFromJsonElement(ConversationTurnEntity.serializer(), record.getValue("data"))
                        isolated.registerTurn(turn.turnId, turn.sessionId)
                    }
                }
            }
        }
        return isolated
    }

    private suspend fun applyNdJsonStreaming(
        file: File,
        isolated: LegacyMiniFavoriteRestore,
        allowEmptyBackup: Boolean = false,
    ): Pair<Int, Int> = BackupStreamFiles.Staging(context.cacheDir, context.filesDir).use { stagedFiles ->
        file.validatedBackupInput().backupReader().use {
            applyNdJsonRecords(backupLines(it), allowEmptyBackup, stagedFiles, isolated)
        }
    }

    private class NdJsonRestoreBuffers {
        val summary = mutableListOf<SessionSummaryEntity>()
        val contextCheckpoint = mutableListOf<ContextCheckpointEntity>()
        val daily = mutableListOf<DailyStateEntity>()
        val compiled = mutableListOf<CompiledSectionEntity>()
        val scopedCompiled = mutableListOf<ScopedCompiledSectionEntity>()
        val facts = mutableListOf<FactEntity>()
        val scopedFacts = LinkedHashMap<String, MutableList<FactEntity>>()
        val fileStores = mutableMapOf<String, String>()
        val binaryFiles = BackupBinaryFiles.Buffer()
        var settings: Map<String, String> = emptyMap()
    }

    private suspend fun restoreNdJsonMuseDb(
        remaining: Sequence<String>,
        expectedCounts: Map<String, Int>,
        actualCounts: MutableMap<String, Int>,
        typeToMetaKey: Map<String, String>,
        stagedFiles: BackupStreamFiles.Staging,
        buffers: NdJsonRestoreBuffers,
        importer: NdJsonMuseImporter,
        backfillInbox: Boolean,
    ) {
        val progress = currentCoroutineContext()[RestoreProgress]
        val skippedContextCounts = mutableMapOf<String, Int>()
        db.withTransaction {
            importer.clearAllTables()
            remaining.forEachIndexed { index, line ->
                progress?.part(index.toLong(), 55, 89)
                processNdJsonLine(
                    line = line,
                    index = index,
                    typeToMetaKey = typeToMetaKey,
                    actualCounts = actualCounts,
                    stagedFiles = stagedFiles,
                    buffers = buffers,
                    importer = importer,
                    skippedContextCounts = skippedContextCounts,
                )
            }
            stagedFiles.requireComplete()
            expectedCounts.forEach { (key, expected) ->
                check((actualCounts[key] ?: 0) == expected) {
                    "备份记录数不一致: $key 声明 $expected, 实际 ${actualCounts[key] ?: 0}"
                }
            }
            importer.logSkippedMiniPhoneSummary()
            importer.flushAllRemaining()
            val retainedCounts = expectedCounts.mapValues { (key, count) -> count - skippedContextCounts.getOrDefault(key, 0) }
            verifyInsertedCounts(retainedCounts, skippedSessionCount = importer.skippedMiniPhoneSessions)
            if (backfillInbox) io.zer0.muse.data.session.MigrationsB.backfillImportedInbox(db.openHelper.writableDatabase)
        }
    }

    private suspend fun processNdJsonLine(
        line: String,
        index: Int,
        typeToMetaKey: Map<String, String>,
        actualCounts: MutableMap<String, Int>,
        stagedFiles: BackupStreamFiles.Staging,
        buffers: NdJsonRestoreBuffers,
        importer: NdJsonMuseImporter,
        skippedContextCounts: MutableMap<String, Int>,
    ) {
        if (line.isBlank()) return
        val obj = decodeBackupRecord(line)
        val type = (obj["type"] as? JsonPrimitive)?.contentOrNull ?: error("备份第 ${index + 1} 行缺少记录类型")
        stagedFiles.read(type, obj)
        updateNdJsonCounts(type, obj, typeToMetaKey, actualCounts)
        if (importer.skipLegacyLink(type, obj["data"]) ||
            (type != "session" && type != "message" && type != "scopedFact" && importer.shouldSkipContext(obj["data"]))
        ) {
            typeToMetaKey[type]?.let { key -> skippedContextCounts[key] = skippedContextCounts.getOrDefault(key, 0) + 1 }
            return
        }
        when (type) {
            BackupStreamFiles.START, BackupStreamFiles.CHUNK, BackupStreamFiles.END, "meta", PORTABLE_TRAILER -> Unit
            "fileStore" -> addFileStoreRecord(obj, buffers.fileStores)
            "binaryFile" -> addBinaryFileRecord(obj, buffers.binaryFiles)
            "summary" -> obj["data"]?.let {
                buffers.summary.add(json.decodeFromJsonElement(SessionSummaryEntity.serializer(), it))
            }
            "contextCheckpoint" -> obj["data"]?.let {
                buffers.contextCheckpoint.add(json.decodeFromJsonElement(ContextCheckpointEntity.serializer(), it))
            }
            "dailyState" -> obj["data"]?.let {
                buffers.daily.add(json.decodeFromJsonElement(DailyStateEntity.serializer(), it))
            }
            "compiledSection" -> obj["data"]?.let {
                buffers.compiled.add(json.decodeFromJsonElement(CompiledSectionEntity.serializer(), it))
            }
            "scopedCompiledSection" -> obj["data"]?.let {
                buffers.scopedCompiled.add(json.decodeFromJsonElement(ScopedCompiledSectionEntity.serializer(), it))
            }
            "fact" -> obj["data"]?.let {
                buffers.facts.add(json.decodeFromJsonElement(FactEntity.serializer(), it))
            }
            "scopedFact" -> {
                val entries = obj["data"] as? JsonArray
                val retained = entries?.filterNot(importer::shouldSkipContext)
                val record = if (entries != null && retained != null && retained.size != entries.size) {
                    JsonObject(obj + ("data" to JsonArray(retained)))
                } else {
                    obj
                }
                addScopedFacts(record, buffers.scopedFacts)
            }
            "settings" -> updateSettingsSnapshot(obj, buffers)
            else -> importer.ingestRecord(type, obj)
        }
    }

    private fun updateNdJsonCounts(
        type: String,
        obj: JsonObject,
        typeToMetaKey: Map<String, String>,
        actualCounts: MutableMap<String, Int>,
    ) {
        if (type == "meta" || type !in typeToMetaKey) return
        if (type != "fileStore" && type != "binaryFile" && type != BackupStreamFiles.START) {
            require(obj["data"] != null) { "备份记录缺少 data: $type" }
        }
        val key = typeToMetaKey.getValue(type)
        actualCounts[key] = (actualCounts[key] ?: 0) + 1
    }

    private fun addFileStoreRecord(obj: JsonObject, stores: MutableMap<String, String>) {
        val name = obj["name"]?.let { (it as? JsonPrimitive)?.content }
        val content = obj["content"]?.let { (it as? JsonPrimitive)?.content }
        if (!name.isNullOrBlank() && content != null) stores[name] = content
    }

    private fun addBinaryFileRecord(obj: JsonObject, files: BackupBinaryFiles.Buffer) {
        val path = obj["path"]?.let { (it as? JsonPrimitive)?.content }
        val content = obj["content"]?.let { (it as? JsonPrimitive)?.content }
        if (!path.isNullOrBlank() && content != null) files.offer(path, content)
    }

    private fun addScopedFacts(obj: JsonObject, scopedFacts: LinkedHashMap<String, MutableList<FactEntity>>) {
        val scope = (obj["scope"] as? JsonPrimitive)?.contentOrNull ?: return
        val facts = obj["data"]?.let {
            json.decodeFromJsonElement(ListSerializer(FactEntity.serializer()), it)
        } ?: return
        scopedFacts.getOrPut(scope) { mutableListOf() }.addAll(facts)
    }

    private fun updateSettingsSnapshot(obj: JsonObject, buffers: NdJsonRestoreBuffers) {
        obj["data"]?.let {
            buffers.settings = json.decodeFromJsonElement(
                MapSerializer(String.serializer(), String.serializer()),
                it,
            )
            lastImportSummary = lastImportSummary?.copy(
                settingsKeys = buffers.settings.size,
                providersIncluded = buffers.settings.containsKey(KEY_PROVIDERS_SETTING),
                mcpServersIncluded = countPortableMcpServers(buffers.settings),
                mcpCredentialsOmitted = buffers.settings[
                    SettingsSnapshotPolicy.MCP_CREDENTIALS_OMITTED_KEY,
                ] == "true",
            )
        }
    }

    private fun parseNdJsonMeta(firstLine: String?, allowEmptyBackup: Boolean): Map<String, Int> {
        if (firstLine.isNullOrBlank()) {
            throw IllegalArgumentException("备份文件为空,已拒绝导入")
        }
        return resultOf {
            val obj = json.decodeFromString(JsonObject.serializer(), firstLine)
            val type = obj["type"]?.let { (it as? JsonPrimitive)?.content }
            require(type == "meta") { "NDJSON 备份缺少 meta 首行,已拒绝导入" }
            val expectedCounts = readPortableManifest(obj).counts
            if (!allowEmptyBackup && expectedCounts.values.none { it > 0 }) {
                throw IllegalArgumentException("空备份文件(meta 无任何数据),已拒绝导入")
            }
            lastImportSummary = expectedCounts.toBackupImportSummary()
            expectedCounts
        }.onError { msg, t ->
            throw IllegalArgumentException(t?.message ?: msg)
        }.getOrThrow()
    }

    private suspend fun applyNdJsonRecords(
        lines: Sequence<String>,
        allowEmptyBackup: Boolean,
        stagedFiles: BackupStreamFiles.Staging,
        isolated: LegacyMiniFavoriteRestore,
    ): Pair<Int, Int> {
        lastImportSummary = null
        // v1.0.74 fix: 空备份保护 — 云端路径有"0 会话 0 消息拒绝恢复",本地路径没有,
        // 误选空/损坏文件会先清空全部表。先读 meta 行校验再决定是否继续。
        val lineIter = lines.iterator()
        val firstLine = if (lineIter.hasNext()) lineIter.next() else null
        val typeToMetaKey = ndjsonTypeToMetaKey
        val actualCounts = mutableMapOf<String, Int>()
        val expectedCounts = parseNdJsonMeta(firstLine, allowEmptyBackup)
        val firstLineValue = firstLine ?: error("备份文件为空,已拒绝导入")
        val remaining = sequenceOf(firstLineValue).plus(lineIter.asSequence())

        // 审计修复 (0.5): 清空 + 全部 MuseDb 插入包进同一个事务。
        // 原实现清空是独立事务、插入是分批独立事务,解析中途异常/取消会留下半空库
        // (对话与记忆全丢)。Room 嵌套 withTransaction 会 join 外层事务,
        // 任一分批失败 → 整个事务(含清空)回滚,数据保持导入前状态。
        // C-10: memoryDb / factDb 为独立数据库,无法与 MuseDb 跨库原子,
        // 故只在 MuseDb 事务成功后再于各自独立事务内统一"清空 + 插入",
        // 消除在 MuseDb 事务内提前提交 memory/fact 造成的跨库半状态及早前重复 flush。
        val restoreBuffers = NdJsonRestoreBuffers()
        val backlogRestoreAt = System.currentTimeMillis()
        val museImporter = NdJsonMuseImporter(backlogRestoreAt, isolated, allowEmptyBackup)
        try {
            restoreNdJsonMuseDb(
                remaining = remaining,
                expectedCounts = expectedCounts,
                actualCounts = actualCounts,
                typeToMetaKey = typeToMetaKey,
                stagedFiles = stagedFiles,
                buffers = restoreBuffers,
                importer = museImporter,
                backfillInbox = !allowEmptyBackup && "includesUserInbox" !in json.decodeFromString(JsonObject.serializer(), firstLineValue),
            )

            if (!allowEmptyBackup) currentCoroutineContext()[RestoreProgress]?.report(90)
            // C-10: memory/fact 依赖独立数据库,无法与 MuseDb 跨库原子。
            // 只在 MuseDb 事务成功(走到这里)后,各自在单一事务内"先清空旧数据再插入新数据",
            // 避免旧实现"插入→再清空→缓冲已空无法二次插入"导致的 memory/fact 数据丢失,
            // 也消除了在 MuseDb 事务内提前 flush 造成的提前提交。
            // 取舍:memory/fact 记录全部暂存内存后一次性落库,可接受——
            // 其数据量远小于 messages,且换来了正确的先后顺序与一致的提交边界。
            memoryDb.withTransaction {
                memoryDb.sessionSummaryDao().deleteAll()
                memoryDb.contextCheckpointDao().deleteAll()
                memoryDb.dailyStateDao().deleteAll()
                memoryDb.compiledSectionDao().deleteAll()
                memoryDb.scopedCompiledSectionDao().deleteAll()
                restoreBuffers.summary.forEach { memoryDb.sessionSummaryDao().upsert(it) }
                restoreBuffers.contextCheckpoint.forEach { memoryDb.contextCheckpointDao().upsert(it) }
                restoreBuffers.daily.forEach { memoryDb.dailyStateDao().upsert(it) }
                restoreBuffers.compiled.forEach { memoryDb.compiledSectionDao().upsert(it) }
                restoreBuffers.scopedCompiled.forEach { memoryDb.scopedCompiledSectionDao().upsert(it) }
            }
            restoreSpaceDirectory(restoreBuffers.fileStores, restoreBuffers.facts, restoreBuffers.scopedFacts)
            factDb.replaceFactsFromBackup(restoreBuffers.facts)
            replaceScopedFacts(restoreBuffers.scopedFacts)
            clearLegacyRestoreChoices(restoreBuffers.settings)
            if (restoreBuffers.settings.isNotEmpty()) {
                settings.restoreSettingsSnapshot(
                    rewritePrivateSettingReferences(restoreBuffers.settings),
                    includeSecrets = SettingsSnapshotPolicy.providerSecretsIncluded(restoreBuffers.settings),
                )
            }
        } catch (e: kotlin.coroutines.cancellation.CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e("BackupService", "流式导入失败,已回滚: ${e.javaClass.simpleName}")
            throw e
        }
        // v1.0.74 fix: 直插 messages 绕过 FTS 同步,启动时 ensureFtsIndexConsistent 的计数启发式
        // (消息数恰好相同)会跳过 rebuild,搜索索引停留在导入前。导入完成显式重建。
        // FTS 是恢复结果的一部分；失败必须向外传播，触发持久化 recovery point 回滚，
        // 不能像普通派生索引刷新那样只记日志后继续宣称恢复成功。
        sessionRepository.rebuildFtsIndex()
        invalidateRagAfterRestore()

        // 文件错误必须传播，才能重放导入前的缺失状态。
        val quickTasks = restoreBuffers.fileStores[QUICK_TASK_RECORD]?.let {
            isolateQuickTaskSnapshot(it, isolated::isIsolatedSession)
        }
        writeFileStores(
            restoreBuffers.fileStores,
            legacyPins = readPortableManifest(
                json.decodeFromString(JsonObject.serializer(), firstLineValue),
            ).version >= 7,
        )
        val restoredQuickTasks = quickTasks?.let {
            io.zer0.muse.quicktask.QuickTaskStore(context).restoreSnapshot(it, merge = false, recovery = allowEmptyBackup)
        }
        io.zer0.muse.workspace.WorkspaceSessionBindingStore(context).restoreSnapshot(
            restoreBuffers.fileStores["workspace_session_mounts.json"],
            db.sessionDao().observeAll().first().mapTo(mutableSetOf()) { it.id },
        )
        // v4.1: 恢复目录型文件(白名单 + 容量上限;写失败向上传播触发回滚)
        check(restoreBuffers.binaryFiles.stats.skippedFiles == 0) { "备份附件不完整，已停止恢复。" }
        val inboxFiles = quickTasks?.let(io.zer0.muse.quicktask.QuickTaskStore::decodeSnapshot)
            ?.materials.orEmpty().flatMapTo(mutableSetOf()) { material -> material.files.map { it.hash } }
        val binaryFiles = restoreBuffers.binaryFiles.toMap().filterKeys {
            isolated.shouldRestoreFile(it) && (!isolated.hasIsolatedSources || includedInboxFile(it, inboxFiles))
        }
        val written = writeBinaryFiles(binaryFiles).writtenImages
        withContext(Dispatchers.IO) {
            stagedFiles.publish { isolated.shouldRestoreFile(it) && (!isolated.hasIsolatedSources || includedInboxFile(it, inboxFiles)) }
        }

        if (!allowEmptyBackup) currentCoroutineContext()[RestoreProgress]?.report(96)
        if (!allowEmptyBackup) imageTransfer.bindPublished(db) { path ->
            path in written || (stagedFiles.containsFile(path) && isolated.shouldRestoreFile(path))
        }

        // 跳过项如实记账：用户看到附件变少时，这里能说清是"备份里没有"还是"被容量上限裁掉"。
        lastImportSummary = lastImportSummary?.copy(
            skippedFiles = restoreBuffers.binaryFiles.stats.skippedFiles,
            quickTaskReceipts = restoredQuickTasks?.receipts?.size ?: 0,
            quickTaskTemplates = restoredQuickTasks?.templates?.size ?: 0,
            quickTaskMaterials = restoredQuickTasks?.materials?.size ?: 0,
            skippedMiniPhoneSessions = museImporter.skippedMiniPhoneSessions,
            skippedMiniPhoneMessages = museImporter.skippedMiniPhoneMessages,
            skippedLegacyLinks = isolated.skippedLegacyLinks,
        )

        Logger.i("BackupService", "流式导入完成: ${museImporter.sessionCount} 会话, ${museImporter.messageCount} 消息")
        return museImporter.sessionCount to museImporter.messageCount
    }

    /**
     * NDJSON 流式恢复的 MuseDb 表导入器。
     *
     * 将 40+ 张 MuseDb 表的清空、分批入库与尾部刷盘拆成独立挂起方法，
     * 避免单协程状态机超过 JVM 64KB 方法字节码上限，同时统一维护外键父子刷盘顺序。
     */
    private inner class NdJsonMuseImporter(
        private val backlogRestoreAt: Long,
        private val isolated: LegacyMiniFavoriteRestore,
        private val recovering: Boolean,
    ) {
        var sessionCount = 0
        var messageCount = 0
        var knowledgeV2PortableBuf: io.zer0.muse.knowledge.backup.KnowledgePortableBackup? = null
        val sessionBuf = mutableListOf<SessionEntity>()
        val messageBuf = mutableListOf<MessageEntity>()

        // 旧小手机已下线:备份里残留的 isMiniPhone 会话不再作为普通会话恢复。
        // 过滤发生在写入前(不写库再删),其消息与其余外键子表也一并跳过,避免悬空外键。
        val skippedMiniPhoneSessionIds = mutableSetOf<String>()
        val skippedMiniPhoneMessageIds = mutableSetOf<String>()
        val skippedMiniPhoneTurnIds = mutableSetOf<String>()
        var skippedMiniPhoneSessions = 0
        var skippedMiniPhoneMessages = 0

        // v3: 扩展表 buffer
        val assistantBuf = mutableListOf<AssistantEntity>()
        val assistantRoleRevisionBuf = mutableListOf<AssistantRoleRevision>()
        val lorebookBuf = mutableListOf<LorebookEntity>()
        val skillBuf = mutableListOf<SkillEntity>()
        val artifactBuf = mutableListOf<ArtifactEntity>()
        val quickMsgBuf = mutableListOf<QuickMessageEntity>()
        val promptInjBuf = mutableListOf<PromptInjectionEntity>()
        val folderBuf = mutableListOf<FolderEntity>()
        val groupChatBuf = mutableListOf<GroupChatEntity>()
        val groupChatMsgBuf = mutableListOf<GroupChatMessageEntity>()
        val schedTaskBuf = mutableListOf<ScheduledTaskEntity>()
        val schedExecBuf = mutableListOf<ScheduledTaskExecutionEntity>()
        val schedCreationBuf = mutableListOf<ScheduledTaskCreationEntity>()
        val knowDocBuf = mutableListOf<KnowledgeDocEntity>()
        val knowChunkBuf = mutableListOf<KnowledgeChunkEntity>()
        val experienceBuf = mutableListOf<ExperienceEntity>()
        val milestoneBuf = mutableListOf<MilestoneEntity>()
        val agentMsgBuf = mutableListOf<AgentMessageEntity>()

        // P0-10: 此前缺失的实体
        val quickNoteBuf = mutableListOf<io.zer0.muse.data.quicknote.QuickNoteEntity>()
        val worldBookBuf = mutableListOf<io.zer0.muse.worldbook.WorldBookEntryEntity>()
        val convEventBuf = mutableListOf<ConversationEventEntity>()
        val convTurnBuf = mutableListOf<ConversationTurnEntity>()
        val messagePartBuf = mutableListOf<MessagePartEntity>()
        val messageOutboxBuf = mutableListOf<MessageOutboxEntity>()
        val translateHistoryBuf = mutableListOf<TranslateHistoryEntity>()
        val knowledgeBaseBuf = mutableListOf<KnowledgeBaseEntity>()

        // AUD-20261011-NDJSON-FOLDERS: 知识库文件夹此前只有导出行、没有恢复分支,
        // 清空阶段 deleteAll 后无法回填(每次 NDJSON 恢复清空全部文件夹)。
        val knowledgeFolderBuf = mutableListOf<io.zer0.muse.data.knowledge.KnowledgeFolderEntity>()
        val subagentThreadBuf = mutableListOf<SubagentThreadEntity>()
        val toolRoundBuf = mutableListOf<ToolRoundEntity>()
        val sessionBranchHeadBuf = mutableListOf<SessionBranchHeadEntity>()
        val conversationCommandReceiptBuf =
            mutableListOf<io.zer0.muse.data.conversation.ConversationCommandReceiptEntity>()
        val conversationSelectionBuf =
            mutableListOf<io.zer0.muse.data.conversation.ConversationSelectionEntity>()
        val conversationDisplaySlotBuf =
            mutableListOf<io.zer0.muse.data.conversation.ConversationDisplaySlotEntity>()
        val groupChatMemoryBuf = mutableListOf<GroupChatMemoryEntity>()

        // v2.6.7 fix (AUDIT F1): 待办与角色关系的恢复缓冲区。
        val sessionTodoBuf = mutableListOf<io.zer0.muse.data.todo.SessionTodoEntity>()

        // v2.6.9: 主动消息三表恢复缓冲。
        val pendingThoughtBuf = mutableListOf<io.zer0.muse.data.proactive.PendingThoughtEntity>()
        val sessionTermBuf = mutableListOf<io.zer0.muse.data.terms.SessionTermEntity>()
        val proactiveOutcomeBuf = mutableListOf<io.zer0.muse.data.proactive.ProactiveOutcomeEntity>()
        val proactiveRelationBuf = mutableListOf<io.zer0.muse.data.proactive.ProactiveRelationEntity>()
        val sessionProactivePreferenceBuf =
            mutableListOf<io.zer0.muse.proactive.SessionProactivePreferenceEntity>()
        val assistantRelationshipBuf =
            mutableListOf<io.zer0.muse.data.relationship.AssistantRelationshipEntity>()

        // v2.6.8: 卡片实体恢复缓冲。
        val cardEntityBuf = mutableListOf<CardEntityRecord>()

        suspend fun clearAllTables() {
            clearConversationStateForRestore(db)
            db.assistantDao().deleteAll()
            db.lorebookDao().deleteAll()
            db.skillDao().deleteAll()
            db.artifactDao().deleteAll()
            db.quickMessageDao().deleteAll()
            db.promptInjectionDao().deleteAll()
            db.folderDao().deleteAll()
            db.groupChatMessageDao().deleteAll()
            db.groupChatDao().deleteAll()
            db.scheduledTaskExecutionDao().deleteAll()
            db.scheduledTaskDao().deleteAll()
            db.knowledgeChunkDao().deleteAll()
            db.knowledgeDocDao().deleteAll()
            db.knowledgeStudyTopicDao().deleteAll()
            db.experienceDao().deleteAll()
            db.milestoneDao().deleteAll()
            db.agentMessageDao().deleteAll()
            // P0-10: 此前缺失的实体
            db.quickNoteDao().deleteAll()
            db.worldBookDao().deleteAll()
            db.conversationEventDao().deleteAll()
            db.conversationTurnDao().deleteAll()
            db.conversationCommandReceiptDao().deleteAll()
            db.conversationSelectionDao().deleteAll()
            db.conversationDisplaySlotDao().deleteAll()
            db.messagePartDao().deleteAll()
            db.messageOutboxDao().deleteAll()
            db.translateHistoryDao().deleteAll()
            db.knowledgeBaseDao().deleteAll()
            db.knowledgeFolderDao().deleteAll()
            db.sessionTodoDao().deleteAll()
            db.pendingThoughtWriteDao().deleteAll()
            db.proactiveOutcomeDao().deleteAll()
            db.proactiveRelationDao().deleteAll()
            db.proactiveBacklogDao().deleteAll()
            db.proactiveBacklogScheduleDao().deleteAll()
            db.sessionProactivePreferenceDao().deleteAll()
            db.botRoutineDao().deleteAll()
            db.routineWorkflowRunDao().deleteAll()
            db.agentGoalDao().deleteAll()
            db.agentWatcherDao().deleteAll()
            db.remoteComputeNodeDao().deleteAll()
            // Media Studio 两张表也要清空：只导不恢复等于白备，只恢复不清空会与旧行混合。
            db.mediaGenDao().deleteAllAssets()
            db.mediaGenDao().deleteAllTasks()
            db.botMessageCardDao().deleteAll()
            db.botAnnotationDao().deleteAll()
            db.publicationOutboxDao().deleteAll()
            db.approvalRequestDao().deleteAll()
            db.botEventDao().deleteAll()
            db.taskStepDao().deleteAll()
            db.taskRunDao().deleteAll()
            db.botTaskDao().deleteAll()
            db.botBindingDao().deleteAll()
            db.sessionTermDao().deleteAll()
            db.assistantRelationshipDao().deleteAll()
            db.subagentThreadDao().deleteAll()
            db.toolRoundDao().deleteAll()
            db.sessionBranchHeadDao().deleteAll()
            db.groupChatMemoryDao().deleteAll()
            // v2.6.8: 卡片实体。
            db.cardEntityDao().deleteAll()
            // R9: 知识库 V2 真源清空(恢复前);旧表由既有 deleteAll 覆盖。
            db.knowledgeJobDao().deleteAllGenLexical()
            db.knowledgeJobDao().deleteAllGenChunks()
            db.knowledgeJobDao().deleteAllGenerations()
            db.knowledgeJobDao().deleteAllActiveGenerations()
            db.knowledgeJobDao().deleteAllJobItems()
            db.knowledgeJobDao().deleteAllJobs()
            db.knowledgeV2Dao().deleteAllRevisions()
            db.knowledgeV2Dao().deleteAllDocs()
            db.knowledgeV2Dao().deleteAllEpochs()
            db.knowledgeV2Dao().deleteAllLeases()
            db.knowledgeFolderV2Dao().deleteAllFolders()
            db.knowledgeFolderV2Dao().deleteAllBindings()
        }

        // 流式分批按外键依赖顺序先落父表再落子表：
        // sessions -> messages -> message_parts；sessions -> conversation_turns -> tool_rounds；
        // 以及其余直接引用 sessions(id) 的子表。若父表未满 IMPORT_BATCH 仍滞留内存，
        // 子表先满批落库会触发 SQLITE_CONSTRAINT_FOREIGNKEY。
        private suspend fun flushSessionsIfNeeded() {
            if (sessionBuf.isNotEmpty()) {
                sessionCount += sessionBuf.size
                flushBatch(sessionBuf) { batch -> db.withTransaction { batch.forEach { db.sessionDao().insert(it) } } }
            }
        }

        private suspend fun flushMessagesIfNeeded() {
            flushSessionsIfNeeded()
            if (messageBuf.isNotEmpty()) {
                messageCount += messageBuf.size
                flushBatch(messageBuf) { batch -> db.withTransaction { batch.forEach { db.messageDao().upsert(it) } } }
            }
        }

        private suspend fun flushConversationTurnsIfNeeded() {
            flushSessionsIfNeeded()
            if (convTurnBuf.isNotEmpty()) {
                flushBatch(convTurnBuf) { batch ->
                    db.withTransaction {
                        batch.forEach { db.conversationTurnDao().upsert(it) }
                    }
                }
            }
        }

        suspend fun ingestRecord(type: String, obj: JsonObject) {
            if (ingestPrimaryRecord(type, obj)) return
            ingestExtendedRecord(type, obj)
        }

        fun skipLegacyLink(type: String, data: JsonElement?): Boolean = isolated.skipLegacyLink(type, data)

        fun shouldSkipContext(data: JsonElement?): Boolean = isolated.hasIsolatedSources && isolated.hasPrivateContext(data)

        private suspend fun insertIsolatedSession(sourceId: String) {
            val snapshot = isolated.container(sourceId, keepExistingName = true) { db.sessionDao().getById(it) != null }
            if (snapshot != null) {
                sessionBuf.add(snapshot)
                flushSessionsIfNeeded()
            }
        }

        private suspend fun ingestPrimaryRecord(type: String, obj: JsonObject): Boolean {
            when (type) {
                "session" -> obj["data"]?.let {
                    val session = json.decodeFromJsonElement(SessionEntity.serializer(), it)
                    when {
                        session.isMiniPhone && !recovering -> {
                            skippedMiniPhoneSessionIds += session.id
                            skippedMiniPhoneSessions += 1
                        }
                        isolated.isIsolatedSession(session.id) -> insertIsolatedSession(session.id)
                        else -> {
                            val parentId = session.parentSessionId?.takeUnless(isolated::isIsolatedSession)
                            sessionBuf.add(if (recovering) session else session.copy(warmupPending = true, parentSessionId = parentId))
                            if (sessionBuf.size >= IMPORT_BATCH) flushSessionsIfNeeded()
                        }
                    }
                }
                "message" -> obj["data"]?.let {
                    val message = json.decodeFromJsonElement(MessageEntity.serializer(), it)
                    val restored = if (isolated.isIsolatedSession(message.sessionId)) {
                        if (!isolated.shouldKeep(message)) {
                            skippedMiniPhoneMessageIds += message.id
                            skippedMiniPhoneMessages += 1
                            return@let
                        }
                        insertIsolatedSession(message.sessionId)
                        isolated.snapshot(message)
                    } else {
                        isolated.cleanOrdinaryMessage(message)
                    }
                    messageBuf.add(rebaseMessageAssets(restored))
                    if (messageBuf.size >= IMPORT_BATCH) flushMessagesIfNeeded()
                }
                else -> return ingestPrimaryExtension(type, obj)
            }
            return true
        }

        private suspend fun ingestPrimaryExtension(type: String, obj: JsonObject): Boolean {
            if (ingestPrimaryBase(type, obj)) return true
            return ingestPrimaryKnowledge(type, obj)
        }

        private suspend fun ingestPrimaryBase(type: String, obj: JsonObject): Boolean {
            when (type) {
                "assistant" -> obj["data"]?.let {
                    val assistant = json.decodeFromJsonElement(AssistantEntity.serializer(), it)
                    assistantBuf.add(
                        assistant.copy(
                            avatarImageUrl = BackupBinaryFiles.rebasePrivateFileReference(
                                assistant.avatarImageUrl,
                                context.filesDir,
                                context.packageName,
                            ),
                        ),
                    )
                    if (assistantBuf.size >= IMPORT_BATCH) {
                        flushBatch(
                            assistantBuf,
                        ) { batch -> db.withTransaction { db.assistantDao().insertAll(batch) } }
                    }
                }
                "assistantRoleRevision" -> obj["data"]?.let {
                    assistantRoleRevisionBuf.add(json.decodeFromJsonElement(AssistantRoleRevision.serializer(), it))
                    if (assistantRoleRevisionBuf.size >= IMPORT_BATCH) flushAssistantRoleRevisions()
                }
                "lorebook" -> obj["data"]?.let {
                    lorebookBuf.add(json.decodeFromJsonElement(LorebookEntity.serializer(), it))
                    if (lorebookBuf.size >= IMPORT_BATCH) {
                        flushBatch(
                            lorebookBuf,
                        ) { batch -> db.withTransaction { db.lorebookDao().insertAll(batch) } }
                    }
                }
                "skill" -> obj["data"]?.let {
                    skillBuf.add(json.decodeFromJsonElement(SkillEntity.serializer(), it))
                    if (skillBuf.size >= IMPORT_BATCH) {
                        flushBatch(
                            skillBuf,
                        ) { batch -> db.withTransaction { batch.forEach { db.skillDao().upsert(it) } } }
                    }
                }
                "artifact" -> obj["data"]?.let {
                    val artifact = json.decodeFromJsonElement(ArtifactEntity.serializer(), it)
                    if (artifact.sessionId in skippedMiniPhoneSessionIds) return@let
                    artifactBuf.add(artifact.copy(content = rebasePrivatePath(artifact.content)))
                    if (artifactBuf.size >= IMPORT_BATCH) {
                        flushSessionsIfNeeded()
                        flushBatch(artifactBuf) { batch ->
                            db.withTransaction {
                                batch.forEach { db.artifactDao().upsert(it) }
                            }
                        }
                    }
                }
                "quickMessage" -> obj["data"]?.let {
                    quickMsgBuf.add(json.decodeFromJsonElement(QuickMessageEntity.serializer(), it))
                    if (quickMsgBuf.size >= IMPORT_BATCH) {
                        flushBatch(
                            quickMsgBuf,
                        ) { batch -> db.withTransaction { db.quickMessageDao().insertAll(batch) } }
                    }
                }
                "promptInjection" -> obj["data"]?.let {
                    promptInjBuf.add(json.decodeFromJsonElement(PromptInjectionEntity.serializer(), it))
                    if (promptInjBuf.size >= IMPORT_BATCH) {
                        flushBatch(
                            promptInjBuf,
                        ) { batch -> db.withTransaction { db.promptInjectionDao().insertAll(batch) } }
                    }
                }
                "folder" -> obj["data"]?.let {
                    folderBuf.add(json.decodeFromJsonElement(FolderEntity.serializer(), it))
                    if (folderBuf.size >= IMPORT_BATCH) {
                        flushBatch(
                            folderBuf,
                        ) { batch -> db.withTransaction { batch.forEach { db.folderDao().insert(it) } } }
                    }
                }
                "groupChat" -> obj["data"]?.let {
                    groupChatBuf.add(json.decodeFromJsonElement(GroupChatEntity.serializer(), it))
                    if (groupChatBuf.size >= IMPORT_BATCH) {
                        flushBatch(groupChatBuf) { batch ->
                            db.withTransaction {
                                batch.forEach { db.groupChatDao().upsert(it) }
                            }
                        }
                    }
                }
                "groupChatMessage" -> obj["data"]?.let {
                    val message = json.decodeFromJsonElement(GroupChatMessageEntity.serializer(), it)
                    isolated.registerGroupMessage(message, context.packageName)
                    groupChatMsgBuf.add(rebaseGroupMessageAssets(message))
                    if (groupChatMsgBuf.size >= IMPORT_BATCH) {
                        flushBatch(groupChatMsgBuf) { batch ->
                            db.withTransaction {
                                db.groupChatMessageDao().insertAll(batch)
                            }
                        }
                    }
                }
                else -> return false
            }
            return true
        }

        private suspend fun flushScheduledTaskCreations() {
            flushBatch(schedCreationBuf) { batch ->
                db.withTransaction { batch.forEach { db.scheduledTaskDao().insertCreation(it) } }
            }
        }

        private suspend fun ingestPrimaryKnowledge(type: String, obj: JsonObject): Boolean {
            when (type) {
                "scheduledTask" -> obj["data"]?.let {
                    schedTaskBuf.add(json.decodeFromJsonElement(ScheduledTaskEntity.serializer(), it))
                    if (schedTaskBuf.size >= IMPORT_BATCH) {
                        flushBatch(schedTaskBuf) { batch ->
                            db.withTransaction {
                                batch.forEach { db.scheduledTaskDao().upsert(it) }
                            }
                        }
                    }
                }
                "scheduledTaskCreation" -> obj["data"]?.let {
                    schedCreationBuf.add(json.decodeFromJsonElement(ScheduledTaskCreationEntity.serializer(), it))
                    if (schedCreationBuf.size >= IMPORT_BATCH) flushScheduledTaskCreations()
                }
                "scheduledTaskExecution" -> obj["data"]?.let {
                    schedExecBuf.add(json.decodeFromJsonElement(ScheduledTaskExecutionEntity.serializer(), it))
                    if (schedExecBuf.size >= IMPORT_BATCH) {
                        flushBatch(schedExecBuf) { batch ->
                            db.withTransaction {
                                batch.forEach { db.scheduledTaskExecutionDao().insert(it) }
                            }
                        }
                    }
                }
                "knowledgeDoc" -> obj["data"]?.let {
                    knowDocBuf.add(json.decodeFromJsonElement(KnowledgeDocEntity.serializer(), it))
                    if (knowDocBuf.size >= IMPORT_BATCH) {
                        flushBatch(knowDocBuf) { batch ->
                            db.withTransaction {
                                batch.forEach { db.knowledgeDocDao().upsert(it) }
                            }
                        }
                    }
                }
                "knowledgeStudyTopic" -> obj["data"]?.let {
                    db.knowledgeStudyTopicDao().insert(json.decodeFromJsonElement(KnowledgeStudyTopicEntity.serializer(), it))
                }
                "knowledgeChunk" -> obj["data"]?.let {
                    knowChunkBuf.add(json.decodeFromJsonElement(KnowledgeChunkEntity.serializer(), it))
                    if (knowChunkBuf.size >= IMPORT_BATCH) {
                        flushBatch(
                            knowChunkBuf,
                        ) { batch -> db.withTransaction { db.knowledgeChunkDao().insertAll(batch) } }
                    }
                }
                "knowledgeV2Portable" -> obj["data"]?.let {
                    knowledgeV2PortableBuf = json.decodeFromJsonElement(
                        io.zer0.muse.knowledge.backup.KnowledgePortableBackup.serializer(),
                        it,
                    )
                }
                "experience" -> obj["data"]?.let {
                    experienceBuf.add(json.decodeFromJsonElement(ExperienceEntity.serializer(), it))
                    if (experienceBuf.size >= IMPORT_BATCH) {
                        flushBatch(experienceBuf) { batch ->
                            db.withTransaction {
                                batch.forEach { db.experienceDao().upsert(it) }
                            }
                        }
                    }
                }
                "milestone" -> obj["data"]?.let {
                    milestoneBuf.add(json.decodeFromJsonElement(MilestoneEntity.serializer(), it))
                    if (milestoneBuf.size >= IMPORT_BATCH) {
                        flushBatch(milestoneBuf) { batch ->
                            db.withTransaction {
                                batch.forEach { db.milestoneDao().upsert(it) }
                            }
                        }
                    }
                }
                "agentMessage" -> obj["data"]?.let {
                    agentMsgBuf.add(json.decodeFromJsonElement(AgentMessageEntity.serializer(), it))
                    if (agentMsgBuf.size >= IMPORT_BATCH) {
                        flushBatch(agentMsgBuf) { batch ->
                            db.withTransaction {
                                batch.forEach { db.agentMessageDao().upsert(it) }
                            }
                        }
                    }
                }
                else -> return false
            }
            return true
        }

        private suspend fun ingestExtendedRecord(type: String, obj: JsonObject) {
            if (ingestExtendedConversation(type, obj)) return
            if (ingestExtendedKnowledge(type, obj)) return
            if (ingestExtendedProactive(type, obj)) return
            ingestExtendedTail(type, obj)
        }

        private suspend fun ingestExtendedConversation(type: String, obj: JsonObject): Boolean {
            when (type) {
                "quickNote" -> obj["data"]?.let {
                    quickNoteBuf.add(json.decodeFromJsonElement(io.zer0.muse.data.quicknote.QuickNoteEntity.serializer(), it))
                    if (quickNoteBuf.size >= IMPORT_BATCH) {
                        flushBatch(quickNoteBuf) { batch ->
                            db.withTransaction {
                                batch.forEach { db.quickNoteDao().upsert(it) }
                            }
                        }
                    }
                }
                "worldBookEntry" -> obj["data"]?.let {
                    worldBookBuf.add(json.decodeFromJsonElement(io.zer0.muse.worldbook.WorldBookEntryEntity.serializer(), it))
                    if (worldBookBuf.size >= IMPORT_BATCH) {
                        flushBatch(worldBookBuf) { batch ->
                            db.withTransaction {
                                batch.forEach { db.worldBookDao().upsert(it) }
                            }
                        }
                    }
                }
                "conversationEvent" -> obj["data"]?.let {
                    val event = json.decodeFromJsonElement(ConversationEventEntity.serializer(), it)
                    if (event.sessionId in skippedMiniPhoneSessionIds) return@let
                    convEventBuf.add(event)
                    if (convEventBuf.size >= IMPORT_BATCH) {
                        flushSessionsIfNeeded()
                        flushBatch(convEventBuf) { batch ->
                            db.withTransaction {
                                db.conversationEventDao().insertAll(batch)
                            }
                        }
                    }
                }
                "conversationTurn" -> obj["data"]?.let {
                    val turn = json.decodeFromJsonElement(ConversationTurnEntity.serializer(), it)
                    if (turn.sessionId in skippedMiniPhoneSessionIds) {
                        skippedMiniPhoneTurnIds += turn.turnId
                        return@let
                    }
                    convTurnBuf.add(turn)
                    if (convTurnBuf.size >= IMPORT_BATCH) {
                        flushConversationTurnsIfNeeded()
                    }
                }
                "conversationCommandReceipt" -> obj["data"]?.let {
                    conversationCommandReceiptBuf.add(
                        json.decodeFromJsonElement(
                            io.zer0.muse.data.conversation.ConversationCommandReceiptEntity.serializer(),
                            it,
                        ),
                    )
                    if (conversationCommandReceiptBuf.size >= IMPORT_BATCH) {
                        flushBatch(conversationCommandReceiptBuf) { batch ->
                            db.withTransaction {
                                batch.forEach { db.conversationCommandReceiptDao().insert(it) }
                            }
                        }
                    }
                }
                "conversationSelection" -> obj["data"]?.let {
                    conversationSelectionBuf.add(
                        json.decodeFromJsonElement(
                            io.zer0.muse.data.conversation.ConversationSelectionEntity.serializer(),
                            it,
                        ),
                    )
                    if (conversationSelectionBuf.size >= IMPORT_BATCH) {
                        flushBatch(conversationSelectionBuf) { batch ->
                            db.withTransaction {
                                batch.forEach { db.conversationSelectionDao().insert(it) }
                            }
                        }
                    }
                }
                else -> return false
            }
            return true
        }

        private suspend fun ingestExtendedKnowledge(type: String, obj: JsonObject): Boolean {
            when (type) {
                "conversationDisplaySlot" -> obj["data"]?.let {
                    val slot = json.decodeFromJsonElement(
                        io.zer0.muse.data.conversation.ConversationDisplaySlotEntity.serializer(),
                        it,
                    )
                    if (slot.sessionId in skippedMiniPhoneSessionIds) return@let
                    conversationDisplaySlotBuf.add(slot)
                    if (conversationDisplaySlotBuf.size >= IMPORT_BATCH) {
                        flushSessionsIfNeeded()
                        flushBatch(conversationDisplaySlotBuf) { batch ->
                            db.withTransaction {
                                batch.forEach { db.conversationDisplaySlotDao().upsert(it) }
                            }
                        }
                    }
                }
                "messagePart" -> obj["data"]?.let {
                    val part = json.decodeFromJsonElement(MessagePartEntity.serializer(), it)
                    if (part.messageId in skippedMiniPhoneMessageIds) return@let
                    messagePartBuf.add(part)
                    if (messagePartBuf.size >= IMPORT_BATCH) {
                        flushMessagesIfNeeded()
                        flushBatch(
                            messagePartBuf,
                        ) { batch -> db.withTransaction { db.messagePartDao().upsertAll(batch) } }
                    }
                }
                "messageOutbox" -> obj["data"]?.let {
                    val outbox = json.decodeFromJsonElement(MessageOutboxEntity.serializer(), it)
                    if (outbox.sessionId in skippedMiniPhoneSessionIds) return@let
                    isolated.registerOutbox(outbox, retained = true)
                    messageOutboxBuf.add(outbox)
                    if (messageOutboxBuf.size >= IMPORT_BATCH) {
                        flushSessionsIfNeeded()
                        flushBatch(messageOutboxBuf) { batch ->
                            db.withTransaction {
                                batch.forEach { db.messageOutboxDao().upsert(it) }
                            }
                        }
                    }
                }
                "translateHistory" -> obj["data"]?.let {
                    translateHistoryBuf.add(json.decodeFromJsonElement(TranslateHistoryEntity.serializer(), it))
                    if (translateHistoryBuf.size >= IMPORT_BATCH) {
                        flushBatch(translateHistoryBuf) { batch ->
                            db.withTransaction {
                                batch.forEach { db.translateHistoryDao().insert(it) }
                            }
                        }
                    }
                }
                "knowledgeBase" -> obj["data"]?.let {
                    knowledgeBaseBuf.add(json.decodeFromJsonElement(KnowledgeBaseEntity.serializer(), it))
                    if (knowledgeBaseBuf.size >= IMPORT_BATCH) {
                        flushBatch(knowledgeBaseBuf) { batch ->
                            db.withTransaction {
                                batch.forEach { db.knowledgeBaseDao().upsert(it) }
                            }
                        }
                    }
                }
                // AUD-20261011-NDJSON-FOLDERS: 与导出侧 writeTypedLines("knowledgeFolder") 对应,
                // 先于 knowledgeDoc/knowledgeChunk flush,保证外键/关联语义与导出顺序一致。
                "knowledgeFolder" -> obj["data"]?.let {
                    knowledgeFolderBuf.add(
                        json.decodeFromJsonElement(
                            io.zer0.muse.data.knowledge.KnowledgeFolderEntity.serializer(),
                            it,
                        ),
                    )
                    if (knowledgeFolderBuf.size >= IMPORT_BATCH) {
                        flushBatch(knowledgeFolderBuf) { batch ->
                            db.withTransaction {
                                batch.forEach { db.knowledgeFolderDao().upsert(it) }
                            }
                        }
                    }
                }
                else -> return false
            }
            return true
        }

        private suspend fun ingestExtendedProactive(type: String, obj: JsonObject): Boolean {
            when (type) {
                "subagentThread" -> obj["data"]?.let {
                    subagentThreadBuf.add(json.decodeFromJsonElement(SubagentThreadEntity.serializer(), it))
                    if (subagentThreadBuf.size >= IMPORT_BATCH) {
                        flushBatch(subagentThreadBuf) { batch ->
                            db.withTransaction {
                                batch.forEach { db.subagentThreadDao().upsert(it) }
                            }
                        }
                    }
                }
                "toolRound" -> obj["data"]?.let {
                    val toolRound = json.decodeFromJsonElement(ToolRoundEntity.serializer(), it)
                    if (toolRound.turnId in skippedMiniPhoneTurnIds) return@let
                    toolRoundBuf.add(toolRound)
                    if (toolRoundBuf.size >= IMPORT_BATCH) {
                        flushConversationTurnsIfNeeded()
                        flushBatch(
                            toolRoundBuf,
                        ) { batch -> db.withTransaction { db.toolRoundDao().upsertAll(batch) } }
                    }
                }
                "sessionBranchHead" -> obj["data"]?.let {
                    val head = json.decodeFromJsonElement(SessionBranchHeadEntity.serializer(), it)
                    if (head.sessionId in skippedMiniPhoneSessionIds) return@let
                    sessionBranchHeadBuf.add(head)
                    if (sessionBranchHeadBuf.size >= IMPORT_BATCH) {
                        flushSessionsIfNeeded()
                        flushBatch(sessionBranchHeadBuf) { batch ->
                            db.withTransaction {
                                batch.forEach { db.sessionBranchHeadDao().upsert(it) }
                            }
                        }
                    }
                }
                // v2.6.7 fix (AUDIT F1): 恢复待办与角色关系。
                // 清空阶段已 deleteAll，此处必须回填，否则导出内容被丢弃。
                "sessionTodo" -> obj["data"]?.let {
                    sessionTodoBuf.add(
                        json.decodeFromJsonElement(
                            io.zer0.muse.data.todo.SessionTodoEntity.serializer(),
                            it,
                        ),
                    )
                    if (sessionTodoBuf.size >= IMPORT_BATCH) {
                        flushBatch(sessionTodoBuf) { batch ->
                            db.withTransaction { batch.forEach { db.sessionTodoDao().upsert(it) } }
                        }
                    }
                }
                "sessionTerm" -> obj["data"]?.let {
                    sessionTermBuf.add(
                        json.decodeFromJsonElement(
                            io.zer0.muse.data.terms.SessionTermEntity.serializer(),
                            it,
                        ),
                    )
                    if (sessionTermBuf.size >= IMPORT_BATCH) {
                        flushBatch(sessionTermBuf) { batch ->
                            db.withTransaction { batch.forEach { db.sessionTermDao().upsert(it) } }
                        }
                    }
                }
                "pendingThought" -> obj["data"]?.let {
                    pendingThoughtBuf.add(
                        json.decodeFromJsonElement(
                            io.zer0.muse.data.proactive.PendingThoughtEntity.serializer(),
                            it,
                        ),
                    )
                    if (pendingThoughtBuf.size >= IMPORT_BATCH) {
                        flushBatch(pendingThoughtBuf) { batch ->
                            db.withTransaction { batch.forEach { db.pendingThoughtDao().upsert(it) } }
                        }
                    }
                }
                else -> return false
            }
            return true
        }

        private suspend fun ingestExtendedTail(type: String, obj: JsonObject) {
            when (type) {
                "proactiveOutcome" -> obj["data"]?.let {
                    proactiveOutcomeBuf.add(
                        json.decodeFromJsonElement(
                            io.zer0.muse.data.proactive.ProactiveOutcomeEntity.serializer(),
                            it,
                        ),
                    )
                    if (proactiveOutcomeBuf.size >= IMPORT_BATCH) {
                        flushBatch(proactiveOutcomeBuf) { batch ->
                            db.withTransaction { batch.forEach { db.proactiveOutcomeDao().upsert(it) } }
                        }
                    }
                }
                "proactiveRelation" -> obj["data"]?.let {
                    proactiveRelationBuf.add(
                        json.decodeFromJsonElement(
                            io.zer0.muse.data.proactive.ProactiveRelationEntity.serializer(),
                            it,
                        ),
                    )
                    if (proactiveRelationBuf.size >= IMPORT_BATCH) {
                        flushBatch(proactiveRelationBuf) { batch ->
                            db.withTransaction { batch.forEach { db.proactiveRelationDao().upsert(it) } }
                        }
                    }
                }
                "sessionProactivePreference" -> obj["data"]?.let {
                    val pref = json.decodeFromJsonElement(
                        io.zer0.muse.proactive.SessionProactivePreferenceEntity.serializer(),
                        it,
                    )
                    if (pref.sessionId in skippedMiniPhoneSessionIds) return@let
                    sessionProactivePreferenceBuf.add(pref)
                    if (sessionProactivePreferenceBuf.size >= IMPORT_BATCH) {
                        flushSessionsIfNeeded()
                        flushBatch(sessionProactivePreferenceBuf) { batch ->
                            db.withTransaction {
                                batch.forEach { db.sessionProactivePreferenceDao().upsert(it) }
                            }
                        }
                    }
                }
                "assistantRelationship" -> obj["data"]?.let {
                    assistantRelationshipBuf.add(
                        json.decodeFromJsonElement(
                            io.zer0.muse.data.relationship.AssistantRelationshipEntity.serializer(),
                            it,
                        ),
                    )
                    if (assistantRelationshipBuf.size >= IMPORT_BATCH) {
                        flushBatch(assistantRelationshipBuf) { batch ->
                            db.withTransaction {
                                batch.forEach { db.assistantRelationshipDao().upsert(it) }
                            }
                        }
                    }
                }
                "groupChatMemory" -> obj["data"]?.let {
                    groupChatMemoryBuf.add(json.decodeFromJsonElement(GroupChatMemoryEntity.serializer(), it))
                    if (groupChatMemoryBuf.size >= IMPORT_BATCH) {
                        flushBatch(groupChatMemoryBuf) { batch ->
                            db.withTransaction {
                                batch.forEach { db.groupChatMemoryDao().insert(it) }
                            }
                        }
                    }
                }
                // v2.6.8: 卡片实体。停靠槽位有唯一索引，分批 flush 时要先校验重复，
                // 否则会在 SQLite 层抛 "UNIQUE constraint failed"，排障看不出是备份数据坏了。
                "cardEntity" -> obj["data"]?.let {
                    cardEntityBuf.add(json.decodeFromJsonElement(CardEntityRecord.serializer(), it))
                    if (cardEntityBuf.size >= IMPORT_BATCH) {
                        flushBatch(cardEntityBuf) { batch ->
                            db.withTransaction { db.appendCardEntities(batch) }
                        }
                    }
                }
                else -> obj["data"]?.let { data ->
                    restoreSupplementalMuseRecord(type, data, backlogRestoreAt)
                }
            }
        }

        fun logSkippedMiniPhoneSummary() {
            // 跳过不是静默行为:旧小手机会话被丢弃时要留下痕迹
            if (skippedMiniPhoneSessions > 0) {
                Logger.w(
                    "BackupService",
                    "跳过 $skippedMiniPhoneSessions 条旧小手机会话及其 $skippedMiniPhoneMessages 条消息" +
                        "（该功能已下线，不再作为普通会话恢复）",
                )
            }
        }

        suspend fun flushAllRemaining() {
            flushCoreRemaining()
            flushExtendedRemaining()
            restoreKnowledgeV2Portable()
        }

        private suspend fun flushCoreRemaining() {
            flushSessionsIfNeeded()
            flushMessagesIfNeeded()
            // v3: flush 扩展表
            flushBatch(assistantBuf) { batch -> db.withTransaction { db.assistantDao().insertAll(batch) } }
            flushAssistantRoleRevisions()
            flushBatch(lorebookBuf) { batch -> db.withTransaction { db.lorebookDao().insertAll(batch) } }
            flushBatch(skillBuf) { batch -> db.withTransaction { batch.forEach { db.skillDao().upsert(it) } } }
            flushBatch(artifactBuf) { batch -> db.withTransaction { batch.forEach { db.artifactDao().upsert(it) } } }
            flushBatch(quickMsgBuf) { batch -> db.withTransaction { db.quickMessageDao().insertAll(batch) } }
            flushBatch(promptInjBuf) { batch -> db.withTransaction { db.promptInjectionDao().insertAll(batch) } }
            flushBatch(folderBuf) { batch -> db.withTransaction { batch.forEach { db.folderDao().insert(it) } } }
            flushBatch(groupChatBuf) { batch -> db.withTransaction { batch.forEach { db.groupChatDao().upsert(it) } } }
            flushBatch(groupChatMsgBuf) { batch -> db.withTransaction { db.groupChatMessageDao().insertAll(batch) } }
            flushBatch(schedTaskBuf) { batch -> db.withTransaction { batch.forEach { db.scheduledTaskDao().upsert(it) } } }
            flushBatch(schedExecBuf) { batch -> db.withTransaction { batch.forEach { db.scheduledTaskExecutionDao().insert(it) } } }
            flushScheduledTaskCreations()
            flushBatch(knowDocBuf) { batch -> db.withTransaction { batch.forEach { db.knowledgeDocDao().upsert(it) } } }
            flushBatch(knowChunkBuf) { batch -> db.withTransaction { db.knowledgeChunkDao().insertAll(batch) } }
            flushBatch(experienceBuf) { batch -> db.withTransaction { batch.forEach { db.experienceDao().upsert(it) } } }
            flushBatch(milestoneBuf) { batch -> db.withTransaction { batch.forEach { db.milestoneDao().upsert(it) } } }
            flushBatch(agentMsgBuf) { batch -> db.withTransaction { batch.forEach { db.agentMessageDao().upsert(it) } } }
        }

        private suspend fun flushAssistantRoleRevisions() {
            if (assistantRoleRevisionBuf.isEmpty()) return
            flushBatch(assistantBuf) { batch -> db.assistantDao().insertAll(batch) }
            flushBatch(assistantRoleRevisionBuf) { batch -> db.assistantRoleRevisionDao().insertAll(batch) }
        }

        private suspend fun flushExtendedRemaining() {
            flushConversationTail()
            flushStateTail()
            flushProactiveTail()
        }

        private suspend fun flushConversationTail() {
            // P0-10: 此前缺失的实体
            flushBatch(quickNoteBuf) { batch -> db.withTransaction { batch.forEach { db.quickNoteDao().upsert(it) } } }
            flushBatch(worldBookBuf) { batch -> db.withTransaction { batch.forEach { db.worldBookDao().upsert(it) } } }
            flushBatch(convEventBuf) { batch -> db.withTransaction { db.conversationEventDao().insertAll(batch) } }
            flushConversationTurnsIfNeeded()
            flushBatch(messagePartBuf) { batch -> db.withTransaction { db.messagePartDao().upsertAll(batch) } }
            flushBatch(messageOutboxBuf) { batch -> db.withTransaction { batch.forEach { db.messageOutboxDao().upsert(it) } } }
            flushBatch(translateHistoryBuf) { batch -> db.withTransaction { batch.forEach { db.translateHistoryDao().insert(it) } } }
            flushBatch(knowledgeBaseBuf) { batch -> db.withTransaction { batch.forEach { db.knowledgeBaseDao().upsert(it) } } }
            // AUD-20261011-NDJSON-FOLDERS: 剩余缓冲 flush(与知识库同组,事务内落库)
            flushBatch(knowledgeFolderBuf) { batch ->
                db.withTransaction { batch.forEach { db.knowledgeFolderDao().upsert(it) } }
            }
            flushBatch(subagentThreadBuf) { batch -> db.withTransaction { batch.forEach { db.subagentThreadDao().upsert(it) } } }
            flushBatch(toolRoundBuf) { batch -> db.withTransaction { db.toolRoundDao().upsertAll(batch) } }
            flushBatch(sessionBranchHeadBuf) { batch -> db.withTransaction { batch.forEach { db.sessionBranchHeadDao().upsert(it) } } }
        }

        private suspend fun flushStateTail() {
            flushBatch(conversationCommandReceiptBuf) { batch ->
                db.withTransaction { batch.forEach { db.conversationCommandReceiptDao().insert(it) } }
            }
            flushBatch(conversationSelectionBuf) { batch ->
                db.withTransaction { batch.forEach { db.conversationSelectionDao().insert(it) } }
            }
            flushBatch(conversationDisplaySlotBuf) { batch ->
                db.withTransaction { batch.forEach { db.conversationDisplaySlotDao().upsert(it) } }
            }
            flushBatch(groupChatMemoryBuf) { batch -> db.withTransaction { batch.forEach { db.groupChatMemoryDao().insert(it) } } }
            // v2.6.7 fix (AUDIT F1): 尾部 flush 待办与角色关系。
        }

        private suspend fun flushProactiveTail() {
            flushBatch(sessionTodoBuf) { batch -> db.withTransaction { batch.forEach { db.sessionTodoDao().upsert(it) } } }
            // v2.6.9: 主动消息三表尾部 flush。
            // v2.7.x(E2): 术语尾部 flush —— 分批读到的尾巴必须落库，否则末批术语会丢。
            flushBatch(sessionTermBuf) { batch -> db.withTransaction { batch.forEach { db.sessionTermDao().upsert(it) } } }
            flushBatch(pendingThoughtBuf) { batch ->
                db.withTransaction { batch.forEach { db.pendingThoughtDao().upsert(it) } }
            }
            flushBatch(proactiveOutcomeBuf) { batch ->
                db.withTransaction { batch.forEach { db.proactiveOutcomeDao().upsert(it) } }
            }
            flushBatch(proactiveRelationBuf) { batch ->
                db.withTransaction { batch.forEach { db.proactiveRelationDao().upsert(it) } }
            }
            flushBatch(sessionProactivePreferenceBuf) { batch ->
                db.withTransaction {
                    batch.forEach { db.sessionProactivePreferenceDao().upsert(it) }
                }
            }
            flushBatch(assistantRelationshipBuf) { batch ->
                db.withTransaction { batch.forEach { db.assistantRelationshipDao().upsert(it) } }
            }
            // v2.6.8: 卡片实体尾部 flush（停靠卡与未停靠卡同一顺序写回）。
            flushBatch(cardEntityBuf) { batch ->
                db.withTransaction { db.appendCardEntities(batch) }
            }
        }

        private suspend fun restoreKnowledgeV2Portable() {
            // R9: 恢复知识库 V2 便携备份(同一 MuseDb 事务;失败随整体回滚)。
            knowledgeV2PortableBuf?.let { portable ->
                val report = io.zer0.muse.knowledge.backup.KnowledgePortableBackupService(
                    v2Dao = db.knowledgeV2Dao(),
                    folderDao = db.knowledgeFolderV2Dao(),
                    jobDao = db.knowledgeJobDao(),
                ).restore(portable)
                check(report.success) { "知识库 V2 恢复失败: ${report.failureReason}" }
            }
        }
    }

    /**
     * 叠加导入：把 NDJSON 备份里的对话记录并入本机，不删除任何现有数据。
     *
     * 与覆盖导入的关键差别：
     * - 不清空任何表，也不碰助手/技能/知识库/自动化/设置/记忆；
     * - 每条会话与消息都换新 id（见 [BackupMergeImporter]），所以同一份备份
     *   导两次会得到两份副本，而不是互相覆盖；
     * - 任务资料跨越文件、设置与会话库，发布前单独持久化补偿信息。
     */
    private suspend fun applyNdJsonMerge(file: File): Pair<Int, Int> =
        BackupStreamFiles.Staging(context.cacheDir, context.filesDir).use { staged ->
            BackupMergeAttachments(context.filesDir, context.packageName, staged).use { attachments ->
                applyNdJsonMerge(file, staged, attachments)
            }
        }

    private suspend fun recoverTaskMerge(entry: RestoreJournal.Entry): Boolean {
        if (entry.phase == RestoreJournal.Phase.PREPARING) {
            restoreJournal.complete(entry)
            restoreStagingStore.cleanup(entry)
            return false
        }
        val state = restoreStagingStore.readTaskMerge(entry)
        // 新会话与其余行在同一个事务中落库，可判别进程退出时是否已经提交。
        val committed = state.transactionSession?.let { db.sessionDao().getById(it) != null } == true
        if (!committed) {
            io.zer0.muse.quicktask.QuickTaskStore(context).restoreLocalLibrary(state.previous)
            state.added.forEach { path ->
                require(path.startsWith(BackupStreamFiles.inboxPrefix))
                val target = requireNotNull(BackupBinaryFiles.resolveTarget(context.filesDir, path))
                java.nio.file.Files.deleteIfExists(target.toPath())
            }
        }
        restoreJournal.complete(entry)
        restoreStagingStore.cleanup(entry)
        return committed
    }

    private suspend fun forEachMergeRecord(file: File, read: suspend (String, JsonObject) -> Unit) {
        file.validatedBackupInput().backupReader().use { reader ->
            for (line in backupLines(reader)) {
                if (line.isBlank()) continue
                val record = decodeBackupRecord(line)
                val type = (record["type"] as? JsonPrimitive)?.contentOrNull ?: error("备份记录缺少类型")
                read(type, record)
            }
        }
    }

    private suspend fun applyNdJsonMerge(
        file: File,
        staged: BackupStreamFiles.Staging,
        attachments: BackupMergeAttachments,
    ): Pair<Int, Int> {
        lastImportSummary = null
        val importer = BackupMergeImporter(db)
        val quickTasks = mutableMapOf<String, String>()
        forEachMergeRecord(file) { type, record ->
            staged.read(type, record)
            if (type == "binaryFile") {
                val path = (record["path"] as? JsonPrimitive)?.contentOrNull ?: error("备份附件缺少路径")
                val content = (record["content"] as? JsonPrimitive)?.contentOrNull ?: error("备份附件缺少内容")
                staged.putLegacyFile(path, content)
            }
            if (type == "fileStore" && (record["name"] as? JsonPrimitive)?.contentOrNull == QUICK_TASK_RECORD) {
                addFileStoreRecord(record, quickTasks)
            }
        }
        staged.requireComplete()
        val quickTaskSnapshot = quickTasks[QUICK_TASK_RECORD]
        val decodedQuickTasks = quickTaskSnapshot?.let(io.zer0.muse.quicktask.QuickTaskStore::decodeSnapshot)
        val hasQuickTasks = decodedQuickTasks?.let {
            it.receipts.isNotEmpty() || it.templates.isNotEmpty() || it.calendarLead != null || it.materials.isNotEmpty()
        } == true
        var journal: RestoreJournal.Entry? = null
        val sourceDigest = if (hasQuickTasks) {
            val digest = java.security.MessageDigest.getInstance("SHA-256")
            file.validatedBackupInput().use { input ->
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val count = input.read(buffer)
                    if (count < 0) break
                    digest.update(buffer, 0, count)
                }
            }
            digest.digest().joinToString("") { "%02x".format(it) }
        } else ""
        val (result, restoredQuickTasks) = try {
            val merged = db.withTransaction {
                val chats = importer.commit(
                    readRecords = { expected, consume ->
                        forEachMergeRecord(file) { type, record -> if (type == expected) consume(record) }
                    },
                    attachments = attachments,
                )
                val taskLibrary = if (hasQuickTasks) {
                    val materials = decodedQuickTasks.materials.filterNot { material ->
                        material.chatSessionId?.let(importer::isPrivateConversation) == true
                    }
                    val names = materials.flatMapTo(mutableSetOf()) { material ->
                        material.files.map { BackupStreamFiles.inboxPrefix + it.hash }
                    }
                    val sessionIds = materials.mapNotNull { it.chatSessionId }.distinct()
                        .associateWith { importer.importedConversationId(it) }
                    io.zer0.muse.quicktask.QuickTaskStore(context).restoreSnapshot(
                        isolateQuickTaskSnapshot(quickTaskSnapshot, importer::isPrivateConversation),
                        merge = true,
                        beforeMerge = { previous ->
                            val added = names.filter(staged::containsFile).filter { path ->
                                val target = requireNotNull(BackupBinaryFiles.resolveTarget(context.filesDir, path))
                                if (target.exists()) {
                                    check(target.isFile && Hashing.sha256Hex(target) == target.name)
                                    false
                                } else {
                                    true
                                }
                            }
                            val entry = restoreJournal.begin(
                                "merge-${UUID.randomUUID()}",
                                sourceDigest,
                                PORTABLE_BACKUP_VERSION,
                                RestoreJournal.RecoveryFormat.TASK_MERGE,
                            )
                            journal = entry
                            restoreStagingStore.writeTaskMerge(
                                entry,
                                RestoreStagingStore.TaskMergeRecovery(
                                    previous,
                                    added,
                                    importer.transactionSession,
                                ),
                            )
                            journal = restoreJournal.advance(entry, RestoreJournal.Phase.COMMITTING)
                            staged.publish { it in added }
                        },
                        resolveImportedSession = sessionIds::get,
                    )
                } else {
                    null
                }
                chats to taskLibrary
            }
            attachments.commit()
            journal?.let {
                restoreJournal.complete(it)
                restoreStagingStore.cleanup(it)
            }
            merged
        } catch (error: Throwable) {
            withContext(kotlinx.coroutines.NonCancellable) {
                journal?.let { entry ->
                    try {
                        if (recoverTaskMerge(entry)) attachments.commit()
                    } catch (rollbackError: Throwable) {
                        io.zer0.common.ProcessWriteGate.lockAfterFailedRecovery()
                        error.addSuppressed(rollbackError)
                    }
                }
            }
            throw error
        }
        if (result.first == 0 && !hasQuickTasks) {
            // 备份里一条对话都没有（例如只有供应商配置的备份）：明确告知，不要假装成功。
            error(context.getString(R.string.settings_backup_merge_nothing_to_import))
        }
        lastImportSummary = BackupImportSummary(
            mode = BackupImportMode.MERGE,
            sessions = result.first,
            messages = result.second,
            skippedMiniPhoneSessions = importer.skippedMiniPhoneSessions,
            skippedMiniPhoneMessages = importer.skippedMiniPhoneMessages,
            quickTaskReceipts = restoredQuickTasks?.receipts?.size ?: 0,
            quickTaskTemplates = restoredQuickTasks?.templates?.size ?: 0,
            quickTaskMaterials = restoredQuickTasks?.materials?.size ?: 0,
        )
        Logger.i("BackupService", "合并导入完成: ${result.first} 会话, ${result.second} 消息")
        return result
    }

    private suspend fun verifyRestoreIndexes(checkFacts: Boolean = true) {
        withContext(Dispatchers.IO) {
            sessionRepository.verifySearchIndexBeforeRestore()
            if (checkFacts) {
                factDb.openHelper.writableDatabase
                    .query("SELECT fact_id FROM facts_fts WHERE facts_fts MATCH 'mulinsnapshotftsprobe' LIMIT 1")
                    .use { it.moveToFirst() }
            }
        }
    }

    private suspend fun applyNdJsonStreamingWithImageCleanup(file: File, version: Int): Pair<Int, Int> {
        val isolated = inspectLegacyNdJson(file, version)
        currentCoroutineContext()[RestoreProgress]?.report(50)
        verifyRestoreIndexes()
        return restoreAndPruneMessageImages(
            imageStore = messageImageStore,
            restore = { applyNdJsonStreamingWithRecovery(file, version, isolated) },
            readReferencedPaths = { readReferencedMessageImagePaths() },
        )
    }

    /**
     * NDJSON 导入的跨库恢复包装。
     *
     * NDJSON 正文不能复用单 JSON staging；这里先把当前状态以 NDJSON 流式写入
     * 持久化 recovery point，再执行目标导入。任一独立数据库或 FTS 步骤失败，
     * 都从该恢复点流式回滚。
     */
    private suspend fun applyNdJsonStreamingWithRecovery(
        file: File,
        version: Int,
        isolated: LegacyMiniFavoriteRestore,
    ): Pair<Int, Int> {
        ArchivePrivacy.requireReplaceable(context.filesDir)
        val journalEntry = restoreJournal.begin(
            restoreId = "restore-${UUID.randomUUID()}",
            sourceHash = "ndjson-${UUID.randomUUID()}",
            backupVersion = version,
            recoveryFormat = RestoreJournal.RecoveryFormat.NDJSON,
        )
        var currentJournal = journalEntry
        return try {
            currentJournal = restoreJournal.advance(currentJournal, RestoreJournal.Phase.STAGING)
            captureLocalRecoveryCredentials(currentJournal)
            restoreStagingStore.writeSnapshot(currentJournal) { writer, sealedOutput ->
                writeNdJsonSnapshot(writer, recoveryPoint = true, protectedOutput = sealedOutput)
            }
            currentJournal = restoreJournal.advance(currentJournal, RestoreJournal.Phase.VALIDATING)
            currentJournal = restoreJournal.advance(currentJournal, RestoreJournal.Phase.COMMITTING)
            currentCoroutineContext()[RestoreProgress]?.report(55)
            val result = applyNdJsonStreaming(file, isolated)
            currentJournal = restoreJournal.advance(
                currentJournal,
                RestoreJournal.Phase.REBUILDING,
                completedStores = setOf(
                    RestoreJournal.Store.MUSE_DB,
                    RestoreJournal.Store.MEMORY_DB,
                    RestoreJournal.Store.FACT_DB,
                    RestoreJournal.Store.SETTINGS,
                    RestoreJournal.Store.FTS,
                ),
            )
            restoreJournal.complete(currentJournal)
            restoreStagingStore.cleanup(currentJournal)
            result
        } catch (e: kotlin.coroutines.cancellation.CancellationException) {
            handleNdJsonRestoreFailure(currentJournal, e)
            throw e
        } catch (e: Exception) {
            handleNdJsonRestoreFailure(currentJournal, e)
            throw e
        }
    }

    private fun discardUncommittedRestore(entry: RestoreJournal.Entry): Boolean {
        if (entry.phase !in setOf(RestoreJournal.Phase.PREPARING, RestoreJournal.Phase.STAGING, RestoreJournal.Phase.VALIDATING)) {
            return false
        }
        restoreJournal.complete(entry)
        restoreStagingStore.cleanup(entry)
        return true
    }

    private suspend fun handleNdJsonRestoreFailure(entry: RestoreJournal.Entry, error: Throwable) {
        if (discardUncommittedRestore(entry)) return
        val rollbackFailure = rollbackNdJsonRestore(entry, error) ?: return
        io.zer0.common.ProcessWriteGate.lockAfterFailedRecovery()
        runCatching { restoreJournal.fail(entry, error) }
            .onFailure { Logger.e("BackupService", "无法更新恢复账本，写入保持锁定", it) }
        throw IllegalStateException("恢复失败且无法回滚，应用已暂停写入。请重启应用以修复数据。", error).apply {
            addSuppressed(rollbackFailure)
        }
    }

    private suspend fun rollbackNdJsonRestore(entry: RestoreJournal.Entry, originalError: Throwable): Throwable? =
        withContext(kotlinx.coroutines.NonCancellable) {
            try {
                Logger.w("BackupService", "NDJSON 恢复失败,回滚持久化恢复点: ${originalError.javaClass.simpleName}")
                var rollbackJournal = restoreJournal.advance(entry, RestoreJournal.Phase.ROLLING_BACK)
                restoreNdJsonRecoveryPoint(entry)
                rollbackJournal = restoreJournal.advance(
                    rollbackJournal,
                    RestoreJournal.Phase.REBUILDING,
                    completedStores = setOf(
                        RestoreJournal.Store.MUSE_DB,
                        RestoreJournal.Store.MEMORY_DB,
                        RestoreJournal.Store.FACT_DB,
                        RestoreJournal.Store.SETTINGS,
                        RestoreJournal.Store.FTS,
                    ),
                )
                restoreJournal.complete(rollbackJournal)
                restoreStagingStore.cleanup(rollbackJournal)
                null
            } catch (rollbackError: Exception) {
                Logger.e("BackupService", "NDJSON 恢复点回滚失败,保留账本和副本: ${rollbackError.javaClass.simpleName}")
                rollbackError
            }
        }

    private suspend fun captureLocalRecoveryCredentials(entry: RestoreJournal.Entry) {
        restoreStagingStore.writeRecoveryCredentials(
            entry,
            RestoreStagingStore.RecoveryCredentials(
                channelChoices = settings.channelChoicesForLocalRecovery(),
                rawProviders = settings.rawProvidersForLocalRecovery()?.takeUnless(String::isEmpty),
                nodes = db.remoteComputeNodeDao().getAll().filter {
                    it.encryptedCredential.isNotEmpty() || it.encryptedNodeToken.isNotEmpty()
                },
            ),
        )
    }

    private suspend fun restoreLocalRecoveryCredentials(entry: RestoreJournal.Entry) {
        val credentials = restoreStagingStore.readRecoveryCredentials(entry) ?: return
        settings.restoreLocalProviders(credentials.rawProviders)
        settings.restoreLocalChannelChoices(credentials.channelChoices)
        if (credentials.nodes.isNotEmpty()) db.remoteComputeNodeDao().upsertAll(credentials.nodes)
    }

    private suspend fun restoreNdJsonRecoveryPoint(entry: RestoreJournal.Entry) {
        verifyRestoreIndexes()
        restoreStagingStore.readRecoveryNdJson(entry) { recoveryLines ->
            try {
                val iterator = recoveryLines.iterator()
                val firstLine = if (iterator.hasNext()) iterator.next() else error("备份恢复点为空")
                withValidatedPortableBackup(firstLine, iterator.asSequence(), allowEmpty = true) { _, file ->
                    applyNdJsonStreaming(file, LegacyMiniFavoriteRestore(imageTransfer), allowEmptyBackup = true)
                }
            } finally {
                restoreLocalRecoveryCredentials(entry)
            }
        }
    }

    private suspend fun applyJsonRecoveryPoint(entry: RestoreJournal.Entry, recovery: Backup) {
        try {
            applyBackupRecords(recovery, recovering = true)
        } finally {
            restoreLocalRecoveryCredentials(entry)
        }
    }

    /**
     * P0-10: 枚举磁盘上已存在的子助手分库文件 facts_<id>.db,返回 assistantId 列表。
     * 不含默认库 facts.db(其数据经 [factDb] 单独导出);-wal/-shm 附属文件一并排除。
     */
    private fun listScopedFactDbIds(): List<String> {
        val defaultDb = context.getDatabasePath(FACT_DB_FILE_NAME)
        val parent = defaultDb.parentFile ?: return emptyList()
        return parent.listFiles { f ->
            f.isFile && f.name.startsWith(SCOPED_FACT_DB_PREFIX) && f.name.endsWith(".db")
        }?.mapNotNull { f ->
            f.name.removePrefix(SCOPED_FACT_DB_PREFIX).removeSuffix(".db")
                .takeIf { it.isNotBlank() && it != "db" && it != "default" }
        }?.distinct() ?: emptyList()
    }

    /**
     * P0-10: 读取指定分库的全部事实(供导出)。
     * 分库独立于默认库,不参与 MuseDb 事务;读取后经 provider.release 释放缓存句柄,
     * 避免长期备份累积 fd(与删除助手时的释放语义一致)。
     */
    private suspend fun readScopedFacts(assistantId: String): List<FactEntity> {
        val db = factDbProvider.getFactDb(assistantId)
        return try {
            db.factDao().getAll()
        } finally {
            runCatching { factDbProvider.release(assistantId) }
        }
    }

    /**
     * P0-10: 将分库事实写入指定 assistantId 的 facts_<id>.db(恢复用)。
     * 先清空再插入(与默认库恢复语义一致),id 自增主键导入时重置为 0 由 DB 重新分配。
     */
    private suspend fun writeScopedFacts(assistantId: String, facts: List<FactEntity>) {
        val db = factDbProvider.getFactDb(assistantId)
        try {
            db.replaceFactsFromBackup(facts)
        } finally {
            runCatching { factDbProvider.release(assistantId) }
        }
    }

    private suspend fun restoreSpaceDirectory(
        stores: Map<String, String>,
        facts: List<FactEntity>,
        scoped: Map<String, List<FactEntity>>,
    ) {
        val directory = stores[SPACE_DIRECTORY]?.let { json.decodeFromString(ListSerializer(MemorySpaceEntity.serializer()), it) }
        val ids = facts.mapTo(mutableSetOf()) { it.spaceId }
        scoped.values.forEach { rows -> rows.mapTo(ids) { it.spaceId } }
        db.groupChatMemoryDao().getAll().mapTo(ids) { it.spaceId }
        val dao = factDb.memorySpaceDao()
        factDb.withTransaction {
            val existing = dao.listAll().mapTo(mutableSetOf()) { it.id }
            ids.add(MemorySpaceEntity.DEFAULT_SPACE_ID)
            if (directory != null) {
                val restored = directory.mapTo(mutableSetOf()) { it.id }
                require(restored.size == directory.size && restored.none { it.isBlank() })
                (existing - restored - MemorySpaceEntity.DEFAULT_SPACE_ID).forEach { dao.deleteById(it) }
                directory.forEach { dao.upsert(it) }
                existing.retainAll(restored + MemorySpaceEntity.DEFAULT_SPACE_ID)
                existing.addAll(restored)
            }
            // 旧包只有空间标识，保留同名目录，缺项按原标识建立可选入口。
            (ids - existing).filter { it.isNotBlank() }.forEach { id ->
                dao.upsert(
                    MemorySpaceEntity(
                        id,
                        if (id == "default") MemorySpaceEntity.DEFAULT_SPACE_NAME else id,
                        createdAt = java.time.LocalDateTime.now().toString(),
                    ),
                )
            }
        }
    }

    private suspend fun replaceScopedFacts(facts: Map<String, List<FactEntity>>) {
        val scopedIds = facts.keys.filterNot { it.isBlank() || it == "default" }
        require(scopedIds.none { '/' in it || '\\' in it || '\u0000' in it || it == "." || it == ".." }) {
            "Invalid assistant identifier in backup"
        }
        for (assistantId in (listScopedFactDbIds() + scopedIds).distinct()) {
            writeScopedFacts(assistantId, facts[assistantId].orEmpty())
        }
    }

    /**
     * 分批插入 helper:非空时执行插入并清空 buffer。
     */
    private suspend fun <T> flushBatch(buf: MutableList<T>, insert: suspend (List<T>) -> Unit) {
        if (buf.isEmpty()) return
        insert(buf.toList())
        buf.clear()
    }

    private suspend fun restoreSupplementalMuseRecord(type: String, data: JsonElement, now: Long) {
        if (restoreSupplementalCore(type, data, now)) return
        restoreSupplementalBot(type, data, now)
    }

    private suspend fun restoreSupplementalCore(type: String, data: JsonElement, now: Long): Boolean {
        when (type) {
            "remoteComputeNode" -> {
                val node = json.decodeFromJsonElement(RemoteComputeNodeEntity.serializer(), data)
                db.remoteComputeNodeDao().upsert(encryptRemoteComputeNodesForRestore(listOf(node)).single())
            }
            // Media Studio：行是无外键的独立用户资产，逐条 upsert 即可（表已在清空阶段 deleteAll）。
            "mediaGenTask" -> db.mediaGenDao().upsertTask(
                json.decodeFromJsonElement(io.zer0.muse.data.media.MediaGenTaskEntity.serializer(), data),
            )
            "mediaGenAsset" -> db.mediaGenDao().insertAssets(
                listOf(
                    rebaseMediaAsset(json.decodeFromJsonElement(io.zer0.muse.data.media.MediaGenAssetEntity.serializer(), data)),
                ),
            )
            "proactiveBacklogDispatch" -> {
                val source = json.decodeFromJsonElement(
                    io.zer0.muse.data.proactive.ProactiveBacklogDispatchEntity.serializer(),
                    data,
                )
                val wasClaimed = source.state == io.zer0.muse.data.proactive.BacklogDispatchState.CLAIMED
                val safe = if (wasClaimed) {
                    source.copy(
                        state = io.zer0.muse.data.proactive.BacklogDispatchState.READY,
                        claimToken = null,
                        claimUntil = null,
                        nextAttemptAt = maxOf(
                            source.nextAttemptAt,
                            now + io.zer0.muse.data.proactive.ProactiveBacklogRepository.DISPATCH_GAP_MS,
                        ),
                        updatedAt = now,
                    )
                } else {
                    source.copy(claimToken = null, claimUntil = null)
                }
                db.proactiveBacklogDao().upsertAll(listOf(safe))
                db.proactiveBacklogScheduleDao().deferUntil(safe.nextAttemptAt, now)
            }
            "proactiveBacklogSchedule" -> {
                val schedule = json.decodeFromJsonElement(
                    io.zer0.muse.data.proactive.ProactiveBacklogScheduleEntity.serializer(),
                    data,
                )
                db.proactiveBacklogScheduleDao().deferUntil(schedule.nextBacklogDispatchAt, now)
            }
            else -> return false
        }
        return true
    }

    private suspend fun restoreSupplementalBot(type: String, data: JsonElement, now: Long) {
        when (type) {
            "botBinding" -> db.botBindingDao().upsert(
                json.decodeFromJsonElement(io.zer0.muse.data.agentbot.BotBindingEntity.serializer(), data),
            )
            "botTask" -> db.botTaskDao().upsert(
                normalizeBotTaskForRestore(
                    json.decodeFromJsonElement(io.zer0.muse.data.agentbot.BotTaskEntity.serializer(), data),
                    now,
                ),
            )
            "botTaskRun" -> db.taskRunDao().upsert(
                normalizeBotRunForRestore(
                    json.decodeFromJsonElement(io.zer0.muse.data.agentbot.TaskRunEntity.serializer(), data),
                    now,
                ),
            )
            "botTaskStep" -> db.taskStepDao().upsert(
                json.decodeFromJsonElement(io.zer0.muse.data.agentbot.TaskStepEntity.serializer(), data),
            )
            "botEvent" -> db.botEventDao().upsert(
                json.decodeFromJsonElement(io.zer0.muse.data.agentbot.BotEventEntity.serializer(), data),
            )
            "botApproval" -> db.approvalRequestDao().upsert(
                normalizeBotApprovalForRestore(
                    json.decodeFromJsonElement(io.zer0.muse.data.agentbot.ApprovalRequestEntity.serializer(), data),
                    now,
                ),
            )
            "botPublication" -> db.publicationOutboxDao().upsert(
                json.decodeFromJsonElement(io.zer0.muse.data.agentbot.PublicationOutboxEntity.serializer(), data),
            )
            "botAnnotation" -> db.botAnnotationDao().upsert(
                json.decodeFromJsonElement(io.zer0.muse.data.agentbot.BotAnnotationEntity.serializer(), data),
            )
            "botMessageCard" -> db.botMessageCardDao().upsert(
                json.decodeFromJsonElement(io.zer0.muse.data.agentbot.BotMessageCardEntity.serializer(), data),
            )
            "botRoutine" -> db.botRoutineDao().upsert(
                json.decodeFromJsonElement(io.zer0.muse.data.agentbot.BotRoutineEntity.serializer(), data),
            )
            "routineWorkflow" -> db.routineWorkflowRunDao().upsert(
                normalizeRoutineWorkflowForRestore(
                    json.decodeFromJsonElement(io.zer0.muse.data.agentbot.RoutineWorkflowRun.serializer(), data),
                    now,
                ),
            )
            "agentWatcher" -> db.agentWatcherDao().upsert(
                json.decodeFromJsonElement(io.zer0.muse.data.agentbot.AgentWatcherEntity.serializer(), data),
            )
            "agentGoal" -> db.agentGoalDao().upsert(
                json.decodeFromJsonElement(io.zer0.muse.data.agentbot.AgentGoalEntity.serializer(), data),
            )
            else -> Unit
        }
    }

    /** v2.0: 文件级导入后显式预热 Room,避免后续首次写入撞上 closed connection。 */
    private fun warmUpRoomAfterImport() {
        runCatching { db.openHelper.writableDatabase }
            .onFailure { Logger.w("BackupService", "导入后 Room 重开失败", it) }
        // v2.6.7 fix (AUDIT F7): DB 已被整体替换，内存里的待办快照必须作废。
        // UI 只订阅 TodoTool 的内存流，不清理会继续显示恢复前的旧清单。
        runCatching { io.zer0.muse.tools.TodoTool.clearAll() }
            .onFailure { Logger.w("BackupService", "导入后清理待办快照失败", it) }
    }
    private fun countPortableMcpServers(snapshot: Map<String, String>): Int = snapshot[SettingsSnapshotPolicy.MCP_SERVERS_KEY]?.let { raw ->
        runCatching {
            json.decodeFromString(
                ListSerializer(io.zer0.muse.mcp.McpServerConfig.serializer()),
                raw,
            ).size
        }.getOrElse { error ->
            Logger.w("BackupService", "备份中的 MCP 配置计数失败: ${error?.javaClass?.simpleName}")
            0
        }
    } ?: 0

    companion object {

        /** 快照数据库校验结果：区分版本过新、版本不受支持与文件损坏。 */
        internal enum class SnapshotIntegrity { VALID, TOO_NEW, UNSUPPORTED_VERSION, CORRUPT }

        /**
         * 按文件头版本与完整性检查结果归类快照数据库。
         *
         * 版本高于当前应用支持范围时归为过新（提示先更新应用），版本低于 1 归为不受支持，
         * 其余完整性检查不通过或无法打开归为损坏。
         */
        internal fun classifySnapshotDatabase(version: Int, supportedVersion: Int, integrityOk: Boolean): SnapshotIntegrity = when {
            version > supportedVersion -> SnapshotIntegrity.TOO_NEW
            version < 1 -> SnapshotIntegrity.UNSUPPORTED_VERSION
            !integrityOk -> SnapshotIntegrity.CORRUPT
            else -> SnapshotIntegrity.VALID
        }

        /**
         * 从 SQLite 文件头读取 user_version（偏移 60 的 4 字节大端整数）。
         *
         * 先读头部再打开数据库，过新的库无需尝试打开就能归为 TOO_NEW；
         * 不是 SQLite 文件或头部不完整时返回 null，由调用方归为损坏。
         */
        internal fun readSnapshotUserVersion(file: File): Int? {
            return runCatching {
                val header = ByteArray(100)
                val read = file.inputStream().use { it.read(header) }
                val magic = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)
                if (read < 100 || !header.copyOfRange(0, magic.size).contentEquals(magic)) {
                    null
                } else {
                    ((header[60].toInt() and 0xFF) shl 24) or
                        ((header[61].toInt() and 0xFF) shl 16) or
                        ((header[62].toInt() and 0xFF) shl 8) or
                        (header[63].toInt() and 0xFF)
                }
            }.getOrNull()
        }

        /** 供应商配置在设置快照里的键名（与 [SettingsRepository] 的落盘键一致）。 */
        internal const val KEY_PROVIDERS_SETTING = "providers_json"

        // 独立经验和里程碑只引用会话，不随会话的保留期一起失效。
        private val SESSION_RECORDS = setOf(
            "message", "conversationEvent", "conversationTurn", "messageOutbox", "sessionBranchHead",
            "conversationCommandReceipt", "conversationSelection", "conversationDisplaySlot", "sessionTodo",
            "sessionTerm", "sessionProactivePreference", "proactiveOutcome", "summary", "contextCheckpoint", "artifact",
        )

        /** v4: 纳入备份的文件型存储(相对 filesDir)。 */
        internal val backupFileStorePaths = listOf(
            "workspace_session_mounts.json",
            "channel_configs.json",
            "connector_configs.json",
            "annotations.json",
            "channel_inbox.json",
            "plugin_configs.json",
            "plugin_registry.json",
            "pinned_memory/pinned-memory.json",
            "pinned_memory/pinned.md",
            // v4.1: 卡片数据绑定(cardId → JSON 文本)。此前漏在白名单外,
            // 恢复后所有 show_card/update_card_data 写入的卡片数据丢失。
            "card_data.json",
            QUICK_TASK_RECORD,
            TEAM_REVIEW_RECORD,
        )

        private const val QUICK_TASK_RECORD = io.zer0.muse.quicktask.QuickTaskStore.BACKUP_RECORD
        private const val TEAM_REVIEW_RECORD = "team_reviews.json"
        private val LOGICAL_FILE_STORES =
            setOf("workspace_session_mounts.json", QUICK_TASK_RECORD, TEAM_REVIEW_RECORD, PERSONA_BACKUP_RECORD)
        private val QUICK_TASK_COUNT_KEYS = setOf("quickTaskReceipts", "quickTaskTemplates", "quickTaskMaterials")

        /** P0-10: 默认事实库文件名(facts.db)。 */
        internal const val FACT_DB_FILE_NAME = "facts.db"

        /** P0-10: 子助手分库文件前缀(facts_<id>.db)。 */
        internal const val SCOPED_FACT_DB_PREFIX = "facts_"

        /** 流式导入每批插入条数(平衡事务开销与内存峰值)。 */
        private const val IMPORT_BATCH = 500

        /**
         * B-25: 单 JSON 备份最大体量上限(字节,64MB)。
         * 超过即视为恶意/损坏备份,导入时拒绝解析以防 OOM。
         */
        internal const val MAX_SINGLE_JSON_BACKUP_BYTES: Long = 64L * 1024 * 1024

        /**
         * B-25: 判断单 JSON 备份累计体量是否仍在上限内。
         * 逐行读入时以 [cumulativeUtf8Bytes] 累计已消费字节,追加 [additionalUtf8Bytes] 后判断是否超限。
         * @return true 未超限;false 已超限(调用方应中止并报错)。
         */
        internal fun withinSingleJsonLimit(cumulativeUtf8Bytes: Long, additionalUtf8Bytes: Long): Boolean =
            cumulativeUtf8Bytes <= MAX_SINGLE_JSON_BACKUP_BYTES - additionalUtf8Bytes

        /** B-25: 生成单 JSON 备份超限的明确错误信息(含当前体量字节与默认上限 64MB)。 */
        internal fun singleJsonTooLargeMessage(cumulativeUtf8Bytes: Long): String =
            "单 JSON 备份体量 ${(cumulativeUtf8Bytes + 1024 * 1024 - 1) / (1024 * 1024)}MB 超过上限 " +
                "${MAX_SINGLE_JSON_BACKUP_BYTES / (1024 * 1024)}MB,已拒绝导入"

        /**
         * P0-1: 备份密码失效判定(导出/上传共用的单一守卫)。
         * 用户曾设置过密码([CloudBackupConfig.backupPasswordSet])但 Keystore 密钥丢失后
         * decrypt 读回为空串 → 禁止降级为明文写入,必须拒绝并提示重新设置。
         * 独立为 internal 判定便于单测(不依赖 Context/ContentResolver)。
         */
        @JvmStatic
        internal fun isBackupPasswordUnavailable(config: CloudBackupConfig): Boolean =
            config.backupPasswordSet && config.backupPassword.isBlank()

        internal fun requiresCloudBackupPassword(config: CloudBackupConfig, includeSecrets: Boolean): Boolean =
            config.backupPassword.isBlank() && (config.backupPasswordSet || includeSecrets)

        /**
         * 问题7.3: 设备相关设置 key 集合,恢复 settingsSnapshot 时跳过这些 key。
         *
         * - "theme_mode":主题模式可能跟随系统/设备状态,跨设备恢复无意义
         * - "bool:dynamic_color":Material You 动态色彩依赖设备壁纸,跨设备不适用
         * - "display_density"/"window_width_class":预留(当前快照未导出,但作为未来扩展防御)
         */
        private val DEVICE_SPECIFIC_KEYS = setOf(
            "theme_mode",
            "bool:dynamic_color",
            "display_density",
            "window_width_class",
        )
    }

    /**
     * Phase 8.9: 上传当前数据到云端(S3 / WebDAV)。
     * 同时上传带时间戳的归档版本 + muse-backup-latest.json(用于快速恢复)。
     * @return true 成功;false 失败或未配置云备份
     */
    /**
     * F-04: 云备份结果分类。区别于布尔值,失败原因决定通知文案与诊断日志:
     *  - [WRITE_FAILED]: 上传本身失败(网络/远端拒绝/鉴权);
     *  - [VERIFY_FAILED]: 上传成功但读回校验失败(大小不匹配/读回为空),数据可能不完整;
     *  - [NOT_CONFIGURED]: 未配置云备份,不打扰用户。
     */
    enum class CloudBackupOutcome { SUCCESS, WRITE_FAILED, VERIFY_FAILED, NOT_CONFIGURED, PASSWORD_UNAVAILABLE, DEVICE_CONFIRMATION_PENDING }

    /**
     * F-04: 写入备份记录(auto_backup_log 表,诊断页可见)。
     * @param status success / write_failed / verify_failed
     */
    private suspend fun logCloudBackup(status: String, size: Long, messageCount: Long, error: String) {
        try {
            autoBackupLogDao.insert(
                AutoBackupLogEntity(
                    backupPath = "cloud",
                    fileSizeBytes = size,
                    status = status,
                    errorMessage = error,
                    messageCount = messageCount,
                ),
            )
        } catch (e: kotlin.coroutines.cancellation.CancellationException) {
            throw e
        } catch (e: Exception) {
            // 日志写入失败不阻断备份主流程,仅记录
            Logger.w("BackupService", "logCloudBackup failed: ${e.javaClass.simpleName}")
        }
    }

    /**
     * F-04: 云备份三段式收据 — 写入 + 读回校验 + 记录。
     *
     * 历史事故: 上传成功即返回 true, 无任何校验; 云端静默丢字节/半写时用户
     * 无从得知备份已损坏, 恢复后数据缺失。现流程:
     *  1. 写出 NDJSON(内存字节,与旧实现一致);
     *  2. 上传至云端;
     *  3. 上传成功后 [downloadLatestBackup] 读回并比对字节数(写入后读回校验);
     *  4. 结果(含失败原因)写入 auto_backup_log, 供备份页诊断展示。
     */
    suspend fun exportToCloud(includeSecrets: Boolean = false, expected: CloudBackupConfig? = null): CloudBackupOutcome {
        return resultOf { exportCurrentCloud(includeSecrets, expected) }
            .onError { _, error -> Logger.w("BackupService", "Cloud upload or timestamp update failed: ${error?.javaClass?.simpleName}") }
            .getOrNull() ?: CloudBackupOutcome.WRITE_FAILED
    }

    private suspend fun exportCurrentCloud(includeSecrets: Boolean, expected: CloudBackupConfig?): CloudBackupOutcome {
        val config = settings.cloudBackupConfigFlow.first()
        if (expected != null && config != expected) return CloudBackupOutcome.WRITE_FAILED
        if (config.isConfigured && usesDeviceBackups(config)) return exportDeviceBackupToCloud(config, includeSecrets)
        // ReturnCount 约束(阈值 2): 全程仅 1 个 return, 结果统一 when 汇总
        return when {
            !config.isConfigured -> CloudBackupOutcome.NOT_CONFIGURED
            // B-9/P0-1: 用户曾设置备份密码但 Keystore 解密失败(password 为空)时,
            // 拒绝降级为明文上传(与本地导出走同一判定 [isBackupPasswordUnavailable]),
            // 提示重新设置,避免敏感对话以明文落云端。
            requiresCloudBackupPassword(config, includeSecrets) -> CloudBackupOutcome.PASSWORD_UNAVAILABLE
            else -> {
                val write = resultOf { writeBackupToCloud(config, includeSecrets) }
                    .onError { _, error -> Logger.w("BackupService", "云备份无法完成: ${error?.javaClass?.simpleName}") }
                    .getOrNull()
                when {
                    write == null -> CloudBackupOutcome.WRITE_FAILED
                    !verifyCloudBackupWrite(config, write) -> CloudBackupOutcome.VERIFY_FAILED
                    !settings.recordCloudBackupTime(config, System.currentTimeMillis()) -> CloudBackupOutcome.VERIFY_FAILED
                    else -> {
                        logCloudBackup("success", write.bytes, write.messages, "")
                        CloudBackupOutcome.SUCCESS
                    }
                }
            }
        }
    }

    private suspend fun exportDeviceBackupToCloud(config: CloudBackupConfig, includeSecrets: Boolean): CloudBackupOutcome {
        return resultOf {
            val vault = deviceBackupVault(config)
            val digest = vault.prepareScheduledRefresh { output ->
                writeDeviceBackupArchive(output, includeSecrets)
            } ?: return@resultOf CloudBackupOutcome.DEVICE_CONFIRMATION_PENDING
            when (publishDeviceBackup(vault, digest)) {
                is DeviceBackupPublishResult.Published -> CloudBackupOutcome.SUCCESS
                DeviceBackupPublishResult.Conflicted -> {
                    vault.discardPending(digest)
                    CloudBackupOutcome.WRITE_FAILED
                }
                DeviceBackupPublishResult.ConditionalWriteUnavailable,
                DeviceBackupPublishResult.SnapshotNotVerified,
                DeviceBackupPublishResult.ManifestNotVerified,
                DeviceBackupPublishResult.HeadNotVerified,
                -> CloudBackupOutcome.WRITE_FAILED
            }
        }.onError { _, failure -> Logger.w("BackupService", "Device backup publication failed", failure) }
            .getOrNull() ?: CloudBackupOutcome.WRITE_FAILED
    }

    internal suspend fun exportSelectiveCloudArchive(
        expected: CloudBackupConfig,
        categories: Set<SelectiveBackupCategory>,
    ): CloudBackupOutcome = withCloudBackupFile { file ->
        val config = settings.cloudBackupConfigFlow.first()
        if (config != expected || !config.isConfigured || usesDeviceBackups(config)) {
            return@withCloudBackupFile CloudBackupOutcome.NOT_CONFIGURED
        }
        if (requiresCloudBackupPassword(config, includeSecrets = false)) {
            return@withCloudBackupFile CloudBackupOutcome.PASSWORD_UNAVAILABLE
        }
        val summary = file.outputStream().use { output ->
            val encrypted = config.backupPassword.takeIf { it.isNotBlank() }
                ?.let { FramedBackupCrypto.encryptingStream(output, it) } ?: output
            encrypted.bufferedWriter(Charsets.UTF_8).use { writeSelectiveBackup(it, categories, protectedOutput = config.backupPassword.isNotBlank()) }
        }
        val archive = cloudBackupService.uploadSelectiveArchive(config, file) {
            config.operationConfig() == settings.cloudBackupConfigFlow.first().operationConfig() && !usesDeviceBackups(config)
        } ?: return@withCloudBackupFile CloudBackupOutcome.WRITE_FAILED
        val verified = withCloudBackupFile { readBack ->
            cloudBackupService.downloadBackupTo(config, archive, readBack) &&
                matchesStandardBackupCopy(readBack, file.length(), Hashing.sha256Hex(file)) &&
                config.operationConfig() == settings.cloudBackupConfigFlow.first().operationConfig()
        }
        if (!verified) return@withCloudBackupFile CloudBackupOutcome.VERIFY_FAILED
        logCloudBackup("success", file.length(), summary.messages.toLong(), "")
        CloudBackupOutcome.SUCCESS
    }

    internal suspend fun publishDeviceBackup(vault: DeviceBackupVault, digest: String): DeviceBackupPublishResult {
        val target = vault.target
        if (target != null) check(target.operationConfig() == settings.cloudBackupConfigFlow.first().operationConfig())
        val collectedAt = vault.pendingCollectionTime(digest)
        val published = vault.publishPending(digest)
        if (published is DeviceBackupPublishResult.Published && collectedAt > 0 && target != null) {
            resultOf { settings.recordCloudBackupTime(target, collectedAt) }
                .onError { _, failure -> Logger.w("BackupService", "Unable to record device backup time", failure) }
        }
        return published
    }

    /**
     * P0-1: 备份密码失效判定(导出/上传共用的单一守卫)。
     * 用户曾设置过密码([CloudBackupConfig.backupPasswordSet])但 Keystore 密钥丢失后
     * decrypt 读回为空串 → 禁止降级为明文写入,必须拒绝并提示重新设置。
     * 独立为 internal 顶层判定便于单测(不依赖 Context/ContentResolver)。
     */
    private suspend fun requireBackupPasswordAvailable(context: Context) {
        if (isBackupPasswordUnavailable(settings.cloudBackupConfigFlow.first())) {
            error(context.getString(R.string.settings_backup_password_unavailable))
        }
    }

    /** F-04: 一次云备份写入的规模信息(供读回校验与日志)。摘要针对上传密文。 */
    private data class CloudWrite(
        val bytes: Long,
        val messages: Long,
        val sha256: String,
    )

    /**
     * F-04: 写出 NDJSON(内存字节)并上传云端;失败记录 write_failed 日志。
     * @return 上传成功时的规模信息;null 表示写入/上传失败
     */
    private suspend fun writeBackupToCloud(config: CloudBackupConfig, includeSecrets: Boolean): CloudWrite? = withCloudBackupFile { file ->
        val summary = file.outputStream().use { output ->
            val stream = if (config.backupPassword.isNotBlank()) {
                FramedBackupCrypto.encryptingStream(output, config.backupPassword)
            } else {
                output
            }
            stream.bufferedWriter(Charsets.UTF_8).use { writer ->
                writeNdJson(writer, includeSecrets, protectedOutput = config.backupPassword.isNotBlank())
            }
        }
        val write = CloudWrite(file.length(), summary.messages.toLong(), Hashing.sha256Hex(file))
        val receipt = cloudBackupService.uploadBackupWithLatest(config, file) {
            config.operationConfig() == settings.cloudBackupConfigFlow.first().operationConfig()
        }
        if (receipt == StandardCloudBackupWrite.REJECTED) {
            logCloudBackup("write_failed", write.bytes, write.messages, "upload failed")
            return@withCloudBackupFile null
        }
        write
    }

    private suspend fun <T> withCloudBackupFile(block: suspend (File) -> T): T = withContext(Dispatchers.IO) {
        val file = File.createTempFile("muse-cloud-backup-", ".tmp", context.cacheDir)
        try {
            block(file)
        } finally {
            if (file.exists() && !file.delete()) Logger.w("BackupService", "Unable to remove temporary cloud backup")
        }
    }

    /**
     * F-04: 写入后读回校验 — 下载刚上传的备份并比对字节数 + SHA-256。
     *
     * Phase 3 (可靠性 P1): 字节层一致后追加解密后 NDJSON 结构/meta 校验
     * (见 [validateCloudReadBackNdjson]),避免"字节一致但解密后内容非法"被记为成功。
     * 只有校验和当前配置的时间戳提交都成功后，才记录成功。
     */
    private suspend fun verifyCloudBackupWrite(config: CloudBackupConfig, write: CloudWrite): Boolean = withCloudBackupFile { readBack ->
        if (config.operationConfig() != settings.cloudBackupConfigFlow.first().operationConfig()) return@withCloudBackupFile false
        val downloaded = cloudBackupService.downloadPublishedLatest(config, readBack)
        val error = if (!downloaded || !matchesStandardBackupCopy(readBack, write.bytes, write.sha256)) {
            "read-back size or checksum mismatch"
        } else {
            resultOf {
                readBack.inputStream().buffered().use { input ->
                    openCloudBackup(input, config).bufferedReader(Charsets.UTF_8).use(::validateCloudReadBackReader)
                }
            }.onError { _, failure -> Logger.w("BackupService", "Cloud backup read-back could not be decoded", failure) }
                .let { result -> result.getOrNull() ?: if (result.isSuccess) null else "read-back decode failed" }
        }
        if (error != null) logCloudBackup("verify_failed", write.bytes, write.messages, error)
        error == null
    }

    /**
     * Phase 8.9: 从云端下载最新备份并导入。
     * @return 导入的会话数 + 消息数;null 表示无备份或下载失败
     */
    suspend fun importFromCloud(mode: BackupImportMode = BackupImportMode.OVERWRITE): Pair<Int, Int>? =
        importCloudBackup(fileName = null, mode = mode)

    /**
     * v1.132: 从云端下载指定归档版本并导入(供 CloudBackupPage "按版本恢复"使用)。
     * @param fileName 归档文件名(如 muse-backup-20250719-153000.json)
     * @return 导入的会话数 + 消息数;null 表示无备份或下载失败
     */
    suspend fun importFromCloudFile(fileName: String, mode: BackupImportMode = BackupImportMode.OVERWRITE): Pair<Int, Int>? =
        importCloudBackup(fileName, mode)

    private suspend fun importCloudBackup(fileName: String?, mode: BackupImportMode): Pair<Int, Int>? = withCloudBackupFile { file ->
        val config = settings.cloudBackupConfigFlow.first()
        if (!cloudBackupService.downloadBackupTo(config, fileName, file)) return@withCloudBackupFile null
        val imported = resultOf {
            withBackupImportWriteGate(context) {
                file.inputStream().buffered().use { input ->
                    importReader(context, BoundedBackupInput(openCloudBackup(input, config)).backupReader(), mode)
                }
            }
        }.onError { _, error -> Logger.w("BackupService", "Cloud backup restore failed: ${error?.javaClass?.simpleName}") }.getOrNull()
        if (imported != null) runAfterRestoreRecovery(mode)
        imported
    }

    /**
     * F-27(功能完善度审查): 从内部自动备份包(muse_backup_*.zip)恢复三个数据库。
     *
     * 自动备份包由 [io.zer0.muse.data.stats.AutoBackupHelper] 对 MuseDb/MemoryDb/FactDb
     * 逐个 VACUUM INTO 后打包生成。恢复采用"文件级替换 + 完整性校验 + 失败回滚":
     *   1. 关闭三个 Room 单例,避免文件句柄指向将被替换的旧文件;
     *   2. 先把当前三库复制到回滚目录(替换失败可还原);
     *   3. 用快照覆盖当前三库,清理残留的 -wal/-shm/-journal;
     *   4. 对恢复后的 muse.db 执行 PRAGMA integrity_check 校验;
     *   5. 重建消息与事实 FTS 索引(VACUUM 快照的 FTS 影子表可能不一致);
     *   6. 返回恢复后的会话数 + 消息数。
     *
     * 上述步骤任一失败都会回滚到替换前的状态并抛出异常。
     *
     * @param path 备份包完整路径(来自 auto_backup_log.backupPath)
     * @return 恢复后的会话数 + 消息数
     */
    suspend fun restoreFromAutoBackup(path: String): Pair<Int, Int> = autoBackupOperationMutex.withLock { restoreAutoBackupLocked(path) }

    internal suspend fun previewAutoBackup(path: String): AutoBackupRestorePreview = withContext(Dispatchers.IO) {
        autoBackupOperationMutex.withLock { inspectAutoBackup(File(path)) }
    }

    /** 只读浏览本机快照内的聊天；返回的浏览器必须在页面退出时关闭。 */
    internal suspend fun openSnapshotBrowser(preview: AutoBackupRestorePreview): SnapshotChatBrowser = withContext(Dispatchers.IO) {
        autoBackupOperationMutex.withLock {
            preview.checkStillAvailable()
            val cache = File(context.cacheDir, "snapshot_browser").apply { mkdirs() }
            SnapshotChatBrowser.open(cache, preview.file)
        }
    }

    internal suspend fun restoreFromAutoBackup(preview: AutoBackupRestorePreview): Pair<Int, Int> = withContext(Dispatchers.IO) {
        autoBackupOperationMutex.withLock {
            preview.checkStillAvailable()
            restoreAutoBackupLocked(preview.file.path)
        }
    }

    private suspend fun restoreAutoBackupLocked(path: String): Pair<Int, Int> = withContext(Dispatchers.IO) {
        val bundle = File(path)
        require(bundle.isFile) { "自动备份文件不存在" }
        check(!AutoBackupDatabaseRecovery.hasUncommittedRecovery(context.filesDir)) { "存在未完成的本机快照恢复，请重启应用后重试" }
        require(io.zer0.common.ProcessWriteGate.begin()) { "已有备份恢复正在进行，请勿重复操作" }
        val suffix = UUID.randomUUID()
        val staging = File(context.cacheDir, "auto_restore_$suffix")
        val recovery = File(context.filesDir, "auto_restore_recovery_$suffix")
        var restoreSucceeded = false
        var retainRecovery = false
        try {
            io.zer0.muse.intent.TaskerRunStore.invalidateForRestore(context)
            check(staging.mkdirs()) { "无法创建快照暂存目录" }
            val legacySingleDb = path.endsWith(".db", ignoreCase = true)
            if (!legacySingleDb) extractAutoBackupBundle(bundle, staging)
            val mainName = AutoBackupHelper.ENTITY_MUSE_DB
            val memoryName = AutoBackupHelper.ENTITY_MEMORY_DB
            val factsName = AutoBackupHelper.ENTITY_FACTS_DB
            val schemaVersions = mapOf(
                mainName to MuseDb.LATEST_SCHEMA_VERSION,
                memoryName to MEMORY_DB_VERSION,
                factsName to FACT_DB_VERSION,
            )
            val settingsFile = File(staging, AutoBackupHelper.ENTITY_SETTINGS)
            val format = File(staging, AutoBackupHelper.ENTITY_FORMAT)
            val targets = listOf(mainName, memoryName, factsName).mapNotNull { name ->
                val source = if (legacySingleDb && name == mainName) bundle else File(staging, name)
                if (source.isFile) source to context.getDatabasePath(name) else null
            }
            require(targets.any { (_, target) -> target.name == mainName }) { "备份包缺少会话数据库" }
            // 当前本机库来自更高版本应用时拒绝恢复，避免用旧快照覆盖高版本数据。
            targets.forEach { (_, target) -> AutoBackupDatabaseRecovery.ensureLocalDatabaseSupported(target) }
            if (format.isFile) {
                require(format.readText() == AutoBackupHelper.FORMAT_COMPLETE) { "不支持的快照格式" }
                require(targets.size == 3 && settingsFile.isFile) { "本机数据库快照不完整" }
            }
            val snapshot = settingsFile.takeIf(File::isFile)?.let {
                json.decodeFromString(MapSerializer(String.serializer(), String.serializer()), it.readText())
            }
            targets.forEach { (source, target) ->
                when (verifyDbIntegrity(source, schemaVersions.getValue(target.name))) {
                    SnapshotIntegrity.VALID -> Unit
                    SnapshotIntegrity.TOO_NEW -> throw SnapshotVersionTooNewException(target.name)
                    SnapshotIntegrity.UNSUPPORTED_VERSION -> throw SnapshotVersionUnsupportedException(target.name)
                    SnapshotIntegrity.CORRUPT -> throw SnapshotCorruptException(target.name)
                }
            }
            val restoresFacts = targets.any { (_, target) -> target.name == factsName }
            verifyRestoreIndexes(checkFacts = restoresFacts)

            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            withContext(kotlinx.coroutines.NonCancellable) {
                settings.withExclusiveLocalWrites {
                    // 只断开本次替换库的底层连接。关闭 Room 实例会终止已注入 DAO 和订阅的生命周期。
                    val databases = targets.map { (_, target) ->
                        when (target.name) {
                            mainName -> db
                            memoryName -> memoryDb
                            factsName -> factDb
                            else -> error("Unexpected database")
                        }
                    }
                    val helpers = databases.map { it.openHelper }
                    lateinit var oldSettings: androidx.datastore.preferences.core.Preferences
                    var saved: AutoBackupDatabaseRecovery? = null
                    try {
                        helpers.forEach(io.zer0.memory.db.SnapshotOpenHelperFactory::detach)
                        settings.captureLocalPreferencesForRecovery { preferences ->
                            oldSettings = preferences
                            saved = AutoBackupDatabaseRecovery.captureDurable(
                                targets.map { it.second }, recovery, File(context.filesDir, "datastore/muse_settings.preferences_pb"),
                            )
                        }
                        targets.forEach { (source, target) -> AutoBackupDatabaseRecovery.replace(source, target) }
                        databases.forEach { reopenSnapshotDatabase(it) }
                        verifyRestoreIndexes(checkFacts = restoresFacts)
                        db.botLiveLedgerDao().quarantineRestoredStates()
                        val sessionCount = db.sessionDao().count()
                        val messageCount = db.messageDao().countMessages()
                        // DataStore 写入是最后一步；失败时由它保留原设置，数据库仍可回滚。
                        clearLegacyRestoreChoices(snapshot)
                        snapshot?.let { settings.restoreSettingsSnapshot(it, includeSecrets = false) }
                        checkNotNull(saved).markCommitted()
                        restoreSucceeded = true
                        sessionCount to messageCount
                    } catch (error: Exception) {
                        retainRecovery = true
                        try {
                            saved?.let { protection ->
                                helpers.forEach(io.zer0.memory.db.SnapshotOpenHelperFactory::detach)
                                protection.restore()
                                settings.restoreLocalPreferencesForRecovery(oldSettings)
                            }
                            databases.forEach { reopenSnapshotDatabase(it) }
                            db.sessionDao().count()
                            retainRecovery = false
                        } catch (rollbackError: Exception) {
                            // 回滚失败后不能放开写入：保护副本仍在，下一步必须进入隔离恢复。
                            retainRecovery = true
                            io.zer0.common.ProcessWriteGate.lockAfterFailedRecovery()
                            val marker = File(recovery, "ROLLBACK_FAILED")
                            resultOf { marker.writeText("rollback failed; recovery copy retained") }
                                .onError { msg, t -> Logger.e("BackupService", "写入恢复失败标记未完成: $msg", t) }
                            Logger.e("BackupService", "本机数据库快照回滚未完成，保护副本已保留且写入闸门保持关闭", rollbackError)
                            error.addSuppressed(rollbackError)
                        }
                        if (!retainRecovery && saved != null) throw SnapshotRolledBack(error)
                        throw error
                    }
                }
            }.also {
                resultOf { sessionRepository.rebuildFtsIndex() }
                    .onError { _, error -> Logger.w("BackupService", "恢复后消息索引重建失败", error) }
                if (restoresFacts) {
                    resultOf { factStore.rebuildFtsIndex() }
                        .onError { _, error -> Logger.w("BackupService", "恢复后事实索引重建失败", error) }
                }
                invalidateRagAfterRestore()
            }
        } finally {
            if (!retainRecovery && recovery.exists()) {
                resultOf { AutoBackupDatabaseRecovery.discard(recovery) }
                    .onError { _, error -> Logger.w("BackupService", "恢复副本清理未完成，稍后重试", error) }
            }
            staging.deleteRecursively()
            io.zer0.common.ProcessWriteGate.end()
            if (restoreSucceeded) runAfterRestoreRecovery()
        }
    }

    private fun extractAutoBackupBundle(bundle: File, targetDir: File) {
        val seen = mutableSetOf<String>()
        ZipInputStream(BufferedInputStream(bundle.inputStream())).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                val name = entry.name.substringAfterLast('/')
                if (name in autoBackupSnapshotEntryNames && !entry.isDirectory) {
                    require(seen.add(name)) { "备份包有重复的快照文件" }
                    File(targetDir, name).outputStream().use { output ->
                        val limit = when (name) {
                            AutoBackupHelper.ENTITY_FORMAT -> 16L
                            AutoBackupHelper.ENTITY_SETTINGS -> 32L * 1024 * 1024
                            else -> targetDir.usableSpace
                        }
                        var written = 0L
                        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                        var count = zip.read(buffer)
                        while (count != -1) {
                            written += count
                            require(written <= limit) { "快照文件超出可用容量" }
                            output.write(buffer, 0, count)
                            count = zip.read(buffer)
                        }
                    }
                }
                zip.closeEntry()
                entry = zip.nextEntry
            }
        }
    }

    /** F-27: 用 PRAGMA integrity_check 校验 SQLite 文件完整性。 */
    private fun verifyDbIntegrity(file: File, supportedVersion: Int): SnapshotIntegrity {
        val headerVersion = readSnapshotUserVersion(file) ?: return SnapshotIntegrity.CORRUPT
        if (headerVersion > supportedVersion || headerVersion < 1) {
            return classifySnapshotDatabase(headerVersion, supportedVersion, integrityOk = false)
        }
        return runCatching {
            android.database.sqlite.SQLiteDatabase.openDatabase(
                file.absolutePath,
                null,
                android.database.sqlite.SQLiteDatabase.OPEN_READONLY,
                android.database.DatabaseErrorHandler { Logger.w("BackupService", "Snapshot integrity check failed") },
            ).use { conn ->
                val version = conn.version
                if (version > supportedVersion || version < 1) {
                    classifySnapshotDatabase(version, supportedVersion, integrityOk = false)
                } else {
                    val integrityOk = conn.rawQuery("PRAGMA integrity_check", null).use { c ->
                        if (c.moveToFirst()) c.getString(0) == "ok" else false
                    }
                    classifySnapshotDatabase(version, supportedVersion, integrityOk)
                }
            }
        }.onFailure { error ->
            Logger.w("BackupService", "无法校验本机数据库快照", error)
        }.getOrDefault(SnapshotIntegrity.CORRUPT)
    }

    private fun openCloudBackup(input: BufferedInputStream, config: CloudBackupConfig): InputStream {
        val header = readBackupHeader(input)
        require(!shouldRejectPlaintextCloudBackup(header, config.backupPasswordSet, config.backupPassword)) {
            "Plaintext backup while cloud encryption is configured"
        }
        return if (BackupCrypto.isEncrypted(header)) {
            require(config.backupPassword.isNotBlank()) { "Cloud backup password is required" }
            decryptBackup(input, header, config.backupPassword)
        } else {
            input
        }
    }

    internal enum class CloudStatus { EMPTY, STANDARD, DEVICE, DEVICE_ACCESS_REQUIRED }

    /** 快照数据库版本高于当前应用支持范围；消息保留 version 关键字供现有错误展示归类。 */
    internal open class SnapshotVersionTooNewException(dbName: String, detail: String = "快照版本过新") :
        IllegalStateException("$dbName $detail，请先更新应用 (snapshot version too new)")

    /** 本机数据库由更高版本应用创建：拒绝恢复或降级覆盖，沿用“请先更新应用”的错误展示。 */
    internal class LocalDatabaseVersionTooNewException(
        dbName: String,
        val storedVersion: Int = 0,
        val supportedVersion: Int = 0,
    ) : SnapshotVersionTooNewException(dbName, "本机数据库版本过新")

    /** 快照数据库版本低于可读下限；消息保留 version 关键字供现有错误展示归类。 */
    internal class SnapshotVersionUnsupportedException(dbName: String) :
        IllegalStateException("$dbName 快照版本不受支持 (snapshot version unsupported)")

    /** 快照数据库损坏或无法打开。 */
    internal class SnapshotCorruptException(dbName: String) :
        IllegalStateException("$dbName 快照损坏 (snapshot corrupt)")

    internal suspend fun cloudStatus(config: CloudBackupConfig): CloudStatus {
        if (!config.isConfigured) return CloudStatus.EMPTY
        if (usesDeviceBackups(config)) {
            val vault = deviceBackupVault(config)
            vault.refresh()
            return if (vault.localView().authorized) CloudStatus.DEVICE else CloudStatus.DEVICE_ACCESS_REQUIRED
        }
        if (cloudBackupService.hasBackup(config)) return CloudStatus.STANDARD
        return when (checkNotNull(cloudBackupService.deviceBackupPublication(config)).readHead()) {
            BackupHeadRead.Absent -> CloudStatus.EMPTY
            BackupHeadRead.Unavailable -> error("Device backup status unavailable")
            is BackupHeadRead.Stored -> CloudStatus.DEVICE_ACCESS_REQUIRED
        }
    }

    /**
     * Phase 8.9: 收集全部数据生成 [Backup](供本地导出和云端上传复用)。
     * v3: 包含所有 MuseDb 用户数据表 + DataStore 设置快照。
     */
    /** B-23: MuseDb 全表一致性快照(事务内一次性读取,避免 torn 视图)。 */
    private data class DbSnapshot(
        val sessions: List<SessionEntity>,
        val allMessages: List<MessageEntity>,
        val assistants: List<AssistantEntity>,
        val assistantRoleRevisions: List<AssistantRoleRevision>,
        val lorebooks: List<LorebookEntity>,
        val skills: List<SkillEntity>,
        val artifacts: List<ArtifactEntity>,
        val quickMessages: List<QuickMessageEntity>,
        val promptInjections: List<PromptInjectionEntity>,
        val folders: List<FolderEntity>,
        val groupChats: List<GroupChatEntity>,
        val groupChatMessages: List<GroupChatMessageEntity>,
        val scheduledTasks: List<ScheduledTaskEntity>,
        val scheduledTaskExecutions: List<ScheduledTaskExecutionEntity>,
        val scheduledTaskCreations: List<ScheduledTaskCreationEntity>,
        val knowledgeDocs: List<KnowledgeDocEntity>,
        val knowledgeStudyTopics: List<KnowledgeStudyTopicEntity>,
        val knowledgeChunks: List<KnowledgeChunkEntity>,
        val experiences: List<ExperienceEntity>,
        val milestones: List<MilestoneEntity>,
        val agentMessages: List<AgentMessageEntity>,
        // P0-10: 此前缺失的实体(换机恢复丢数据)
        val quickNotes: List<io.zer0.muse.data.quicknote.QuickNoteEntity>,
        val worldBookEntries: List<io.zer0.muse.worldbook.WorldBookEntryEntity>,
        val conversationEvents: List<ConversationEventEntity>,
        val conversationTurns: List<ConversationTurnEntity>,
        val conversationCommandReceipts: List<io.zer0.muse.data.conversation.ConversationCommandReceiptEntity>,
        val conversationSelections: List<io.zer0.muse.data.conversation.ConversationSelectionEntity>,
        val conversationDisplaySlots: List<io.zer0.muse.data.conversation.ConversationDisplaySlotEntity>,
        val messageParts: List<MessagePartEntity>,
        val messageOutboxes: List<MessageOutboxEntity>,
        // P0-10: 其余此前缺失的用户数据实体(换机恢复丢数据)
        val translateHistories: List<TranslateHistoryEntity>,
        val knowledgeBases: List<KnowledgeBaseEntity>,
        val knowledgeFolders: List<io.zer0.muse.data.knowledge.KnowledgeFolderEntity>,
        val subagentThreads: List<SubagentThreadEntity>,
        val toolRounds: List<ToolRoundEntity>,
        val sessionBranchHeads: List<SessionBranchHeadEntity>,
        /** v2.6.7（P1-1）: 角色关系状态。 */
        val assistantRelationships: List<io.zer0.muse.data.relationship.AssistantRelationshipEntity>,
        /** v2.6.7: 会话待办。 */
        val sessionTodos: List<io.zer0.muse.data.todo.SessionTodoEntity>,
        /** v2.6.9: 牵挂账本 / 结果账 / 关系亲密度。 */
        val pendingThoughts: List<io.zer0.muse.data.proactive.PendingThoughtEntity>,
        val proactiveOutcomes: List<io.zer0.muse.data.proactive.ProactiveOutcomeEntity>,
        val proactiveRelations: List<io.zer0.muse.data.proactive.ProactiveRelationEntity>,
        val proactiveBacklogDispatches: List<io.zer0.muse.data.proactive.ProactiveBacklogDispatchEntity>,
        val proactiveBacklogSchedule: List<io.zer0.muse.data.proactive.ProactiveBacklogScheduleEntity>,
        val sessionProactivePreferences: List<io.zer0.muse.proactive.SessionProactivePreferenceEntity>,
        val botBindings: List<io.zer0.muse.data.agentbot.BotBindingEntity>,
        val botTasks: List<io.zer0.muse.data.agentbot.BotTaskEntity>,
        val botTaskRuns: List<io.zer0.muse.data.agentbot.TaskRunEntity>,
        val botTaskSteps: List<io.zer0.muse.data.agentbot.TaskStepEntity>,
        val botEvents: List<io.zer0.muse.data.agentbot.BotEventEntity>,
        val botApprovals: List<io.zer0.muse.data.agentbot.ApprovalRequestEntity>,
        val botPublications: List<io.zer0.muse.data.agentbot.PublicationOutboxEntity>,
        val botAnnotations: List<io.zer0.muse.data.agentbot.BotAnnotationEntity>,
        val botMessageCards: List<io.zer0.muse.data.agentbot.BotMessageCardEntity>,
        val botRoutines: List<io.zer0.muse.data.agentbot.BotRoutineEntity>,
        val routineWorkflows: List<io.zer0.muse.data.agentbot.RoutineWorkflowRun>,
        /** v2.7.x: 帮你跟进（Watcher）与长期目标（Goal）。 */
        val agentWatchers: List<io.zer0.muse.data.agentbot.AgentWatcherEntity>,
        val agentGoals: List<io.zer0.muse.data.agentbot.AgentGoalEntity>,
        /** Linux 轻量云电脑节点。 */
        val remoteComputeNodes: List<RemoteComputeNodeEntity>,
        /** v2.7.x(E2): 术语表。 */
        val sessionTerms: List<io.zer0.muse.data.terms.SessionTermEntity>,
        /** v2.6.8: 卡片实体。 */
        val cardEntities: List<CardEntityRecord>,
        /** Media Studio 生成任务与资产行（用户资产，换机不丢收藏与提示词）。 */
        val mediaGenTasks: List<io.zer0.muse.data.media.MediaGenTaskEntity>,
        val mediaGenAssets: List<io.zer0.muse.data.media.MediaGenAssetEntity>,
        val groupChatMemories: List<GroupChatMemoryEntity>,
        /** R9: 知识库 V2 便携备份快照(与其它表同一 MuseDb 事务内读取)。 */
        val knowledgeV2Portable: io.zer0.muse.knowledge.backup.KnowledgePortableBackup,
    )

    /** v4: 读取文件型存储快照(缺失/失败跳过)。 */
    private suspend fun readFileStores(): Map<String, String> = withContext(Dispatchers.IO) {
        readBackupFileStores(backupFileStorePaths.filterNot { it in LOGICAL_FILE_STORES }) { name ->
            val file = File(context.filesDir, name)
            check(file.canonicalFile == File(context.filesDir.canonicalFile, name))
            if (java.nio.file.Files.notExists(file.toPath())) null else file.readText()
        } + (STORE_INVENTORY to backupFileStorePaths.filterNot { it in LOGICAL_FILE_STORES }.joinToString("\n")) +
            (SPACE_DIRECTORY to json.encodeToString(ListSerializer(MemorySpaceEntity.serializer()), factDb.memorySpaceDao().listAll())) +
            ("workspace_session_mounts.json" to io.zer0.muse.workspace.WorkspaceSessionBindingStore(context).backupSnapshot()) +
            (QUICK_TASK_RECORD to io.zer0.muse.quicktask.QuickTaskStore(context).backupSnapshot()) +
            (TEAM_REVIEW_RECORD to io.zer0.muse.data.agentbot.TeamReviewStore(context).backupSnapshot()) +
            (
                PERSONA_BACKUP_RECORD to json.encodeToString(
                    UserPersonaBackup.serializer(),
                    DataStoreUserPersonaStore(context).backupSnapshot(),
                )
                )
    }

    private suspend fun writeFileStores(stores: Map<String, String>) = writeFileStores(stores, legacyPins = stores.isNotEmpty())

    private suspend fun writeFileStores(stores: Map<String, String>, legacyPins: Boolean) = withContext(Dispatchers.IO) {
        val physical = backupFileStorePaths.toSet() - LOGICAL_FILE_STORES
        missingBackupStores(stores, physical, legacyPins).forEach { name ->
            val target = File(context.filesDir, name)
            check(target.canonicalFile == File(context.filesDir.canonicalFile, name) && !target.isDirectory)
            java.nio.file.Files.deleteIfExists(target.toPath())
        }
        restoreBackupFileStores(
            stores = stores.filterKeys { it !in LOGICAL_FILE_STORES },
            allowedPaths = backupFileStorePaths.toSet(),
        ) { name, content ->
            val target = File(context.filesDir, name)
            check(target.canonicalFile == File(context.filesDir.canonicalFile, name))
            target.parentFile?.mkdirs()
            io.zer0.muse.data.AtomicFileStore.writeText(target, content)
        }
        stores[TEAM_REVIEW_RECORD]?.let { io.zer0.muse.data.agentbot.TeamReviewStore(context).restoreSnapshot(it) }
        stores[PERSONA_BACKUP_RECORD]?.let { content ->
            val snapshot = json.decodeFromString(UserPersonaBackup.serializer(), content)
            val assistantIds = db.assistantDao().getAll().mapTo(mutableSetOf()) { it.id }
            DataStoreUserPersonaStore(context).restoreSnapshot(snapshot, assistantIds)
        }
    }

    /** v4.1: 读取目录型文件快照(note_attachments/ + avatar/),超限/不可读的跳过并记日志。 */
    private suspend fun readBinaryFiles(images: BackupImageTransfer.Export): Map<String, String> = withContext(Dispatchers.IO) {
        val library = io.zer0.muse.quicktask.QuickTaskStore(context).library.first()
        val inboxFiles = library.materials.flatMapTo(mutableSetOf()) { it.files.map { file -> file.hash } }
        val snapshot = BackupBinaryFiles.read(context.filesDir) { images.include(it) && includedInboxFile(it, inboxFiles) }
        val expected = BackupBinaryFiles.listForStreaming(context.filesDir).map { it.first }
            .filter { images.include(it) && includedInboxFile(it, inboxFiles) }
        check(snapshot.items.map { it.path } == expected && snapshot.skipped.skippedFiles == 0) { "有附件无法完整写入，请使用流式备份。原备份未更改。" }
        snapshot.asBase64Map()
    }

    private fun includedInboxFile(path: String, inboxFiles: Set<String>): Boolean =
        !path.startsWith(BackupStreamFiles.inboxPrefix) || path.removePrefix(BackupStreamFiles.inboxPrefix) in inboxFiles

    /**
     * v4.1: 恢复目录型文件快照。
     *
     * 白名单前缀与容量上限在 [BackupBinaryFiles.restore] 内校验;
     * 写失败向上传播(共享恢复账本,fail-fast 才能触发 recovery point 回滚)。
     */
    private suspend fun writeBinaryFiles(files: Map<String, String>) = withContext(Dispatchers.IO) {
        val restored = BackupBinaryFiles.restore(files = files, filesDir = context.filesDir)
        check(restored.skippedFiles == 0) { "备份中的附件无法完整恢复。" }
        restored
    }

    private fun rebasePrivatePath(value: String): String =
        BackupBinaryFiles.rebasePrivateFileReference(value, context.filesDir, context.packageName)

    private fun rewritePrivateSettingReferences(snapshot: Map<String, String>): Map<String, String> =
        snapshot.mapValues { (_, value) -> rebasePrivatePath(value) }

    private fun rebaseImagePaths(encoded: String): String {
        // 旧备份可能把 URI 中的斜杠转义，路径比较必须在 JSON 解码之后。
        if (!encoded.contains("/data/") && !encoded.contains("file:")) return encoded
        val serializer = ListSerializer(String.serializer())
        val oldPaths = resultOf { json.decodeFromString(serializer, encoded) }
            .onError { _, _ -> Logger.w("BackupService", "Invalid image paths in a restored message") }
            .getOrNull() ?: return encoded
        val paths = oldPaths.map { value ->
            if (BackupBinaryFiles.privateFileReferencePath(value, context.packageName)?.startsWith(IMAGE_ROOT) == true) {
                value
            } else {
                rebasePrivatePath(value)
            }
        }
        return if (paths == oldPaths) encoded else json.encodeToString(serializer, paths)
    }

    private fun rebaseMessageAssets(message: MessageEntity): MessageEntity = message.copy(
        imageUrlsJson = rebaseImagePaths(message.imageUrlsJson),
        imageBase64Json = rebaseImagePaths(message.imageBase64Json),
        voiceUri = message.voiceUri?.let(::rebasePrivatePath),
        videoFileUri = message.videoFileUri?.let(::rebasePrivatePath),
    )

    private fun rebaseGroupMessageAssets(message: GroupChatMessageEntity): GroupChatMessageEntity = message.copy(
        imageBase64Json = rebaseImagePaths(message.imageBase64Json),
        videoFileUri = message.videoFileUri?.let(::rebasePrivatePath),
    )

    private fun rebaseMediaAsset(asset: io.zer0.muse.data.media.MediaGenAssetEntity) = asset.copy(
        localPath = rebasePrivatePath(asset.localPath),
        thumbnailPath = asset.thumbnailPath?.let(::rebasePrivatePath),
    )

    private suspend fun snapshotBacklogForBackup(now: Long): RestoredBacklogSnapshot {
        val dispatches = db.proactiveBacklogDao().getAll()
        val schedules = db.proactiveBacklogScheduleDao().getAll()
        return prepareBacklogRestoreSnapshot(dispatches, schedules, now)
    }

    private fun prepareBacklogForRestore(backup: Backup, now: Long): RestoredBacklogSnapshot =
        prepareBacklogRestoreSnapshot(backup.proactiveBacklogDispatches, backup.proactiveBacklogSchedule, now)

    private fun normalizeRoutineWorkflowForRestore(
        run: io.zer0.muse.data.agentbot.RoutineWorkflowRun,
        now: Long,
    ): io.zer0.muse.data.agentbot.RoutineWorkflowRun {
        val restored = run.copy(summaryPending = false, noticeDueAt = 0L, noticeAttempts = 0)
        return when (run.status) {
            io.zer0.muse.data.agentbot.RoutineWorkflowStatus.RUNNING, io.zer0.muse.data.agentbot.RoutineWorkflowStatus.STOPPING ->
                restored.copy(
                    status = io.zer0.muse.data.agentbot.RoutineWorkflowStatus.NEEDS_REVIEW,
                    pauseRequested = false,
                    updatedAt = now,
                )
            else -> restored
        }
    }

    private fun normalizeBotRunForRestore(
        run: io.zer0.muse.data.agentbot.TaskRunEntity,
        now: Long,
    ): io.zer0.muse.data.agentbot.TaskRunEntity = if (
        run.status == io.zer0.muse.data.agentbot.TaskRunStatus.RUNNING
    ) {
        run.copy(
            status = io.zer0.muse.data.agentbot.TaskRunStatus.UNKNOWN,
            leaseOwner = "",
            leaseUntil = 0L,
            finishedAt = now,
            errorCode = "restore_requires_user_review",
        )
    } else {
        run
    }

    /**
     * 导出云电脑节点：默认只带元数据；显式包含密钥时，把本机 Keystore 密文解成明文放进备份载荷，
     * 由备份自身的密码加密保护，换机导入时再按新设备密钥重新加密。
     */
    private suspend fun sanitizeRemoteComputeNodesForExport(
        nodes: List<RemoteComputeNodeEntity>,
        includeSecrets: Boolean,
    ): List<RemoteComputeNodeEntity> {
        if (nodes.isEmpty()) return emptyList()
        if (!includeSecrets) {
            return nodes.map { it.copy(encryptedCredential = "", encryptedNodeToken = "") }
        }
        return nodes.map { node ->
            node.copy(
                encryptedCredential = decryptRemoteNodeSecret(node.nodeId, "credential", node.encryptedCredential),
                encryptedNodeToken = decryptRemoteNodeSecret(node.nodeId, "token", node.encryptedNodeToken),
            )
        }
    }

    /** 单条节点凭据解密；失败时只记节点与字段名，不回显任何密文或明文。 */
    private suspend fun decryptRemoteNodeSecret(nodeId: String, field: String, stored: String): String {
        if (stored.isEmpty()) return ""
        return SecureKeyStore.decryptOrNull(stored) ?: run {
            Logger.w("BackupService", "云电脑节点 $nodeId 的 $field 解密失败，本次备份不携带该凭据")
            ""
        }
    }

    /**
     * 导入云电脑节点：备份里的凭据是跨设备可迁移的明文，写库前必须换成本机 Keystore 密文。
     * encrypt 对空值与已带 enc_v1: 前缀的值幂等，重复导入不会二次加密。
     */
    private suspend fun encryptRemoteComputeNodesForRestore(nodes: List<RemoteComputeNodeEntity>): List<RemoteComputeNodeEntity> =
        nodes.map { node ->
            node.copy(
                encryptedCredential = SecureKeyStore.encrypt(node.encryptedCredential),
                encryptedNodeToken = SecureKeyStore.encrypt(node.encryptedNodeToken),
            )
        }

    private suspend fun buildBackup(includeSecrets: Boolean, cutoff: Long): Backup {
        prepareGroupAttachments()
        // B-23: MuseDb 读取包事务,避免与并发写交织产生 torn 快照(回滚 recovery point 一致性)。
        // memory/fact 各库读取量小且为单表,由上层 recoverIncompleteRestore 分层处理跨库一致性。
        val snap = db.withTransaction {
            val backlogSnapshot = snapshotBacklogForBackup(System.currentTimeMillis())
            DbSnapshot(
                sessions = db.sessionDao().observeAll().first(),
                allMessages = db.sessionDao().observeAll().first().flatMap { session ->
                    db.messageDao().observeBySession(session.id).first()
                },
                assistants = db.assistantDao().getAll(),
                assistantRoleRevisions = db.assistantRoleRevisionDao().getAll(),
                lorebooks = db.lorebookDao().getAll(),
                skills = db.skillDao().getAll(),
                artifacts = db.artifactDao().getAll(),
                quickMessages = db.quickMessageDao().getAll(),
                promptInjections = db.promptInjectionDao().getAll(),
                folders = db.folderDao().getAll(),
                groupChats = db.groupChatDao().getAll(),
                groupChatMessages = db.groupChatMessageDao().getAll(),
                scheduledTasks = db.scheduledTaskDao().getAll(),
                scheduledTaskExecutions = db.scheduledTaskExecutionDao().getAll(),
                scheduledTaskCreations = db.scheduledTaskDao().getAllCreations(),
                knowledgeDocs = db.knowledgeDocDao().getAll(),
                knowledgeStudyTopics = db.knowledgeStudyTopicDao().getAll(),
                knowledgeChunks = db.knowledgeChunkDao().getAll(),
                experiences = db.experienceDao().getAll(),
                milestones = db.milestoneDao().getAll(),
                agentMessages = db.agentMessageDao().getAll(),
                // P0-10: 此前缺失的实体(换机恢复丢数据)
                quickNotes = db.quickNoteDao().getAll(),
                worldBookEntries = db.worldBookDao().getAll(),
                conversationEvents = db.conversationEventDao().getAll(),
                conversationTurns = db.conversationTurnDao().getAll(),
                conversationCommandReceipts = db.conversationCommandReceiptDao().getAll(),
                conversationSelections = db.conversationSelectionDao().getAll(),
                conversationDisplaySlots = db.conversationDisplaySlotDao().getAll(),
                messageParts = db.messagePartDao().getAll(),
                messageOutboxes = db.messageOutboxDao().getAll(),
                translateHistories = db.translateHistoryDao().getAll(),
                knowledgeBases = db.knowledgeBaseDao().getAll(),
                knowledgeFolders = db.knowledgeFolderDao().getAll(),
                subagentThreads = db.subagentThreadDao().getAll(),
                toolRounds = db.toolRoundDao().getAll(),
                sessionBranchHeads = db.sessionBranchHeadDao().getAll(),
                assistantRelationships = db.assistantRelationshipDao().getAll(),
                sessionTodos = db.sessionTodoDao().getAll(),
                pendingThoughts = db.pendingThoughtDao().getAll(),
                proactiveOutcomes = db.proactiveOutcomeDao().getAll(),
                proactiveRelations = db.proactiveRelationDao().getAll(),
                proactiveBacklogDispatches = backlogSnapshot.dispatches,
                proactiveBacklogSchedule = backlogSnapshot.schedule,
                sessionProactivePreferences = db.sessionProactivePreferenceDao().getAll(),
                botBindings = db.botBindingDao().getAll(),
                botTasks = db.botTaskDao().getAll(),
                botTaskRuns = db.taskRunDao().getAll(),
                botTaskSteps = db.taskStepDao().getAll(),
                botEvents = db.botEventDao().getAll(),
                botApprovals = db.approvalRequestDao().getAll(),
                botPublications = db.publicationOutboxDao().getAll(),
                botAnnotations = db.botAnnotationDao().getAll(),
                botMessageCards = db.botMessageCardDao().getAll(),
                botRoutines = db.botRoutineDao().getAll(),
                routineWorkflows = db.routineWorkflowRunDao().getAll(),
                agentWatchers = db.agentWatcherDao().getAll(),
                agentGoals = db.agentGoalDao().getAll(),
                remoteComputeNodes = db.remoteComputeNodeDao().getAll(),
                sessionTerms = db.sessionTermDao().getAll(),
                groupChatMemories = db.groupChatMemoryDao().getAll(),
                // v2.6.8 / v2.6.9: 卡片实体。走 DAO 全量查询（Room 生成的映射，
                // 实体加列不会再静默丢字段）。导出即按停靠顺序定序。
                cardEntities = db.cardEntityDao().getAll().map { it.toRecord() }.inDockOrder(),
                // Media Studio：单 JSON 导出与回滚恢复点共用同一快照，漏传会在回滚时清空生成记录。
                mediaGenTasks = db.mediaGenDao().getAllTasks(),
                mediaGenAssets = db.mediaGenDao().getAllAssets(),
                knowledgeV2Portable = io.zer0.muse.knowledge.backup.KnowledgePortableBackupService(
                    v2Dao = db.knowledgeV2Dao(),
                    folderDao = db.knowledgeFolderV2Dao(),
                    jobDao = db.knowledgeJobDao(),
                ).export(),
            )
        }
        val expired = snap.sessions.filter { (it.deletedAt ?: Long.MAX_VALUE) < cutoff }.mapTo(mutableSetOf()) { it.id }
        val sessions = snap.sessions.filterNot { it.id in expired }
        val allMessages = snap.allMessages.filterNot { it.sessionId in expired }
        val expiredMessages = snap.allMessages.filter { it.sessionId in expired }.mapTo(mutableSetOf()) { it.id }
        val expiredTurns = snap.conversationTurns.filter { it.sessionId in expired }.mapTo(mutableSetOf()) { it.turnId }
        // memory 数据(4 张表)
        val sessionSummaries = memoryDb.sessionSummaryDao().getAll().filterNot { it.sessionId in expired }
        val contextCheckpoints = memoryDb.contextCheckpointDao().getAll().filterNot { it.sessionId in expired }
        val compiledSections = memoryDb.compiledSectionDao().getAll()
        val scopedCompiledSections = memoryDb.scopedCompiledSectionDao().getAll()
        val dailyState = memoryDb.dailyStateDao().getAll()
        val facts = factDb.factDao().getAll()
        val assistants = snap.assistants
        val lorebooks = snap.lorebooks
        val skills = snap.skills
        val artifacts = snap.artifacts.filterNot { it.sessionId in expired }
        val quickMessages = snap.quickMessages
        val promptInjections = snap.promptInjections
        val folders = snap.folders
        val groupChats = snap.groupChats
        val groupChatMessages = snap.groupChatMessages
        val scheduledTasks = snap.scheduledTasks
        val scheduledTaskExecutions = snap.scheduledTaskExecutions
        val scheduledTaskCreations = snap.scheduledTaskCreations
        val knowledgeDocs = snap.knowledgeDocs
        val knowledgeChunks = snap.knowledgeChunks
        val experiences = snap.experiences
        val milestones = snap.milestones
        val agentMessages = snap.agentMessages
        // P0-10: 此前缺失的实体
        val quickNotes = snap.quickNotes
        val worldBookEntries = snap.worldBookEntries
        val conversationEvents = snap.conversationEvents.filterNot { it.sessionId in expired }
        val conversationTurns = snap.conversationTurns.filterNot { it.sessionId in expired }
        val conversationCommandReceipts = snap.conversationCommandReceipts.filterNot { it.sessionId in expired }
        val conversationSelections = snap.conversationSelections.filterNot { it.sessionId in expired }
        val conversationDisplaySlots = snap.conversationDisplaySlots.filterNot { it.sessionId in expired }
        val messageParts = snap.messageParts.filterNot { it.messageId in expiredMessages }
        val messageOutboxes = snap.messageOutboxes.filterNot { it.sessionId in expired }
        val translateHistories = snap.translateHistories
        val knowledgeBases = snap.knowledgeBases
        // AUD-20261011-NDJSON-FOLDERS: 快照已读到 folders,但此前 Backup(...) 构造漏传 ——
        // 单 JSON 导出丢文件夹,且 recovery point(本函数产物)回滚会清空全部文件夹。
        val knowledgeFolders = snap.knowledgeFolders
        val knowledgeV2Portable = snap.knowledgeV2Portable
        val subagentThreads = snap.subagentThreads.filterNot { it.parentSessionId in expired }
        val toolRounds = snap.toolRounds.filterNot { it.turnId in expiredTurns }
        val sessionBranchHeads = snap.sessionBranchHeads.filterNot { it.sessionId in expired }
        val assistantRelationships = snap.assistantRelationships
        // v2.6.7 fix (AUDIT F2): DbSnapshot 已读到待办，但构造 Backup 时漏传。
        // 单 JSON 导出会丢；且本函数同时是恢复失败回滚的快照来源。
        val sessionTodos = snap.sessionTodos.filterNot { it.sessionId in expired }
        val proactiveBacklogDispatches = snap.proactiveBacklogDispatches
        val proactiveBacklogSchedule = snap.proactiveBacklogSchedule
        val botBindings = snap.botBindings
        val botTasks = snap.botTasks
        val botTaskRuns = snap.botTaskRuns
        val botTaskSteps = snap.botTaskSteps
        val botEvents = snap.botEvents
        val botApprovals = snap.botApprovals
        val botPublications = snap.botPublications
        val botAnnotations = snap.botAnnotations
        val botMessageCards = snap.botMessageCards
        val botRoutines = snap.botRoutines
        val routineWorkflows = snap.routineWorkflows
        val agentWatchers = snap.agentWatchers
        val agentGoals = snap.agentGoals
        val sessionProactivePreferences = snap.sessionProactivePreferences.filterNot { it.sessionId in expired }
        val sessionTerms = snap.sessionTerms.filterNot { it.sessionId in expired }
        val groupChatMemories = snap.groupChatMemories
        // v2.6.8: 卡片实体（停靠卡 / 悬浮卡）。buildBackup 同时是恢复失败回滚的 recovery point
        // 来源，漏传就会在回滚时清空用户全部卡片。
        val cardEntities = snap.cardEntities
        // Media Studio 生成记录与资产行（单 JSON 导出与回滚恢复点共用）。
        val mediaGenTasks = snap.mediaGenTasks
        val mediaGenAssets = snap.mediaGenAssets
        val remoteComputeNodes = sanitizeRemoteComputeNodesForExport(snap.remoteComputeNodes, includeSecrets)
        // P0-10: 子助手分库(facts_<id>.db)
        val scopedFacts = listScopedFactDbIds().associateWith { id ->
            readScopedFacts(id)
        }.filterValues { it.isNotEmpty() }
        // 设置快照
        val settingsSnapshot = settings.exportSettingsSnapshot(includeSecrets)
        // v4: 文件型存储快照(渠道/连接器/批注/收件箱/插件)
        val fileStores = readFileStores()
        // v4.1: 目录型文件快照(笔记附件/头像)
        val images = imageTransfer.Export()
        sessions.forEach { images.field("inputDraft", it.inputDraft) }
        allMessages.forEach {
            images.field("imageBase64Json", it.imageBase64Json)
            images.field("imageUrlsJson", it.imageUrlsJson)
        }
        groupChatMessages.forEach { images.field("imageBase64Json", it.imageBase64Json) }
        messageOutboxes.forEach { row ->
            images.field("imageBase64Json", row.imageBase64Json)
            row.payloadJson?.let { images.field("payloadJson", it) }
        }
        val binaryFiles = readBinaryFiles(images)

        return Backup(
            version = 5,
            includesUserInbox = true,
            exportedAt = System.currentTimeMillis(),
            sessions = sessions,
            messages = allMessages,
            sessionSummaries = sessionSummaries,
            contextCheckpoints = contextCheckpoints,
            dailyStates = dailyState,
            compiledSections = compiledSections,
            scopedCompiledSections = scopedCompiledSections,
            facts = facts,
            assistants = assistants,
            assistantRoleRevisions = snap.assistantRoleRevisions,
            lorebooks = lorebooks,
            skills = skills,
            artifacts = artifacts,
            quickMessages = quickMessages,
            promptInjections = promptInjections,
            folders = folders,
            groupChats = groupChats,
            groupChatMessages = groupChatMessages,
            scheduledTasks = scheduledTasks,
            scheduledTaskExecutions = scheduledTaskExecutions,
            scheduledTaskCreations = scheduledTaskCreations,
            knowledgeDocs = knowledgeDocs,
            knowledgeStudyTopics = snap.knowledgeStudyTopics,
            knowledgeChunks = knowledgeChunks,
            experiences = experiences,
            milestones = milestones,
            agentMessages = agentMessages,
            quickNotes = quickNotes,
            worldBookEntries = worldBookEntries,
            conversationEvents = conversationEvents,
            conversationTurns = conversationTurns,
            conversationCommandReceipts = conversationCommandReceipts,
            conversationSelections = conversationSelections,
            conversationDisplaySlots = conversationDisplaySlots,
            messageParts = messageParts,
            messageOutboxes = messageOutboxes,
            scopedFacts = scopedFacts,
            translateHistories = translateHistories,
            knowledgeBases = knowledgeBases,
            knowledgeFolders = knowledgeFolders,
            subagentThreads = subagentThreads,
            toolRounds = toolRounds,
            sessionBranchHeads = sessionBranchHeads,
            assistantRelationships = assistantRelationships,
            sessionTodos = sessionTodos,
            pendingThoughts = snap.pendingThoughts,
            proactiveOutcomes = snap.proactiveOutcomes.filterNot { it.sessionId in expired },
            proactiveRelations = snap.proactiveRelations,
            proactiveBacklogDispatches = proactiveBacklogDispatches,
            proactiveBacklogSchedule = proactiveBacklogSchedule,
            botBindings = botBindings,
            botTasks = botTasks,
            botTaskRuns = botTaskRuns,
            botTaskSteps = botTaskSteps,
            botEvents = botEvents,
            botApprovals = botApprovals,
            botPublications = botPublications,
            botAnnotations = botAnnotations,
            botMessageCards = botMessageCards,
            botRoutines = botRoutines,
            routineWorkflows = routineWorkflows,
            agentWatchers = agentWatchers,
            agentGoals = agentGoals,
            remoteComputeNodes = remoteComputeNodes,
            sessionTerms = sessionTerms,
            sessionProactivePreferences = sessionProactivePreferences,
            groupChatMemories = groupChatMemories,
            cardEntities = cardEntities,
            mediaGenTasks = mediaGenTasks,
            mediaGenAssets = mediaGenAssets,
            settingsSnapshot = settingsSnapshot,
            fileStores = fileStores,
            binaryFiles = binaryFiles,
            knowledgeV2Portable = knowledgeV2Portable,
        )
    }

    /**
     * 把 [Backup] 应用到所有 DB(供本地导入和云端恢复复用)。
     * v3: 恢复所有 MuseDb 用户数据表 + DataStore 设置快照。
     *
     * 问题7.1: 跨三个独立 DB 的事务中途失败会导致数据全丢。
     * 改造为"导入前快照 + 失败回滚":先 buildBackup() 拿当前数据快照,
     * 任一 DB 写入抛异常时用快照重新 apply 一次,尽力恢复导入前状态。
     * 问题7.2: 入口先调用 [migrateBackup] 做版本迁移(v1/v2 → v3)。
     * 问题7.3: 恢复 settingsSnapshot 时过滤掉设备相关 key。
     *
     * @return 导入的会话数 + 消息数
     */
    @Suppress("TooGenericExceptionCaught", "ThrowsCount")
    private suspend fun applyBackup(backup: Backup): Pair<Int, Int> {
        require(backup.hasAnyData()) { "空备份文件,已拒绝导入" }
        // 仅供应商设置由一次偏好事务提交，不能让跨库回滚或索引故障波及会话和图片。
        if (backup.isLegacyProviderSettingsOnly()) {
            val partial = backup.settingsSnapshot - SettingsSnapshotPolicy.PORTABLE_CONTENT
            restoreBackupSettings(partial)
            return 0 to 0
        }
        // 问题7.2: 版本迁移(v1/v2 → v3),Backup data class 字段都有默认值,补 version 即可
        val isolated = isolateLegacyJsonFavorites(migrateBackup(backup))
        val migrated = if (backup.version < 5) isolated.withoutMalformedLegacyDraftImages() else isolated
        // Check legacy limits before writing any files or opening a destructive restore transaction.
        val planned = BackupBinaryFiles.restore(migrated.binaryFiles, context.filesDir) { _, _ -> Unit }
        check(planned.skippedFiles == 0) { "原备份含无法恢复的附件，已保留本机数据。" }
        verifyRestoreIndexes()
        ArchivePrivacy.requireReplaceable(context.filesDir)
        val journalEntry = restoreJournal.begin(
            restoreId = "restore-${UUID.randomUUID()}",
            sourceHash = backupHash(migrated),
            backupVersion = migrated.version,
            recoveryFormat = RestoreJournal.RecoveryFormat.NDJSON,
        )
        var currentJournal = journalEntry
        return try {
            currentJournal = restoreJournal.advance(currentJournal, RestoreJournal.Phase.STAGING)
            // 先持久化目标与导入前恢复点；这样跨库提交中途进程被杀后仍能回滚。
            captureLocalRecoveryCredentials(currentJournal)
            restoreStagingStore.writePrivateTarget(currentJournal, migrated)
            restoreStagingStore.writeSnapshot(currentJournal) { writer, sealedOutput ->
                writeNdJsonSnapshot(writer, recoveryPoint = true, protectedOutput = sealedOutput)
            }
            currentJournal = restoreJournal.advance(currentJournal, RestoreJournal.Phase.VALIDATING)
            currentJournal = restoreJournal.advance(currentJournal, RestoreJournal.Phase.COMMITTING)
            val imageFilesBeforeRestore = messageImageStore.snapshotStoredFilePaths()
            val result = applyBackupInternal(migrated)
            currentJournal = restoreJournal.advance(
                currentJournal,
                RestoreJournal.Phase.REBUILDING,
                completedStores = setOf(
                    RestoreJournal.Store.MUSE_DB,
                    RestoreJournal.Store.MEMORY_DB,
                    RestoreJournal.Store.FACT_DB,
                    RestoreJournal.Store.SETTINGS,
                ),
            )
            try {
                sessionRepository.rebuildFtsIndex()
            } catch (error: Exception) {
                Logger.w("BackupService", "恢复后 FTS 重建失败，保留恢复账本: ${error.javaClass.simpleName}")
                throw error
            }
            invalidateRagAfterRestore()
            currentJournal = restoreJournal.advance(
                currentJournal,
                RestoreJournal.Phase.REBUILDING,
                completedStores = currentJournal.completedStores + RestoreJournal.Store.FTS,
            )
            restoreJournal.complete(currentJournal)
            restoreStagingStore.cleanup(currentJournal)
            pruneRestoredMessageImages(imageFilesBeforeRestore)
            result
        } catch (e: kotlin.coroutines.cancellation.CancellationException) {
            handleNdJsonRestoreFailure(currentJournal, e)
            throw e
        } catch (e: Exception) {
            handleNdJsonRestoreFailure(currentJournal, e)
            throw e
        }
    }

    /**
     * 启动时恢复上次被进程终止的跨存储导入。
     *
     * 当前协议选择安全优先：任何未完成恢复都回滚到持久化 recovery point，
     * 而不是继续提交可能已经部分写入的 target。这样不会把半套数据误当成新状态。
     * @return 是否发现并处理了一条未完成恢复账本
     */
    @Suppress("TooGenericExceptionCaught")
    suspend fun recoverIncompleteRestore(gateAlreadyHeld: Boolean = false): Boolean = withContext(Dispatchers.IO) {
        suspend fun restoreBody(): Boolean {
            val entry = restoreJournal.incompleteEntry() ?: return false
            if (entry.recoveryFormat == RestoreJournal.RecoveryFormat.TASK_MERGE) {
                recoverTaskMerge(entry)
                return true
            }
            if (discardUncommittedRestore(entry)) return true
            var current = entry
            return try {
                val imageFilesBeforeRollback = messageImageStore.snapshotStoredFilePaths()
                current = restoreJournal.advance(current, RestoreJournal.Phase.ROLLING_BACK)
                if (entry.recoveryFormat == RestoreJournal.RecoveryFormat.NDJSON) {
                    restoreNdJsonRecoveryPoint(entry)
                } else {
                    verifyRestoreIndexes()
                    val recovery = restoreStagingStore.readRecoveryPoint(entry)
                        ?: error("恢复账本存在，但找不到持久化 recovery point")
                    applyJsonRecoveryPoint(entry, recovery)
                    sessionRepository.rebuildFtsIndex()
                    invalidateRagAfterRestore()
                }
                current = restoreJournal.advance(
                    current,
                    RestoreJournal.Phase.REBUILDING,
                    completedStores = setOf(
                        RestoreJournal.Store.MUSE_DB,
                        RestoreJournal.Store.MEMORY_DB,
                        RestoreJournal.Store.FACT_DB,
                        RestoreJournal.Store.SETTINGS,
                        RestoreJournal.Store.FTS,
                    ),
                )
                restoreJournal.complete(current)
                restoreStagingStore.cleanup(current)
                pruneRestoredMessageImages(imageFilesBeforeRollback)
                Logger.w("BackupService", "启动恢复检查已回滚未完成恢复: phase=${entry.phase}")
                true
            } catch (error: Exception) {
                restoreJournal.fail(current, error)
                Logger.e("BackupService", "启动恢复检查失败，保留恢复副本供诊断: ${error.javaClass.simpleName}")
                false
            }
        }
        if (gateAlreadyHeld) {
            require(io.zer0.common.ProcessWriteGate.restoring) { "恢复闸门未持有" }
            restoreBody()
        } else {
            withBackupImportWriteGate(context) { restoreBody() }
        }
    }

    /**
     * 放弃一个无法回滚的恢复点。
     *
     * 启动自检发现未完成恢复时会尝试回滚；若回滚本身失败（副本缺失、数据库不一致等），
     * 账本会停在 FAILED。`incompleteEntry()` 并不排除 FAILED，因此下次启动会继续
     * 读到同一个坏点并再次失败 —— 用户每次开机都要经历一轮失败恢复。
     *
     * 这里把账本了结（推进到 COMPLETED 后删除），恢复副本文件保留在私有目录供诊断。
     */
    suspend fun abandonIncompleteRestore(cause: Throwable): Boolean = withContext(Dispatchers.IO) {
        val entry = restoreJournal.incompleteEntry() ?: return@withContext false
        resultOf {
            restoreJournal.advance(
                entry,
                RestoreJournal.Phase.FAILED,
                failureReason = "启动回滚失败已放弃: ${cause.javaClass.simpleName}",
            )
        }.onError { _, t -> Logger.w("BackupService", "记录放弃原因失败: ${t?.javaClass?.simpleName}") }

        // complete() 会把相位推到 COMPLETED 并删除账本，使启动自检不再命中。
        restoreJournal.complete(restoreJournal.read() ?: entry)
        Logger.w("BackupService", "已放弃未完成恢复 restoreId=${entry.restoreId}，副本保留供诊断")
        true
    }

    /** 计算字节摘要；云端校验针对上传密文，避免泄露或混淆明文内容。 */
    private fun sha256Hex(bytes: ByteArray): String = Hashing.sha256Hex(bytes)

    /** 仅保存备份内容摘要，避免恢复账本持有用户数据或敏感设置。 */
    private fun backupHash(backup: Backup): String {
        val encoded = json.encodeToString(Backup.serializer(), backup)
        return MessageDigest.getInstance("SHA-256")
            .digest(encoded.toByteArray(Charsets.UTF_8))
            .joinToString("") { byte -> "%02x".format(byte) }
    }

    /**
     * 问题7.2: 备份版本迁移钩子。
     *
     * - v5: 当前版本,无需迁移
     * - v3/v4: 新增文件与调度数据字段走默认空值
     * - v1/v2: 旧版备份仅含 sessions + messages + memory 数据(扩展表为空),
     *   Backup data class 新增字段都有默认值,补 version=5 即可
     */
    private fun migrateBackup(backup: Backup): Backup = when (backup.version) {
        5 -> backup
        4, 3 -> backup.copy(version = 5)
        1, 2 -> {
            Logger.i("BackupService", "迁移备份 v${backup.version} → v5:补默认扩展表字段")
            backup.copy(version = 5)
        }
        else -> error("不支持的备份版本：${backup.version}")
    }

    private fun Backup.withoutMalformedLegacyDraftImages(): Backup {
        if (binaryFiles.isEmpty()) return this
        val drafts = mutableSetOf<String>()
        sessions.forEach { imageTransfer.register("inputDraft", it.inputDraft, drafts) }
        if (drafts.none(binaryFiles::containsKey)) return this

        val required = mutableSetOf<String>()
        messages.forEach {
            imageTransfer.register("imageUrlsJson", it.imageUrlsJson, required)
            imageTransfer.register("imageBase64Json", it.imageBase64Json, required)
        }
        groupChatMessages.forEach { imageTransfer.register("imageBase64Json", it.imageBase64Json, required) }
        messageOutboxes.forEach {
            imageTransfer.register("imageBase64Json", it.imageBase64Json, required)
            imageTransfer.register("payloadJson", it.payloadJson, required)
        }
        val discarded = binaryFiles.filter { (path, encoded) ->
            path in drafts && path !in required &&
                BackupBinaryFiles.resolveTarget(context.filesDir, path) != null && malformedBase64(encoded)
        }.keys
        if (discarded.isEmpty()) return this
        // Binding only published files drops these historical draft references without reusing local bytes.
        Logger.w("BackupService", "已跳过 ${discarded.size} 个旧备份中无法解码的草稿图片")
        return copy(binaryFiles = binaryFiles - discarded)
    }

    private fun malformedBase64(encoded: String): Boolean = try {
        java.util.Base64.getDecoder().decode(encoded)
        false
    } catch (_: IllegalArgumentException) {
        true
    }

    /**
     * 实际执行清空 + 插入的逻辑(供 [applyBackup] 与回滚复用,不再带回滚)。
     *
     * 注意:此方法跨三个独立 DB 各自开事务,无法做到原子性;调用方([applyBackup])负责回滚。
     */
    private suspend fun applyBackupInternal(backup: Backup): Pair<Int, Int> = applyBackupRecords(backup, recovering = false)

    private fun isolateQuickTaskSnapshot(raw: String, isPrivateConversation: (String) -> Boolean): String {
        val library = io.zer0.muse.quicktask.QuickTaskStore.decodeSnapshot(raw)
        val excluded = library.materials.filter { it.chatSessionId?.let(isPrivateConversation) == true }.mapTo(HashSet()) { it.id }
        if (excluded.isEmpty()) return raw
        return io.zer0.muse.quicktask.QuickTaskLibraryCodec.encode(
            library.copy(
                materials = library.materials.filterNot { it.id in excluded },
                receipts = library.receipts.filterNot { it.materialId?.let(excluded::contains) == true },
            ),
        )
    }

    private suspend fun isolateLegacyJsonFavorites(backup: Backup): Backup {
        val isolated = LegacyMiniFavoriteRestore(imageTransfer)
        backup.sessions.forEach(isolated::register)
        backup.messages.forEach(isolated::validateContextOnly)
        if (!isolated.hasIsolatedSources) return backup
        backup.messages.forEach { isolated.registerMessage(it, context.packageName) }
        backup.groupChatMessages.forEach { isolated.registerGroupMessage(it, context.packageName) }
        backup.conversationTurns.forEach { isolated.registerTurn(it.turnId, it.sessionId) }

        val sessions = ArrayList<SessionEntity>(backup.sessions.size)
        val messages = ArrayList<MessageEntity>(backup.messages.size)
        suspend fun addContainer(id: String) {
            isolated.container(id, keepExistingName = true) { false }?.let(sessions::add)
        }
        for (session in backup.sessions) {
            if (session.isLegacyMiniFavoriteContainer()) {
                addContainer(session.id)
            } else if (!session.isMiniPhone) {
                sessions.add(session.copy(parentSessionId = session.parentSessionId?.takeUnless(isolated::isIsolatedSession)))
            }
        }
        for (message in backup.messages) {
            if (isolated.isIsolatedSession(message.sessionId)) {
                if (!isolated.shouldKeep(message)) continue
                addContainer(message.sessionId)
                messages.add(isolated.snapshot(message))
            } else {
                messages.add(isolated.cleanOrdinaryMessage(message))
            }
        }

        fun <T> publicContext(values: List<T>, serializer: kotlinx.serialization.SerializationStrategy<T>): List<T> =
            values.filterNot { isolated.hasPrivateContext(json.encodeToJsonElement(serializer, it)) }

        val outboxes = publicContext(backup.messageOutboxes, MessageOutboxEntity.serializer())
        backup.messageOutboxes.forEach { isolated.registerOutbox(it, retained = false) }
        outboxes.forEach { isolated.registerOutbox(it, retained = true) }
        return backup.copy(
            sessions = sessions,
            messages = messages,
            sessionSummaries = publicContext(backup.sessionSummaries, SessionSummaryEntity.serializer()),
            contextCheckpoints = publicContext(backup.contextCheckpoints, ContextCheckpointEntity.serializer()),
            dailyStates = publicContext(backup.dailyStates, DailyStateEntity.serializer()),
            compiledSections = publicContext(backup.compiledSections, CompiledSectionEntity.serializer()),
            scopedCompiledSections = publicContext(backup.scopedCompiledSections, ScopedCompiledSectionEntity.serializer()),
            facts = publicContext(backup.facts, FactEntity.serializer()),
            skills = publicContext(backup.skills, SkillEntity.serializer()),
            artifacts = publicContext(backup.artifacts, ArtifactEntity.serializer()),
            scheduledTasks = publicContext(backup.scheduledTasks, ScheduledTaskEntity.serializer()),
            scheduledTaskExecutions = publicContext(backup.scheduledTaskExecutions, ScheduledTaskExecutionEntity.serializer()),
            knowledgeDocs = publicContext(backup.knowledgeDocs, KnowledgeDocEntity.serializer()),
            experiences = publicContext(backup.experiences, ExperienceEntity.serializer()),
            milestones = publicContext(backup.milestones, MilestoneEntity.serializer()),
            agentMessages = publicContext(backup.agentMessages, AgentMessageEntity.serializer()),
            conversationEvents = publicContext(backup.conversationEvents, ConversationEventEntity.serializer()),
            conversationTurns = publicContext(backup.conversationTurns, ConversationTurnEntity.serializer()),
            conversationCommandReceipts = publicContext(backup.conversationCommandReceipts, io.zer0.muse.data.conversation.ConversationCommandReceiptEntity.serializer()),
            conversationSelections = publicContext(backup.conversationSelections, io.zer0.muse.data.conversation.ConversationSelectionEntity.serializer()),
            conversationDisplaySlots = publicContext(backup.conversationDisplaySlots, io.zer0.muse.data.conversation.ConversationDisplaySlotEntity.serializer()),
            messageParts = publicContext(backup.messageParts, MessagePartEntity.serializer()),
            messageOutboxes = outboxes,
            subagentThreads = publicContext(backup.subagentThreads, SubagentThreadEntity.serializer()),
            toolRounds = publicContext(backup.toolRounds, ToolRoundEntity.serializer()),
            sessionBranchHeads = publicContext(backup.sessionBranchHeads, SessionBranchHeadEntity.serializer()),
            sessionTodos = publicContext(backup.sessionTodos, io.zer0.muse.data.todo.SessionTodoEntity.serializer()),
            pendingThoughts = publicContext(backup.pendingThoughts, io.zer0.muse.data.proactive.PendingThoughtEntity.serializer()),
            proactiveOutcomes = publicContext(backup.proactiveOutcomes, io.zer0.muse.data.proactive.ProactiveOutcomeEntity.serializer()),
            proactiveBacklogDispatches = publicContext(backup.proactiveBacklogDispatches, io.zer0.muse.data.proactive.ProactiveBacklogDispatchEntity.serializer()),
            sessionProactivePreferences = publicContext(backup.sessionProactivePreferences, io.zer0.muse.proactive.SessionProactivePreferenceEntity.serializer()),
            botBindings = publicContext(backup.botBindings, io.zer0.muse.data.agentbot.BotBindingEntity.serializer()),
            botTasks = publicContext(backup.botTasks, io.zer0.muse.data.agentbot.BotTaskEntity.serializer()),
            botEvents = publicContext(backup.botEvents, io.zer0.muse.data.agentbot.BotEventEntity.serializer()),
            botPublications = publicContext(backup.botPublications, io.zer0.muse.data.agentbot.PublicationOutboxEntity.serializer()),
            botAnnotations = publicContext(backup.botAnnotations, io.zer0.muse.data.agentbot.BotAnnotationEntity.serializer()),
            botMessageCards = publicContext(backup.botMessageCards, io.zer0.muse.data.agentbot.BotMessageCardEntity.serializer()),
            agentWatchers = publicContext(backup.agentWatchers, io.zer0.muse.data.agentbot.AgentWatcherEntity.serializer()),
            agentGoals = publicContext(backup.agentGoals, io.zer0.muse.data.agentbot.AgentGoalEntity.serializer()),
            sessionTerms = publicContext(backup.sessionTerms, io.zer0.muse.data.terms.SessionTermEntity.serializer()),
            cardEntities = publicContext(backup.cardEntities, CardEntityRecord.serializer()),
            mediaGenTasks = publicContext(backup.mediaGenTasks, io.zer0.muse.data.media.MediaGenTaskEntity.serializer()),
            scopedFacts = backup.scopedFacts.mapValues { (_, values) -> publicContext(values, FactEntity.serializer()) },
            fileStores = backup.fileStores.mapValues { (name, content) ->
                if (name == QUICK_TASK_RECORD) isolateQuickTaskSnapshot(content, isolated::isIsolatedSession) else content
            },
            binaryFiles = backup.binaryFiles.filterKeys(isolated::shouldRestoreFile),
        )
    }

    private suspend fun applyBackupRecords(backup: Backup, recovering: Boolean): Pair<Int, Int> {
        val restoreAt = System.currentTimeMillis()
        val restoredBacklog = prepareBacklogForRestore(backup, restoreAt)
        val restoredRemoteComputeNodes = encryptRemoteComputeNodesForRestore(backup.remoteComputeNodes)
        // 1. 导入 MuseDb 主表(sessions + messages)
        db.withTransaction {
            clearConversationStateForRestore(db)
            // v2.x 导入预热:恢复的会话首轮以全量历史构建上下文一次
            backup.sessions.forEach {
                db.sessionDao().insert(if (recovering || it.isLegacyMiniFavoriteContainer()) it else it.copy(warmupPending = true))
            }
            backup.messages.forEach { db.messageDao().upsert(rebaseMessageAssets(it)) }

            // v3: 扩展表(在同一事务中清空 + 插入)
            db.assistantDao().deleteAll()
            db.lorebookDao().deleteAll()
            db.skillDao().deleteAll()
            db.artifactDao().deleteAll()
            db.quickMessageDao().deleteAll()
            db.promptInjectionDao().deleteAll()
            db.folderDao().deleteAll()
            db.groupChatMessageDao().deleteAll()
            db.groupChatDao().deleteAll()
            db.scheduledTaskExecutionDao().deleteAll()
            db.scheduledTaskDao().deleteAll()
            db.knowledgeChunkDao().deleteAll()
            db.knowledgeDocDao().deleteAll()
            db.knowledgeStudyTopicDao().deleteAll()
            db.experienceDao().deleteAll()
            db.milestoneDao().deleteAll()
            db.agentMessageDao().deleteAll()
            // P0-10: 此前缺失的实体
            db.quickNoteDao().deleteAll()
            db.worldBookDao().deleteAll()
            db.conversationEventDao().deleteAll()
            db.conversationTurnDao().deleteAll()
            db.conversationCommandReceiptDao().deleteAll()
            db.conversationSelectionDao().deleteAll()
            db.conversationDisplaySlotDao().deleteAll()
            db.messagePartDao().deleteAll()
            db.messageOutboxDao().deleteAll()
            db.translateHistoryDao().deleteAll()
            db.knowledgeBaseDao().deleteAll()
            db.knowledgeFolderDao().deleteAll()
            db.sessionTodoDao().deleteAll()
            db.pendingThoughtWriteDao().deleteAll()
            db.proactiveOutcomeDao().deleteAll()
            db.proactiveRelationDao().deleteAll()
            db.proactiveBacklogDao().deleteAll()
            db.proactiveBacklogScheduleDao().deleteAll()
            db.sessionProactivePreferenceDao().deleteAll()
            db.botRoutineDao().deleteAll()
            db.routineWorkflowRunDao().deleteAll()
            db.agentGoalDao().deleteAll()
            db.agentWatcherDao().deleteAll()
            db.remoteComputeNodeDao().deleteAll()
            // Media Studio 两张表也要清空：只导不恢复等于白备，只恢复不清空会与旧行混合。
            db.mediaGenDao().deleteAllAssets()
            db.mediaGenDao().deleteAllTasks()
            db.botMessageCardDao().deleteAll()
            db.botAnnotationDao().deleteAll()
            db.publicationOutboxDao().deleteAll()
            db.approvalRequestDao().deleteAll()
            db.botEventDao().deleteAll()
            db.taskStepDao().deleteAll()
            db.taskRunDao().deleteAll()
            db.botTaskDao().deleteAll()
            db.botBindingDao().deleteAll()
            db.sessionTermDao().deleteAll()
            db.assistantRelationshipDao().deleteAll()
            db.subagentThreadDao().deleteAll()
            db.toolRoundDao().deleteAll()
            db.sessionBranchHeadDao().deleteAll()
            db.groupChatMemoryDao().deleteAll()
            // v2.6.8: 卡片实体。DAO 已补 deleteAll（v2.6.9），与其它表同口径，
            // 同在 MuseDb 事务内，失败跟随整体回滚。
            db.cardEntityDao().deleteAll()

            backup.assistants.forEach { assistant ->
                db.assistantDao().upsert(
                    assistant.copy(
                        avatarImageUrl = BackupBinaryFiles.rebasePrivateFileReference(
                            assistant.avatarImageUrl,
                            context.filesDir,
                            context.packageName,
                        ),
                    ),
                )
            }
            db.assistantRoleRevisionDao().insertAll(backup.assistantRoleRevisions)
            backup.lorebooks.forEach { db.lorebookDao().upsert(it) }
            backup.skills.forEach { db.skillDao().upsert(it) }
            backup.artifacts.forEach {
                db.artifactDao().upsert(it.copy(content = rebasePrivatePath(it.content)))
            }
            backup.quickMessages.forEach { db.quickMessageDao().upsert(it) }
            backup.promptInjections.forEach { db.promptInjectionDao().upsert(it) }
            backup.folders.forEach { db.folderDao().insert(it) }
            backup.groupChats.forEach { db.groupChatDao().upsert(it) }
            backup.groupChatMessages.forEach { db.groupChatMessageDao().upsert(rebaseGroupMessageAssets(it)) }
            backup.scheduledTasks.forEach { db.scheduledTaskDao().upsert(it) }
            backup.scheduledTaskExecutions.forEach { db.scheduledTaskExecutionDao().insert(it) }
            backup.scheduledTaskCreations.forEach { db.scheduledTaskDao().insertCreation(it) }
            backup.knowledgeDocs.forEach { db.knowledgeDocDao().upsert(it) }
            backup.knowledgeStudyTopics.forEach { db.knowledgeStudyTopicDao().insert(it) }
            if (backup.knowledgeChunks.isNotEmpty()) db.knowledgeChunkDao().insertAll(backup.knowledgeChunks)
            backup.experiences.forEach { db.experienceDao().upsert(it) }
            backup.milestones.forEach { db.milestoneDao().upsert(it) }
            backup.agentMessages.forEach { db.agentMessageDao().upsert(it) }
            // P0-10: 此前缺失的实体
            backup.quickNotes.forEach { db.quickNoteDao().upsert(it) }
            backup.worldBookEntries.forEach { db.worldBookDao().upsert(it) }
            if (backup.conversationEvents.isNotEmpty()) {
                val insertedEventIds = db.conversationEventDao().insertAll(backup.conversationEvents)
                check(insertedEventIds.all { it != -1L }) {
                    "备份 conversation_events 存在 eventId/主键冲突，拒绝静默丢失事件"
                }
            }
            backup.conversationTurns.forEach { db.conversationTurnDao().upsert(it) }
            backup.conversationCommandReceipts.forEach { db.conversationCommandReceiptDao().insert(it) }
            backup.conversationSelections.forEach { db.conversationSelectionDao().insert(it) }
            backup.conversationDisplaySlots.forEach {
                db.conversationDisplaySlotDao().upsert(it)
            }
            if (backup.messageParts.isNotEmpty()) db.messagePartDao().upsertAll(backup.messageParts)
            backup.messageOutboxes.forEach { db.messageOutboxDao().upsert(it) }
            backup.translateHistories.forEach { db.translateHistoryDao().insert(it) }
            backup.knowledgeBases.forEach { db.knowledgeBaseDao().upsert(it) }
            backup.knowledgeFolders.forEach { db.knowledgeFolderDao().upsert(it) }
            // R9: 恢复知识库 V2 便携备份(完整 revision/目录/绑定/legacy chunks)。
            backup.knowledgeV2Portable?.let { portable ->
                val report = io.zer0.muse.knowledge.backup.KnowledgePortableBackupService(
                    v2Dao = db.knowledgeV2Dao(),
                    folderDao = db.knowledgeFolderV2Dao(),
                    jobDao = db.knowledgeJobDao(),
                ).restore(portable)
                check(report.success) { "知识库 V2 恢复失败: ${report.failureReason}" }
            }
            // v2.6.7: 待办随备份恢复 —— 只导出不恢复等于「备份了但没用」。
            backup.sessionTodos.forEach { db.sessionTodoDao().upsert(it) }
            // v2.6.9: 牵挂账本 / 结果账 / 关系
            backup.pendingThoughts.forEach { db.pendingThoughtDao().upsert(it) }
            backup.proactiveOutcomes.forEach { db.proactiveOutcomeDao().upsert(it) }
            backup.proactiveRelations.forEach { db.proactiveRelationDao().upsert(it) }
            if (restoredBacklog.dispatches.isNotEmpty()) {
                db.proactiveBacklogDao().upsertAll(restoredBacklog.dispatches)
            }
            restoredBacklog.schedule.forEach { db.proactiveBacklogScheduleDao().upsert(it) }
            backup.sessionProactivePreferences.forEach {
                db.sessionProactivePreferenceDao().upsert(it)
            }
            backup.botBindings.forEach { db.botBindingDao().upsert(it) }
            backup.botTasks.forEach { db.botTaskDao().upsert(normalizeBotTaskForRestore(it, restoreAt)) }
            if (backup.botTaskRuns.isNotEmpty()) {
                db.taskRunDao().upsertAll(backup.botTaskRuns.map { normalizeBotRunForRestore(it, restoreAt) })
            }
            if (backup.botTaskSteps.isNotEmpty()) db.taskStepDao().upsertAll(backup.botTaskSteps)
            if (backup.botEvents.isNotEmpty()) db.botEventDao().upsertAll(backup.botEvents)
            if (backup.botApprovals.isNotEmpty()) {
                db.approvalRequestDao().upsertAll(backup.botApprovals.map { normalizeBotApprovalForRestore(it, restoreAt) })
            }
            if (backup.botPublications.isNotEmpty()) db.publicationOutboxDao().upsertAll(backup.botPublications)
            if (backup.botAnnotations.isNotEmpty()) db.botAnnotationDao().upsertAll(backup.botAnnotations)
            if (backup.botMessageCards.isNotEmpty()) db.botMessageCardDao().upsertAll(backup.botMessageCards)
            if (backup.botRoutines.isNotEmpty()) db.botRoutineDao().upsertAll(backup.botRoutines)
            backup.routineWorkflows.forEach { db.routineWorkflowRunDao().upsert(normalizeRoutineWorkflowForRestore(it, restoreAt)) }
            if (backup.agentWatchers.isNotEmpty()) db.agentWatcherDao().upsertAll(backup.agentWatchers)
            if (backup.agentGoals.isNotEmpty()) db.agentGoalDao().upsertAll(backup.agentGoals)
            if (restoredRemoteComputeNodes.isNotEmpty()) db.remoteComputeNodeDao().upsertAll(restoredRemoteComputeNodes)
            // Media Studio：清空阶段已 deleteAll，此处必须回填，否则导出内容被丢弃。
            backup.mediaGenTasks.forEach { db.mediaGenDao().upsertTask(it) }
            backup.mediaGenAssets.forEach { db.mediaGenDao().insertAssets(listOf(rebaseMediaAsset(it))) }
            // v2.7.x(E2): 只导出不恢复等于"备份了但没用"。
            backup.sessionTerms.forEach { db.sessionTermDao().upsert(it) }
            // v2.6.7: 角色关系此前只导出不恢复（既有缺口），换机后亲密度/关系标签全丢。
            backup.assistantRelationships.forEach { db.assistantRelationshipDao().upsert(it) }
            backup.subagentThreads.forEach { db.subagentThreadDao().upsert(it) }
            backup.toolRounds.forEach { db.toolRoundDao().upsertAll(listOf(it)) }
            backup.sessionBranchHeads.forEach {
                db.sessionBranchHeadDao().upsert(it)
            }
            backup.groupChatMemories.forEach { db.groupChatMemoryDao().insert(it) }
            // v2.6.8: 卡片按导出顺序逐条写回。停靠槽位有唯一索引，先校验重复再写，
            // 让坏数据报出可读原因而不是 "UNIQUE constraint failed"。
            // v2.6.9: 清空 + 写回收口到 CardEntityBackup.kt，读写全走 DAO。
            val restoredCardCount = db.replaceCardEntities(backup.cardEntities)
            // v2.6.8: 单 JSON 路径的对账（NDJSON 路径走 verifyInsertedCounts）。
            // 行数不足则抛错，跟其他实体一样 fail-fast 触发 recovery point 回滚。
            verifyCardEntitiesRestored(db, restoredCardCount)
            if (!recovering && !backup.includesUserInbox) {
                io.zer0.muse.data.session.MigrationsB.backfillImportedInbox(db.openHelper.writableDatabase)
            }
        }

        // 2. 导入 memory 数据(MemoryDb — 5 张表)
        memoryDb.withTransaction {
            memoryDb.sessionSummaryDao().deleteAll()
            memoryDb.contextCheckpointDao().deleteAll()
            memoryDb.dailyStateDao().deleteAll()
            memoryDb.compiledSectionDao().deleteAll()
            memoryDb.scopedCompiledSectionDao().deleteAll()
            backup.sessionSummaries.forEach { memoryDb.sessionSummaryDao().upsert(it) }
            backup.contextCheckpoints.forEach { memoryDb.contextCheckpointDao().upsert(it) }
            backup.dailyStates.forEach { memoryDb.dailyStateDao().upsert(it) }
            backup.compiledSections.forEach { memoryDb.compiledSectionDao().upsert(it) }
            // 旧备份没有 provenance 字段：归一化后打上 legacy 基线，避免把「来路不明」
            // 当成「当前可信」；已知不可用（FAILED/STALE/ORPHANED）的行原样保留。
            backup.scopedCompiledSections.forEach {
                memoryDb.scopedCompiledSectionDao().upsert(
                    io.zer0.memory.runtime.MemoryCompiledProjection.normalizeRestored(it),
                )
            }
        }

        // 3. 导入 facts (FactDb)
        restoreSpaceDirectory(backup.fileStores, backup.facts, backup.scopedFacts)
        factDb.replaceFactsFromBackup(backup.facts)

        // 3.5 P0-10: 恢复子助手分库(facts_<id>.db)— 逐库清空 + 写入
        replaceScopedFacts(backup.scopedFacts)

        // 4. 恢复 DataStore 设置快照
        // 问题7.3: 过滤掉设备相关 key(theme_mode 跟随系统、dynamic_color 依赖设备 Material You 等),
        // 避免覆盖目标设备的本地偏好。bool:/int:/long: 前缀也匹配,如 "bool:dynamic_color"。
        clearLegacyRestoreChoices(backup.settingsSnapshot)
        restoreBackupSettings(backup.settingsSnapshot)

        // 5. v4: 恢复文件型存储(渠道/连接器/批注/收件箱/插件)
        writeFileStores(backup.fileStores)
        backup.fileStores[QUICK_TASK_RECORD]?.let {
            io.zer0.muse.quicktask.QuickTaskStore(context).restoreSnapshot(it, merge = false, recovery = recovering)
        }
        io.zer0.muse.workspace.WorkspaceSessionBindingStore(context).restoreSnapshot(
            backup.fileStores["workspace_session_mounts.json"],
            db.sessionDao().observeAll().first().mapTo(mutableSetOf()) { it.id },
        )

        // 5.5 v4.1: 恢复目录型文件(笔记附件/头像)。写失败向上传播 ——
        // 文件型存储与三个 Room 库共享恢复账本,失败才能触发 recovery point 回滚。
        val written = writeBinaryFiles(backup.binaryFiles).writtenImages
        if (!recovering) imageTransfer.bindPublished(db, written::contains)

        return backup.sessions.size to backup.messages.size
    }

    // Only full replacements call this. New snapshots clear the choices in their own settings transaction.
    private suspend fun clearLegacyRestoreChoices(snapshot: Map<String, String>?) {
        if (snapshot?.get(SettingsSnapshotPolicy.PORTABLE_CONTENT) != "1") settings.clearLegacyRestoreChoices()
    }

    private suspend fun restoreBackupSettings(snapshot: Map<String, String>) {
        val filtered = snapshot.filterKeys { it !in DEVICE_SPECIFIC_KEYS }
        if (filtered.isNotEmpty()) {
            settings.restoreSettingsSnapshot(
                rewritePrivateSettingReferences(filtered),
                includeSecrets = SettingsSnapshotPolicy.providerSecretsIncluded(filtered),
            )
        }
    }

    private suspend fun pruneRestoredMessageImages(snapshot: Set<String>) {
        pruneMessageImageSnapshot(messageImageStore, snapshot) { readReferencedMessageImagePaths() }
    }

    private suspend fun readReferencedMessageImagePaths(): Set<String>? {
        if (!BackupBinaryFiles.hasDirectPath(context.filesDir, "muse_images")) return null
        return resultOf {
            db.withTransaction {
                val drafts = messageImageStore.draftImagePaths(db) ?: return@withTransaction null
                val encoded = db.messageDao().getMessageImageFileReferences() + db.groupChatMessageDao().getImageFileReferences()
                encoded.flatMapTo(drafts.toMutableSet()) { json.decodeFromString(ListSerializer(String.serializer()), it) }
            }
        }.onError { _, _ -> Logger.w("BackupService", "无法确认图片引用，跳过清理") }.getOrNull()
    }

    /**
     * v2.6.0 (AUD-DATA-B34): 入库后对账 —— 核对“真实落库行数”而非仅解析行数。
     *
     * B-34 原实现在事务提交前只比对 meta 声明数与解析数；解析通过但缓冲 flush 的
     * upsert 若因约束冲突等丢记录，对账看不出来，结果是“导入成功但数据半缺失”。
     *
     * 这里对能直接取总量的核心表再核一次：声明数 > 实际入库数即视为导入失败
     * （事务尚未提交，抛出会让整个 MuseDb 事务回滚）。取数失败不阻断导入，
     * 只记日志——对账是增益，不能因为统计接口异常让合法备份无法恢复。
     */
    private suspend fun verifyInsertedCounts(expectedCounts: Map<String, Int>, skippedSessionCount: Int = 0) {
        expectedCounts.forEach { (key, expected) ->
            // 旧小手机会话在写入前就被跳过:对账基数要扣除它们,否则会把"按规则跳过"误判成"丢行"
            val base = if (key == "sessions") expected - skippedSessionCount else expected
            if (base <= 0) return@forEach
            val actual = resultOf {
                when (key) {
                    "sessions" -> db.sessionDao().observeAll().first().size
                    "assistants" -> db.assistantDao().getAll().size
                    "assistantRoleRevisions" -> db.assistantRoleRevisionDao().count()
                    "lorebooks" -> db.lorebookDao().getAll().size
                    "skills" -> db.skillDao().getAll().size
                    // 必须与导出侧（getAll()）同口径：observeAllUser() 会排除内建文档，
                    // 新装设备的知识文档全为内建，用它会得到 0，导致自导出的备份无法导回。
                    "knowledgeDocs" -> db.knowledgeDocDao().getAll().size
                    "knowledgeStudyTopics" -> db.knowledgeStudyTopicDao().count()
                    "folders" -> db.folderDao().getAll().size
                    "agentWatchers" -> db.agentWatcherDao().getAll().size
                    "agentGoals" -> db.agentGoalDao().getAll().size
                    "cardEntities" -> db.cardEntityDao().count()
                    // Media Studio 两表同样按 DAO 全量口径核对，与导出侧 getAllTasks/getAllAssets 一致。
                    "mediaGenTasks" -> db.mediaGenDao().getAllTasks().size
                    "mediaGenAssets" -> db.mediaGenDao().getAllAssets().size
                    else -> return@forEach
                }
            }.onError { msg, t ->
                Logger.w("BackupService", "入库对账取数失败($key): $msg", t)
            }.getOrNull() ?: return@forEach
            check(actual >= base) {
                "备份入库数不一致: $key 声明 $base, 实际入库 $actual"
            }
        }
    }
}
