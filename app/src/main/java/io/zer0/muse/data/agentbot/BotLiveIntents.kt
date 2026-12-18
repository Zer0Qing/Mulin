package io.zer0.muse.data.agentbot

import java.text.Normalizer

internal enum class BotLiveIntentKind {
    STATUS,
    PAUSE,
    RESUME,
    CANCEL,
    AMEND,
    TAKEOVER,
    RETURN,
    ASK,
    NEW_TASK,
    CHAT,
}

internal data class BotLiveIntent(
    val command: BotLiveIntentKind,
    val targetTaskId: String? = null,
    val candidates: List<String> = emptyList(),
    val selectionConflict: Boolean = false,
    val holdWrites: Boolean = false,
    val question: String? = null,
    val blockDownload: Boolean = false,
    val blockSubmission: Boolean = false,
    val needsClarification: Boolean = false,
    val pauseRequested: Boolean = false,
    val scopeChanges: List<BotLiveScopeChange> = emptyList(),
    val requiresActionConfirmation: Boolean = false,
    val taskRequest: String? = null,
    val researchReport: Boolean = false,
    val planOnly: Boolean = false,
    val readOnly: Boolean = false,
)

internal object BotLiveIntents {
    /**
     * [text] is the user-authored composer body. [tasks] and [selectedTaskId] come from the
     * current native conversation, with ownership and source checked by the caller.
     * The returned IDs identify proposals and must be revalidated at the write gate.
     */
    fun parse(
        text: String,
        tasks: List<BotTaskEntity>,
        selectedTaskId: String? = null,
        goalTaskIds: Set<String> = emptySet(),
    ): BotLiveIntent {
        val clauses = BotLiveIntentText.clauses(text)
        val planOnly = clauses.any { !it.inheritedUncertainty && BotLiveIntentRules.planOnly.containsMatchIn(it.text) }
        val defer = clauses.any { it.isDirect && BotLiveIntentRules.deferExecution.containsMatchIn(it.text) }
        val methodQuestion = clauses.any { BotLiveIntentRules.researchInquiry.containsMatchIn(it.text) }
        val activeResearch = tasks.any {
            isControllable(it) && (it.taskId in goalTaskIds || isResearchReport(BotLiveIntentText.clauses(it.goal)))
        }
        val researchReport = isResearchReport(clauses)
        if (planOnly || methodQuestion || defer && (!activeResearch || researchReport)) {
            return BotLiveIntent(BotLiveIntentKind.ASK, question = text, planOnly = planOnly, readOnly = true)
        }
        val classified = clauses.map { clause -> clause to control(clause, activeResearch) }
        val controls = classified.mapNotNull { it.second }
        val activeTasks = tasks.distinctBy { it.taskId }.filter(::isControllable)
        val mutating = controls.any { it.command != BotLiveIntentKind.STATUS }
        val newTask = !defer && (researchReport ||
            clauses.firstOrNull()?.let { it.isDirect && BotLiveIntentRules.newTask.matches(it.text) } == true)
        val questionClauses = classified.mapNotNull { (clause, control) ->
            when {
                control?.command == BotLiveIntentKind.STATUS && (mutating || newTask) -> clause
                control == null && isIndependentQuestion(clause) -> clause
                else -> null
            }
        }
        val question = questionClauses.takeIf { it.isNotEmpty() }?.joinToString("\n") { it.original }
        val approval = clauses.any { it.isDirect && BotLiveIntentRules.actionConfirmation.matches(it.text) }

        if (controls.isEmpty() || (newTask && !mutating)) {
            return when {
                approval -> {
                    val target = resolveTarget(activeTasks, selectedTaskId, emptyList())
                    BotLiveIntent(
                        BotLiveIntentKind.ASK,
                        targetTaskId = target.taskId,
                        candidates = target.candidates,
                        question = question,
                        requiresActionConfirmation = true,
                    )
                }
                newTask -> BotLiveIntent(
                    BotLiveIntentKind.NEW_TASK,
                    question = question,
                    taskRequest = if (researchReport && questionClauses.isEmpty()) {
                        text
                    } else {
                        clauses.filterNot { it in questionClauses }.joinToString("\n") { it.original }
                    },
                    researchReport = researchReport,
                )
                question != null && activeTasks.isNotEmpty() -> {
                    val target = resolveTarget(activeTasks, selectedTaskId, emptyList())
                    BotLiveIntent(BotLiveIntentKind.ASK, targetTaskId = target.taskId, question = question)
                }
                else -> BotLiveIntent(BotLiveIntentKind.CHAT)
            }
        }

        val primary = primaryCommand(controls)
        val statusOnly = primary == BotLiveIntentKind.STATUS
        val relevantControls = controls.filter { statusOnly || it.command != BotLiveIntentKind.STATUS }
        val eligibleTasks = when {
            statusOnly -> tasks.distinctBy { it.taskId }
            goalTaskIds.isEmpty() && relevantControls.any { it.scopeChange?.field == BotLiveScopeField.RESEARCH } ->
                activeTasks.filter { isResearchReport(BotLiveIntentText.clauses(it.goal)) }
            else -> activeTasks
        }
        val references = relevantControls.mapNotNull { it.reference }
        val target = if (!statusOnly && newTask && references.isEmpty()) {
            // The trailing control may describe the new request, so a previous selection cannot bind it.
            Target(null, eligibleTasks.map { it.taskId })
        } else {
            resolveTarget(eligibleTasks, selectedTaskId, references)
        }
        val scopes = if (primary == BotLiveIntentKind.AMEND) relevantControls.mapNotNull { it.scopeChange } else emptyList()
        val blockDownload = relevantControls.any { it.blockDownload } || scopes.any { it.field == BotLiveScopeField.DELIVERY }
        val blockSubmission = relevantControls.any { it.blockSubmission }
        val missingScope = primary == BotLiveIntentKind.AMEND &&
            relevantControls.any { it.command == BotLiveIntentKind.AMEND && it.scopeChange == null }
        val requestsRelease = relevantControls.any { it.command == BotLiveIntentKind.RESUME || it.command == BotLiveIntentKind.RETURN }
        val contradictory = requestsRelease && (approval || relevantControls.any { it.command != primary })
        val scopedPause = relevantControls.any { it.command == BotLiveIntentKind.PAUSE && !it.blockDownload && !it.blockSubmission }
        val needsClarification = if (statusOnly) {
            target.taskId == null && (references.isNotEmpty() || selectedTaskId != null)
        } else {
            target.taskId == null || missingScope || contradictory
        }
        return BotLiveIntent(
            command = primary,
            targetTaskId = target.taskId,
            candidates = target.candidates,
            selectionConflict = target.selectionConflict,
            holdWrites = primary in holdCommands || (primary != BotLiveIntentKind.STATUS && needsClarification),
            question = question,
            blockDownload = blockDownload,
            blockSubmission = blockSubmission,
            needsClarification = needsClarification,
            pauseRequested = primary == BotLiveIntentKind.PAUSE || (primary == BotLiveIntentKind.AMEND && scopedPause),
            scopeChanges = scopes,
            requiresActionConfirmation = approval,
        )
    }

    fun isAdditiveResearchSupplement(text: String): Boolean {
        val clause = BotLiveIntentText.clauses(text).singleOrNull()?.takeIf { it.isDirect } ?: return false
        val (body, _) = BotLiveIntentRules.reference(clause)
        return BotLiveIntentRules.researchAmendment(body) != null &&
            listOf("也", "再", "另外也", "also ").any(body::startsWith)
    }

    private fun isResearchReport(clauses: List<BotLiveClause>): Boolean {
        val first = clauses.firstOrNull() ?: return false
        val request = clauses.filter { it.isDirect && !it.containsProtectedText }
        return first in request && BotLiveIntentRules.researchRequest.matches(first.text) &&
            request.any { BotLiveIntentRules.researchReport.containsMatchIn(it.text) } &&
            request.any { BotLiveIntentRules.workspaceDelivery.containsMatchIn(it.text) }
    }

    private fun control(clause: BotLiveClause, activeResearch: Boolean): Control? {
        if (clause.inheritedUncertainty) return null
        val (body, reference) = BotLiveIntentRules.reference(clause)
        if (BotLiveIntentRules.status.matches(body)) return Control(BotLiveIntentKind.STATUS, reference)
        if (!clause.isDirect) return null

        val noDownload = BotLiveIntentRules.noDownload.matches(body)
        val noSubmission = BotLiveIntentRules.noSubmission.matches(body)
        if (noDownload || noSubmission) {
            return Control(BotLiveIntentKind.PAUSE, reference, blockDownload = noDownload, blockSubmission = noSubmission)
        }
        val command = BotLiveIntentRules.commands.firstOrNull { (_, rule) -> rule.matches(body) }?.first
        if (command != null) return Control(command, reference)
        if (activeResearch && BotLiveIntentRules.deferExecution.containsMatchIn(body)) {
            return Control(BotLiveIntentKind.PAUSE, reference)
        }
        val scope = BotLiveIntentRules.scope(body)
            ?: BotLiveIntentRules.researchAmendment(body).takeIf { activeResearch }
        return when {
            scope != null -> Control(BotLiveIntentKind.AMEND, reference, scopeChange = scope)
            BotLiveIntentRules.unspecifiedAmendment.matches(body) -> Control(BotLiveIntentKind.AMEND, reference)
            else -> null
        }
    }

    private fun isIndependentQuestion(clause: BotLiveClause): Boolean {
        if (clause.inheritedUncertainty || clause.text.isBlank()) return false
        return BotLiveIntentRules.independentQuestion.matches(clause.text) ||
            (clause.questionMark && BotLiveIntentRules.questionStart.containsMatchIn(clause.text))
    }

    private fun primaryCommand(controls: Collection<Control>): BotLiveIntentKind {
        return commandPriority.first { command -> controls.any { it.command == command } }
    }

    private fun isControllable(task: BotTaskEntity): Boolean =
        task.status in BotTaskStatus.NON_TERMINAL && task.status != BotTaskStatus.CANCEL_REQUESTED

    private fun resolveTarget(tasks: List<BotTaskEntity>, selectedTaskId: String?, references: List<BotLiveTaskReference>): Target {
        val possible = tasks.map { it.taskId }
        if (references.isEmpty()) {
            if (selectedTaskId != null && selectedTaskId !in possible) return Target(null, possible)
            return Target(selectedTaskId ?: possible.singleOrNull(), if (selectedTaskId == null && possible.size > 1) possible else emptyList())
        }
        val mentioned = references.map { reference ->
            tasks.filter { task ->
                when (reference) {
                    is BotLiveTaskReference.Id -> task.taskId == reference.value
                    is BotLiveTaskReference.Title -> task.goal.isNotBlank() &&
                        normalizeBotLiveText(task.goal).equals(reference.value, ignoreCase = true)
                }
            }.map { it.taskId }.toSet()
        }
        if (mentioned.any { it.isEmpty() }) return Target(null, possible)
        val intersection = mentioned.reduce { a, b -> a intersect b }
        val matched = possible.filter { id -> mentioned.any { id in it } }
        if (intersection.size != 1) return Target(null, matched)
        val referenced = intersection.single()
        if (selectedTaskId == null || selectedTaskId == referenced) return Target(referenced)
        if (selectedTaskId != null && selectedTaskId in possible) {
            // 选中项与唯一点名项不一致时保留两个稳定 ID；冻结由调用方按冲突类型决定。
            return Target(null, listOf(selectedTaskId, referenced), selectionConflict = true)
        }
        return Target(null, matched)
    }

    private val holdCommands = setOf(
        BotLiveIntentKind.CANCEL,
        BotLiveIntentKind.AMEND,
        BotLiveIntentKind.PAUSE,
        BotLiveIntentKind.TAKEOVER,
    )

    private val commandPriority = listOf(
        BotLiveIntentKind.CANCEL,
        BotLiveIntentKind.AMEND,
        BotLiveIntentKind.PAUSE,
        BotLiveIntentKind.TAKEOVER,
        BotLiveIntentKind.RETURN,
        BotLiveIntentKind.RESUME,
        BotLiveIntentKind.STATUS,
    )

    private data class Target(
        val taskId: String?,
        val candidates: List<String> = emptyList(),
        val selectionConflict: Boolean = false,
    )

    private data class Control(
        val command: BotLiveIntentKind,
        val reference: BotLiveTaskReference?,
        val scopeChange: BotLiveScopeChange? = null,
        val blockDownload: Boolean = false,
        val blockSubmission: Boolean = false,
    )
}

internal fun normalizeBotLiveText(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFKC).replace('’', '\'').trim()
