package io.zer0.muse.data.session

import io.zer0.ai.core.MessageRole

private const val HISTORY_REF_BATCH = 400

/** Reads related versions without advancing the cursor of the underlying history window. */
internal suspend fun MessageDao.expandChatHistoryBranches(
    sessionId: String,
    window: List<MessageEntity>,
): List<MessageEntity> {
    if (window.isEmpty()) return window
    val questions = window.filter { it.role == MessageRole.USER.name }
    val replies = window.filter { it.role == MessageRole.ASSISTANT.name }
    val anchorRefs = replies.mapNotNull { row ->
        row.parentMessageId?.takeIf { row.variantGroupId == "delegation-receipt:${row.id}" }
    }
    val replyVersions = readHistoryVersionGroups(sessionId, MessageRole.ASSISTANT, replies.map { it.historyGroup } + anchorRefs)
    val replyFamilies = (replies + replyVersions).distinctBy { it.id }.groupBy { it.historyGroup }

    val explicitParents = replyFamilies.values.flatten().flatMap { row -> listOfNotNull(row.parentGroupId, row.parentMessageId) }
    val linkedQuestions = readHistoryVersionGroups(sessionId, MessageRole.USER, explicitParents)
    val knownQuestionRefs = linkedQuestions.flatMap { listOf(it.id, it.historyGroup) }.toHashSet()
    val boundary = window.last().takeUnless { row ->
        row.role == MessageRole.USER.name || row.parentGroupId in knownQuestionRefs || row.parentMessageId in knownQuestionRefs
    }

    // With no stored parent, use the position of the oldest reply version to recover its question.
    val inferredParents = replyFamilies.mapNotNull { (group, family) ->
        if (family.size < 2 || family.any { it.parentGroupId != null || it.parentMessageId != null }) return@mapNotNull null
        val first = family.minWith(historyRowOrder)
        getHistoryUserBefore(sessionId, first.historySequence, first.createdAt, first.id)?.let { group to it }
    }.toMap()
    val boundaryQuestion = boundary?.let { getHistoryUserBefore(sessionId, it.historySequence, it.createdAt, it.id) }
    val questionSeeds = questions + linkedQuestions + inferredParents.values + listOfNotNull(boundaryQuestion)
    val questionVersions = readHistoryVersionGroups(sessionId, MessageRole.USER, questionSeeds.map { it.historyGroup })
    val questionRows = (questionSeeds + questionVersions).distinctBy { it.id }
    val questionRefs = questionRows.flatMap { listOf(it.id, it.historyGroup) }.distinct()
    val attachedReplies = questionRefs.chunked(HISTORY_REF_BATCH).flatMap { getHistoryReplies(sessionId, it) }
    // Old question edits can have replies linked only by their original position in the transcript.
    val legacyReplies = questionRows.groupBy { it.historyGroup }.values.filter { it.size > 1 }.flatten().flatMap { question ->
        getHistoryUnlinkedReplies(sessionId, question.historySequence, question.createdAt, question.id)
            .map { it.copy(parentGroupId = question.id) }
    }
    val legacyParents = legacyReplies.associate { it.id to it.parentGroupId }
    val attachedVersions = readHistoryVersionGroups(sessionId, MessageRole.ASSISTANT, (attachedReplies + legacyReplies).map { it.historyGroup })

    val anchors = (replyVersions + attachedReplies + attachedVersions).map { it.id }.distinct()
    val delegationReceipts = anchors.chunked(HISTORY_REF_BATCH).flatMap { getAnchoredDelegationReceipts(sessionId, it) }
    val expanded = (window + questionRows + replyVersions + attachedReplies + legacyReplies + attachedVersions + delegationReceipts)
        .distinctBy { it.id }
    return expanded.sortedWith(historyRowOrder).map { row ->
        val inferredParentId = inferredParents[row.historyGroup]?.id ?: legacyParents[row.id]
        if (row.role == MessageRole.ASSISTANT.name && inferredParentId != null) row.copy(parentGroupId = inferredParentId) else row
    }
}

private val MessageEntity.historyGroup: String get() = variantGroupId ?: id
private val MessageEntity.historySequence: Long get() = if (commitSeq > 0L) commitSeq else seq
private val historyRowOrder = compareBy<MessageEntity>({ it.historySequence }, { it.createdAt }, { it.id })

private suspend fun MessageDao.readHistoryVersionGroups(
    sessionId: String,
    role: MessageRole,
    refs: List<String>,
): List<MessageEntity> = refs.distinct().chunked(HISTORY_REF_BATCH).flatMap { getHistoryVersions(sessionId, role.name, it) }
