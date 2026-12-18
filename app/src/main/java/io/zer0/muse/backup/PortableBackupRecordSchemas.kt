package io.zer0.muse.backup

import io.zer0.common.AppJson
import io.zer0.memory.fact.FactEntity
import io.zer0.memory.summary.CompiledSectionEntity
import io.zer0.memory.summary.ContextCheckpointEntity
import io.zer0.memory.summary.DailyStateEntity
import io.zer0.memory.summary.ScopedCompiledSectionEntity
import io.zer0.memory.summary.SessionSummaryEntity
import io.zer0.muse.data.agentdm.AgentMessageEntity
import io.zer0.muse.data.artifact.ArtifactEntity
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRoleRevision
import io.zer0.muse.data.computenode.RemoteComputeNodeEntity
import io.zer0.muse.data.experience.ExperienceEntity
import io.zer0.muse.data.groupchat.GroupChatEntity
import io.zer0.muse.data.groupchat.GroupChatMemoryEntity
import io.zer0.muse.data.groupchat.GroupChatMessageEntity
import io.zer0.muse.data.knowledge.KnowledgeBaseEntity
import io.zer0.muse.data.knowledge.KnowledgeChunkEntity
import io.zer0.muse.data.knowledge.KnowledgeDocEntity
import io.zer0.muse.data.knowledge.KnowledgeStudyTopicEntity
import io.zer0.muse.data.lorebook.LorebookEntity
import io.zer0.muse.data.milestone.MilestoneEntity
import io.zer0.muse.data.promptinjection.PromptInjectionEntity
import io.zer0.muse.data.quickmsg.QuickMessageEntity
import io.zer0.muse.data.schedule.ScheduledTaskCreationEntity
import io.zer0.muse.data.schedule.ScheduledTaskEntity
import io.zer0.muse.data.schedule.ScheduledTaskExecutionEntity
import io.zer0.muse.data.session.ConversationEventEntity
import io.zer0.muse.data.session.ConversationTurnEntity
import io.zer0.muse.data.session.FolderEntity
import io.zer0.muse.data.session.MessageEntity
import io.zer0.muse.data.session.MessageOutboxEntity
import io.zer0.muse.data.session.MessagePartEntity
import io.zer0.muse.data.session.SessionBranchHeadEntity
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.ToolRoundEntity
import io.zer0.muse.data.skill.SkillEntity
import io.zer0.muse.data.subagent.SubagentThreadEntity
import io.zer0.muse.ui.translate.TranslateHistoryEntity
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

internal val portableRecordJson = Json(AppJson) {
    isLenient = false
    coerceInputValues = false
}

private val recordSerializers: Map<String, KSerializer<*>> = mapOf(
    "agentGoal" to io.zer0.muse.data.agentbot.AgentGoalEntity.serializer(),
    "agentMessage" to AgentMessageEntity.serializer(),
    "agentWatcher" to io.zer0.muse.data.agentbot.AgentWatcherEntity.serializer(),
    "artifact" to ArtifactEntity.serializer(),
    "assistant" to AssistantEntity.serializer(),
    "assistantRelationship" to io.zer0.muse.data.relationship.AssistantRelationshipEntity.serializer(),
    "assistantRoleRevision" to AssistantRoleRevision.serializer(),
    "botAnnotation" to io.zer0.muse.data.agentbot.BotAnnotationEntity.serializer(),
    "botApproval" to io.zer0.muse.data.agentbot.ApprovalRequestEntity.serializer(),
    "botBinding" to io.zer0.muse.data.agentbot.BotBindingEntity.serializer(),
    "botEvent" to io.zer0.muse.data.agentbot.BotEventEntity.serializer(),
    "botMessageCard" to io.zer0.muse.data.agentbot.BotMessageCardEntity.serializer(),
    "botPublication" to io.zer0.muse.data.agentbot.PublicationOutboxEntity.serializer(),
    "botRoutine" to io.zer0.muse.data.agentbot.BotRoutineEntity.serializer(),
    "botTask" to io.zer0.muse.data.agentbot.BotTaskEntity.serializer(),
    "botTaskRun" to io.zer0.muse.data.agentbot.TaskRunEntity.serializer(),
    "botTaskStep" to io.zer0.muse.data.agentbot.TaskStepEntity.serializer(),
    "cardEntity" to CardEntityRecord.serializer(),
    "compiledSection" to CompiledSectionEntity.serializer(),
    "contextCheckpoint" to ContextCheckpointEntity.serializer(),
    "conversationCommandReceipt" to io.zer0.muse.data.conversation.ConversationCommandReceiptEntity.serializer(),
    "conversationDisplaySlot" to io.zer0.muse.data.conversation.ConversationDisplaySlotEntity.serializer(),
    "conversationEvent" to ConversationEventEntity.serializer(),
    "conversationSelection" to io.zer0.muse.data.conversation.ConversationSelectionEntity.serializer(),
    "conversationTurn" to ConversationTurnEntity.serializer(),
    "dailyState" to DailyStateEntity.serializer(),
    "experience" to ExperienceEntity.serializer(),
    "fact" to FactEntity.serializer(),
    "folder" to FolderEntity.serializer(),
    "groupChat" to GroupChatEntity.serializer(),
    "groupChatMemory" to GroupChatMemoryEntity.serializer(),
    "groupChatMessage" to GroupChatMessageEntity.serializer(),
    "knowledgeBase" to KnowledgeBaseEntity.serializer(),
    "knowledgeChunk" to KnowledgeChunkEntity.serializer(),
    "knowledgeDoc" to KnowledgeDocEntity.serializer(),
    "knowledgeFolder" to io.zer0.muse.data.knowledge.KnowledgeFolderEntity.serializer(),
    "knowledgeStudyTopic" to KnowledgeStudyTopicEntity.serializer(),
    "knowledgeV2Portable" to io.zer0.muse.knowledge.backup.KnowledgePortableBackup.serializer(),
    "lorebook" to LorebookEntity.serializer(),
    "mediaGenAsset" to io.zer0.muse.data.media.MediaGenAssetEntity.serializer(),
    "mediaGenTask" to io.zer0.muse.data.media.MediaGenTaskEntity.serializer(),
    "message" to MessageEntity.serializer(),
    "messageOutbox" to MessageOutboxEntity.serializer(),
    "messagePart" to MessagePartEntity.serializer(),
    "milestone" to MilestoneEntity.serializer(),
    "pendingThought" to io.zer0.muse.data.proactive.PendingThoughtEntity.serializer(),
    "proactiveBacklogDispatch" to io.zer0.muse.data.proactive.ProactiveBacklogDispatchEntity.serializer(),
    "proactiveBacklogSchedule" to io.zer0.muse.data.proactive.ProactiveBacklogScheduleEntity.serializer(),
    "proactiveOutcome" to io.zer0.muse.data.proactive.ProactiveOutcomeEntity.serializer(),
    "proactiveRelation" to io.zer0.muse.data.proactive.ProactiveRelationEntity.serializer(),
    "promptInjection" to PromptInjectionEntity.serializer(),
    "quickMessage" to QuickMessageEntity.serializer(),
    "quickNote" to io.zer0.muse.data.quicknote.QuickNoteEntity.serializer(),
    "remoteComputeNode" to RemoteComputeNodeEntity.serializer(),
    "routineWorkflow" to io.zer0.muse.data.agentbot.RoutineWorkflowRun.serializer(),
    "scheduledTask" to ScheduledTaskEntity.serializer(),
    "scheduledTaskExecution" to ScheduledTaskExecutionEntity.serializer(),
    "scheduledTaskCreation" to ScheduledTaskCreationEntity.serializer(),
    "scopedCompiledSection" to ScopedCompiledSectionEntity.serializer(),
    "scopedFact" to ListSerializer(FactEntity.serializer()),
    "session" to SessionEntity.serializer(),
    "sessionBranchHead" to SessionBranchHeadEntity.serializer(),
    "sessionProactivePreference" to io.zer0.muse.proactive.SessionProactivePreferenceEntity.serializer(),
    "sessionTerm" to io.zer0.muse.data.terms.SessionTermEntity.serializer(),
    "sessionTodo" to io.zer0.muse.data.todo.SessionTodoEntity.serializer(),
    "settings" to MapSerializer(String.serializer(), String.serializer()),
    "skill" to SkillEntity.serializer(),
    "subagentThread" to SubagentThreadEntity.serializer(),
    "summary" to SessionSummaryEntity.serializer(),
    "toolRound" to ToolRoundEntity.serializer(),
    "translateHistory" to TranslateHistoryEntity.serializer(),
    "worldBookEntry" to io.zer0.muse.worldbook.WorldBookEntryEntity.serializer(),
)

internal fun validatePortableRecordData(type: String, data: JsonElement) {
    val serializer = recordSerializers[type] ?: error("备份记录缺少格式定义：$type")
    portableRecordJson.decodeFromJsonElement(serializer, data)
}
