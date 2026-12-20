package io.zer0.muse.ui.chat

import io.zer0.ai.core.DelegationCallState
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.ToolCallInfo
import io.zer0.ai.core.UIMessage
import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.muse.tools.APPROVAL_WAIT_LABEL
import io.zer0.muse.tools.ToolResultJudge
import io.zer0.muse.transformer.InternalMarkupSanitizer
import io.zer0.muse.ui.common.chat.ReplyOperation
import io.zer0.muse.ui.common.chat.ReplyOperationStatus
import io.zer0.muse.ui.common.chat.ReplyProcess
import io.zer0.muse.ui.common.chat.ReplyProcessEntry
import io.zer0.muse.ui.common.chat.ReplyReasoningSegment
import io.zer0.muse.ui.common.chat.returnedSuccessfully
import io.zer0.muse.ui.common.chat.visibleReplyOperationKind
import io.zer0.muse.ui.taskcard.TaskStep
import io.zer0.muse.ui.taskcard.TaskStepStatus
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

internal data class ChatReplyTrace(
    val receipts: List<UIMessage>,
    val active: Boolean,
    val toolRoundActive: Boolean,
    val elapsedOriginMs: Long?,
    val generationId: String? = null,
    val showOperations: Boolean = true,
)

internal data class ChatReplyTraceProjection(
    val process: ReplyProcess,
    val detailsById: Map<String, UIMessage>,
    val taskOperationIds: Set<String>,
)

internal data class ChatReplyTraceIndex(
    val receiptsByOwner: Map<String, List<UIMessage>>,
    val ownerByHiddenReceipt: Map<String, String>,
) {
    val ownerIds: Set<String> get() = receiptsByOwner.keys
}

internal fun buildChatReplyTraceIndexFromParents(
    receiptsByOwner: Map<String, List<UIMessage>>,
    pinnedReceiptIds: Set<String> = emptySet(),
): ChatReplyTraceIndex {
    val ownerByHiddenReceipt = linkedMapOf<String, String>()
    receiptsByOwner.forEach { (ownerId, receipts) ->
        receipts.forEach { receipt ->
            val receiptId = receipt.id.toString()
            if (isReplyTraceOnlyReceipt(receipt) && receiptId !in pinnedReceiptIds) {
                ownerByHiddenReceipt[receiptId] = ownerId
            }
        }
    }
    return ChatReplyTraceIndex(
        receiptsByOwner = receiptsByOwner,
        ownerByHiddenReceipt = ownerByHiddenReceipt,
    )
}

internal fun buildChatReplyTraceIndex(
    messages: List<UIMessage>,
    includeOperations: Boolean,
    includeReasoning: Boolean,
    selectionMode: Boolean = false,
    pinnedReceiptIds: Set<String> = emptySet(),
): ChatReplyTraceIndex {
    if (selectionMode || (!includeOperations && !includeReasoning)) {
        return ChatReplyTraceIndex(emptyMap(), emptyMap())
    }
    return buildChatReplyTraceIndexFromParents(
        receiptsByOwner = toolReceiptParents(messages, includeOperations = includeOperations),
        pinnedReceiptIds = pinnedReceiptIds,
    )
}

@Suppress("LongParameterList")
internal fun isRenderableChatWindowMessage(
    message: UIMessage,
    showToolCallDetails: Boolean,
    showProcess: Boolean,
    planMessageIds: Set<String>,
    traceIndex: ChatReplyTraceIndex,
    taskCardOwnerIds: Set<String>,
    hasMultipleBranches: Boolean,
    baseRenderable: (UIMessage) -> Boolean,
): Boolean {
    val id = message.id.toString()
    if (id in traceIndex.ownerByHiddenReceipt) return false
    if (id in planMessageIds || hasMultipleBranches) return true
    if (id in traceIndex.ownerIds) return true
    if (showToolCallDetails && id in taskCardOwnerIds) return true
    return baseRenderable(message)
}

internal fun toolReceiptParents(messages: List<UIMessage>, includeOperations: Boolean = true): Map<String, List<UIMessage>> {
    val owners = messages.filter { it.role == MessageRole.ASSISTANT && it.toolCallInfo == null }
        .mapTo(hashSetOf()) { it.id.toString() }
    return messages.asSequence()
        .filter { it.role == MessageRole.ASSISTANT && it.toolCallInfo != null }
        .filter { includeOperations || it.visibleReasoning().isNotBlank() }
        .mapNotNull { message ->
            val parent = message.parentMessageId ?: message.parentGroupId
            parent?.takeIf { it in owners }?.let { it to message }
        }
        .groupBy({ it.first }, { it.second })
}

internal fun isReplyTraceOnlyReceipt(message: UIMessage): Boolean {
    val info = message.toolCallInfo ?: return false
    return visibleReplyOperationKind(info.toolName) != null &&
        !isInlineDeliverableTool(info.toolName) && info.toolName != "render_data" && info.delegationReceipt == null && info.delegationMembers.isEmpty() &&
        InternalMarkupSanitizer.displayContent(message.content).isBlank() &&
        message.mood.isNullOrBlank() && message.reflection.isNullOrBlank() &&
        message.imageUrls.isEmpty() && message.imageBase64List.isEmpty() &&
        message.artifactIds.isEmpty() && message.videoFileUri.isNullOrBlank() &&
        message.voiceUri.isNullOrBlank() && message.attachments.isEmpty()
}

internal fun projectChatReplyTrace(
    owner: UIMessage,
    trace: ChatReplyTrace,
    taskSteps: List<TaskStep>,
    showReasoning: Boolean,
    currentReasoningMs: Long?,
    thinkingActive: Boolean,
): ChatReplyTraceProjection {
    val operations = linkedMapOf<String, ReplyOperation>()
    val details = linkedMapOf<String, UIMessage>()
    val resolvedReceipts = mutableListOf<UIMessage>()
    val taskIds = hashSetOf<String>()
    val order = mutableListOf<ReplyProcessEntry>()
    val seenReasoning = hashSetOf<String>()
    val ownerReasoning = owner.visibleReasoning()
    val matchingDraftReceipt = if (trace.active && ownerReasoning.isNotBlank()) {
        trace.receipts.lastOrNull {
            !thinkingActive && it.toolCallInfo?.processEvidence?.generationId == trace.generationId &&
                it.visibleReasoning() == ownerReasoning
        }
    } else {
        null
    }

    fun addReasoning(message: UIMessage, durationMs: Long?, active: Boolean = false) {
        val text = if (message.id == owner.id) ownerReasoning else message.visibleReasoning()
        val id = message.id.toString()
        if (showReasoning && text.isNotBlank() && seenReasoning.add(id)) {
            order += ReplyProcessEntry.Reasoning(ReplyReasoningSegment(id, text, durationMs?.takeIf { it >= 0 }, active))
        }
    }

    fun addOperation(operation: ReplyOperation) {
        if (operations.put(operation.id, operation) == null) order += ReplyProcessEntry.Operation(operation)
    }

    val visibleSteps = taskSteps.takeIf { trace.showOperations }.orEmpty()
    val observedTasks = visibleSteps.mapNotNull { step ->
        val active = trace.toolRoundActive && (step.traceGenerationId.isBlank() || step.traceGenerationId == trace.generationId)
        step.toTraceOperation(active)
    }
    val taskOperations = if (observedTasks.isEmpty() && trace.toolRoundActive) {
        listOfNotNull(visibleSteps.firstNotNullOfOrNull { it.toTraceOperation(active = true, includePending = true) })
    } else {
        observedTasks
    }
    val taskById = taskOperations.associateBy { it.id }
    val orderedReceipts = trace.receipts.distinctBy { it.id }
    val latestReceiptByCall = linkedMapOf<String, UIMessage>()
    orderedReceipts.filter { trace.showOperations }.forEach { message ->
        val info = message.toolCallInfo ?: return@forEach
        val operation = receiptOperation(message, info, trace) ?: return@forEach
        val previous = latestReceiptByCall[operation.id]
        // Compare the receipt state before applying the historical fallback to an open call.
        if (preferReceipt(info, previous?.toolCallInfo)) {
            latestReceiptByCall[operation.id] = message
        }
    }
    orderedReceipts.forEach { message ->
        val evidenceDuration = message.toolCallInfo?.processEvidence?.reasoningDurationMs ?: message.reasoningDurationMs
        if (message.id == matchingDraftReceipt?.id) {
            addReasoning(owner, evidenceDuration)
        } else {
            addReasoning(message, evidenceDuration)
        }
        val info = message.toolCallInfo ?: return@forEach
        val id = callKey(message, info)
        val latest = latestReceiptByCall.remove(id) ?: return@forEach
        val latestInfo = latest.toolCallInfo ?: return@forEach
        resolvedReceipts += latest
        val operation = receiptOperation(latest, latestInfo, trace) ?: return@forEach
        val taskOperation = taskById[id]
        addOperation(
            if (taskOperation != null && (taskOperation.attempts > 1 || operation.status.isOpen)) {
                taskOperation.copy(countable = operation.countable || taskOperation.countable)
            } else {
                operation
            },
        )
        if (isReplyTraceOnlyReceipt(latest)) details[id] = latest
    }
    if (owner.toolCallInfo == null) {
        addReasoning(owner, if (thinkingActive) currentReasoningMs else owner.reasoningDurationMs ?: currentReasoningMs, thinkingActive)
    }
    taskOperations.forEach { operation ->
        taskIds += operation.id
        if (operation.id !in operations) addOperation(operation)
    }
    val entries = order.map { entry ->
        when (entry) {
            is ReplyProcessEntry.Reasoning -> entry
            is ReplyProcessEntry.Operation -> ReplyProcessEntry.Operation(operations.getValue(entry.operation.id))
        }
    }
    return ChatReplyTraceProjection(
        process = ReplyProcess(
            entries = entries,
            toolSpanMs = measuredToolSpan(resolvedReceipts, operations.values),
            roundDurationMs = recordedChatReplyElapsed(owner.reasoningReceiptJson).takeUnless { trace.active },
            roundElapsedOriginMs = trace.elapsedOriginMs,
            roundActive = trace.active,
        ),
        detailsById = details,
        taskOperationIds = taskIds,
    )
}

private fun UIMessage.visibleReasoning(): String =
    InternalMarkupSanitizer.stripForDisplay((toolCallInfo?.processEvidence?.reasoning ?: reasoning).orEmpty()).trim()

private fun callKey(message: UIMessage, info: ToolCallInfo): String {
    val evidence = info.processEvidence
    val id = evidence?.callId?.takeIf { it.isNotBlank() } ?: message.toolCallId?.takeIf { it.isNotBlank() }
    return if (id != null) scopedCallKey(id, evidence?.generationId.orEmpty()) else "legacy:${message.id}"
}

private fun scopedCallKey(callId: String, generationId: String): String = "${generationId.length}:$generationId$callId"

private fun preferReceipt(candidate: ToolCallInfo, previous: ToolCallInfo?): Boolean {
    if (previous == null) return true
    fun isOpen(info: ToolCallInfo): Boolean {
        val state = info.delegationReceipt?.state
        return state == DelegationCallState.AWAITING_APPROVAL || state == DelegationCallState.RUNNING ||
            info.processEvidence?.status == "APPROVAL_PENDING"
    }
    if (isOpen(candidate) != isOpen(previous)) return !isOpen(candidate)
    val previousEnd = previous.processEvidence?.finishedAt
    val candidateEnd = candidate.processEvidence?.finishedAt
    return previousEnd == null || (candidateEnd != null && candidateEnd >= previousEnd)
}

private fun receiptOperation(message: UIMessage, info: ToolCallInfo, trace: ChatReplyTrace): ReplyOperation? {
    val kind = visibleReplyOperationKind(info.toolName) ?: return null
    val evidence = info.processEvidence
    val active = trace.active && (evidence?.generationId.isNullOrBlank() || evidence?.generationId == trace.generationId)
    val delegation = info.delegationReceipt
    val status = if (delegation != null) {
        when (delegation.state) {
            DelegationCallState.AWAITING_APPROVAL -> ReplyOperationStatus.WAITING
            DelegationCallState.RUNNING -> ReplyOperationStatus.RUNNING
            DelegationCallState.COMPLETED -> ReplyOperationStatus.SUCCEEDED
            DelegationCallState.REJECTED, DelegationCallState.POLICY_BLOCKED -> ReplyOperationStatus.BLOCKED
            DelegationCallState.APPROVAL_FAILED, DelegationCallState.FAILED -> ReplyOperationStatus.FAILED
            DelegationCallState.CANCELLED -> ReplyOperationStatus.CANCELLED
            DelegationCallState.TIMED_OUT -> ReplyOperationStatus.TIMED_OUT
        }
    } else {
        when (evidence?.status) {
            "SUCCESS" -> kind.returnedSuccessfully()
            "FAILED" -> ReplyOperationStatus.FAILED
            "APPROVAL_PENDING" -> ReplyOperationStatus.WAITING
            "DENIED", "BUDGET_BLOCKED" -> ReplyOperationStatus.BLOCKED
            "CANCELLED", "INTERRUPTED" -> ReplyOperationStatus.CANCELLED
            "TIMED_OUT" -> ReplyOperationStatus.TIMED_OUT
            else -> when {
                info.budgetBlocked -> ReplyOperationStatus.BLOCKED
                info.isSuccess -> kind.returnedSuccessfully()
                info.result.startsWith(ToolResultJudge.UNKNOWN_OUTCOME_PREFIX) -> ReplyOperationStatus.UNKNOWN
                info.result.isNotBlank() -> ReplyOperationStatus.FAILED
                else -> ReplyOperationStatus.UNKNOWN
            }
        }
    }
    val started = when {
        evidence?.startedAt != null -> true
        delegation != null ->
            delegation.state == DelegationCallState.RUNNING ||
                delegation.state == DelegationCallState.COMPLETED
        evidence == null -> info.isSuccess || (info.durationMs ?: 0L) > 0L
        else -> false
    }
    return ReplyOperation(
        id = callKey(message, info),
        kind = kind,
        status = if ((!active && status.isOpen) || delegation?.executionUncertain == true) ReplyOperationStatus.UNKNOWN else status,
        durationMs = if (started && !status.isOpen) {
            val start = evidence?.startedAt
            val finish = evidence?.finishedAt
            if (start != null && finish != null) {
                (finish - start).takeIf { it >= 0 }
            } else {
                info.durationMs?.takeIf { it > 0 }
            }
        } else {
            null
        },
        countable = started,
    )
}

private fun TaskStep.toTraceOperation(active: Boolean, includePending: Boolean = false): ReplyOperation? {
    val id = traceCallId.ifBlank { toolCallId }.takeIf(String::isNotBlank) ?: return null
    val kind = visibleReplyOperationKind(toolName) ?: return null
    val status = when (status) {
        TaskStepStatus.PENDING -> if (includePending) ReplyOperationStatus.PREPARING else return null
        TaskStepStatus.RUNNING -> when {
            !active && traceAttempts == 1 -> ReplyOperationStatus.UNKNOWN
            progressText == APPROVAL_WAIT_LABEL -> ReplyOperationStatus.WAITING
            traceDispatchedAt == null -> ReplyOperationStatus.PREPARING
            else -> ReplyOperationStatus.RUNNING
        }
        TaskStepStatus.SUCCESS -> kind.returnedSuccessfully()
        TaskStepStatus.FAILED -> ReplyOperationStatus.FAILED
        TaskStepStatus.TIMED_OUT -> ReplyOperationStatus.TIMED_OUT
        TaskStepStatus.CANCELLED -> ReplyOperationStatus.CANCELLED
        TaskStepStatus.BUDGET_BLOCKED -> ReplyOperationStatus.BLOCKED
    }
    return ReplyOperation(
        id = scopedCallKey(id, traceGenerationId),
        kind = kind,
        status = status,
        durationMs = traceDispatchedAt?.let { start -> traceFinishedAt?.minus(start)?.takeIf { it >= 0 } },
        attempts = traceAttempts,
        countable = traceDispatchedAt != null,
    )
}

private fun measuredToolSpan(receipts: List<UIMessage>, operations: Collection<ReplyOperation>): Long? {
    val counted = operations.filter { it.countable }
    if (counted.isEmpty() || counted.any { it.status.isOpen || it.attempts > 1 }) return null
    if (counted.size == 1) return counted.single().durationMs
    val byId = receipts.mapNotNull { it.toolCallInfo?.processEvidence }
        .associateBy { scopedCallKey(it.callId, it.generationId) }
    val intervals = counted.map { operation ->
        val evidence = byId[operation.id] ?: return null
        val start = evidence.startedAt ?: return null
        val finish = evidence.finishedAt ?: return null
        if (start < 0 || finish < start || evidence.generationId.isBlank()) return null
        Triple(evidence.generationId, start, finish)
    }
    if (intervals.any { it.first != intervals.first().first }) return null
    return intervals.maxOf { it.third } - intervals.minOf { it.second }
}

private const val PROCESS_TIME_KEY = "replyProcessElapsedMs"

internal fun recordChatReplyElapsed(raw: String?, durationMs: Long?): String? {
    if (durationMs == null && raw == null) return null
    val receipt = chatReplyReceipt(raw)
    if (raw != null && receipt == null) return raw
    val fields = receipt.orEmpty() - PROCESS_TIME_KEY
    return when {
        durationMs != null -> JsonObject(fields + (PROCESS_TIME_KEY to JsonPrimitive(durationMs))).toString()
        fields.isNotEmpty() -> JsonObject(fields).toString()
        else -> null
    }
}

internal fun recordedChatReplyElapsed(raw: String?): Long? =
    (chatReplyReceipt(raw)?.get(PROCESS_TIME_KEY) as? JsonPrimitive)?.longOrNull?.takeIf { it >= 0 }

internal fun chatReasoningReceipt(raw: String?): String? {
    val receipt = chatReplyReceipt(raw) ?: return raw
    if (PROCESS_TIME_KEY !in receipt) return raw
    val fields = receipt - PROCESS_TIME_KEY
    return fields.takeIf { it.isNotEmpty() }?.let { JsonObject(it).toString() }
}

private fun chatReplyReceipt(raw: String?): JsonObject? {
    if (raw == null) return null
    return try {
        AppJson.parseToJsonElement(raw) as? JsonObject
    } catch (error: SerializationException) {
        Logger.w("ChatReplyTrace", "Could not read reply process timing", error)
        null
    }
}
