package io.zer0.muse.ui.agentbot

import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.common.resultOf
import io.zer0.muse.data.agentbot.AgentBotRepository
import io.zer0.muse.data.agentbot.BotGoalChatTarget
import io.zer0.muse.data.agentbot.BotGoalPlanRun
import io.zer0.muse.data.agentbot.BotGoalScope
import io.zer0.muse.data.agentbot.BotLiveBinding
import io.zer0.muse.data.agentbot.BotLiveCommandKind
import io.zer0.muse.data.agentbot.BotLiveFeatures
import io.zer0.muse.data.agentbot.BotLiveInputCommand
import io.zer0.muse.data.agentbot.BotLiveIntent
import io.zer0.muse.data.agentbot.BotLiveIntentKind
import io.zer0.muse.data.agentbot.BotLiveIntents
import io.zer0.muse.data.agentbot.BotLiveState
import io.zer0.muse.data.agentbot.BotLiveTaskAdmission
import io.zer0.muse.data.agentbot.BotLiveTaskReceipt
import io.zer0.muse.data.agentbot.BotTaskEntity
import io.zer0.muse.data.agentbot.executionSpaceId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

internal data class BotLiveRow(val task: BotTaskEntity, val state: BotLiveState)

internal data class BotLiveChatScope(val botId: String, val sessionId: String, val spaceId: String, val generation: Long) {
    fun goalScope(): BotGoalScope = BotGoalScope(botId, sessionId, spaceId, generation)

    fun matches(binding: BotLiveBinding): Boolean = botId == binding.botId && sessionId == binding.originSessionId &&
        spaceId == binding.spaceId && generation == binding.generation
}

internal data class BotLiveChatRoute(
    val text: String,
    val quotedMessageId: String?,
    val advisory: Boolean,
    val enabledEpoch: Long,
)

private val goalChatCommands = setOf(
    BotLiveIntentKind.PAUSE, BotLiveIntentKind.CANCEL, BotLiveIntentKind.RESUME, BotLiveIntentKind.AMEND,
)

internal data class BotLiveChatInput(
    val scope: BotLiveChatScope,
    val text: String,
    val rows: List<BotLiveRow>,
    val intent: BotLiveIntent,
    val blockedNewTask: Boolean = false,
    val goals: List<BotGoalChatTarget> = emptyList(),
    val selectedTaskId: String? = null,
    val route: BotLiveChatRoute? = null,
) {
    val goalTarget: BotGoalChatTarget? get() = goals.firstOrNull { it.task.taskId == intent.targetTaskId }
    val activeGoals: Boolean get() = goals.any { it.task.status in io.zer0.muse.data.agentbot.BotTaskStatus.NON_TERMINAL }
    val hasGoalControl: Boolean get() = goalTarget != null && intent.command in goalChatCommands

    fun parse(text: String): BotLiveIntent = BotLiveIntents.parse(
        text, rows.map { it.task } + goals.map(BotGoalChatTarget::intentTask), selectedTaskId,
        goals.mapTo(hashSetOf()) { it.task.taskId },
    )

    val target: BotLiveRow? get() = rows.firstOrNull { it.task.taskId == intent.targetTaskId }
    private val canResolveTarget: Boolean get() = intent.command in selectableCommands && intent.holdWrites

    val command: BotLiveInputCommand?
        get() {
            if (intent.needsClarification || intent.requiresActionConfirmation ||
                intent.targetTaskId == null || intent.candidates.isNotEmpty()
            ) return null
            val kind = intent.command.toLedgerCommand() ?: return null
            return target?.takeIf { it.ux89CanChoose() }?.let { BotLiveInputCommand(it.state.binding, kind) }
        }

    val freezeBindings: List<BotLiveBinding>
        get() {
            if (activeGoals || selectedTaskId != null && rows.none { it.task.taskId == selectedTaskId } ||
                route?.advisory == true || !canResolveTarget ||
                (!intent.needsClarification && !intent.requiresActionConfirmation)
            ) return emptyList()
            // 选中项与点名项冲突只要求用户选择，两个任务都不冻结，取消后照常运行。
            if (intent.selectionConflict) return emptyList()
            val targetId = intent.targetTaskId
            val ids = if (targetId != null) setOf(targetId) else intent.candidates.toSet()
            if (ids.isEmpty()) return emptyList()
            return rows.filter { row -> row.task.taskId in ids && row.ux89CanChoose() }
                .map { it.state.binding }
                .distinct()
        }

    /**
     * 选中项与点名项冲突时，两个候选只用于展示与选定后的一次提交，不写 FREEZE。
     */
    val conflictBindings: List<BotLiveBinding>
        get() {
            if (!intent.selectionConflict || route?.advisory == true || intent.command !in selectableCommands) {
                return emptyList()
            }
            val ids = intent.candidates.toSet()
            if (ids.size != 2) return emptyList()
            val bindings = rows.filter { row -> row.task.taskId in ids && row.ux89CanChoose() }
                .map { it.state.binding }
                .distinct()
            return bindings.takeIf { it.size == 2 }.orEmpty()
        }

    val usesForeground: Boolean get() = !intent.readOnly && intent.command == BotLiveIntentKind.CHAT &&
        text.isNotBlank() && rows.all { it.state.phase.terminal }
    val newTask: Boolean get() = intent.command == BotLiveIntentKind.NEW_TASK && !blockedNewTask
    val requiresLivePermission: Boolean get() = !intent.readOnly && !blockedNewTask &&
        !hasGoalControl && (goalTarget == null || intent.command != BotLiveIntentKind.STATUS)
    val readOnlyQuestion: String?
        get() {
            val question = intent.question
            if (!question.isNullOrBlank()) return question
            return text.takeIf { intent.command == BotLiveIntentKind.CHAT && !usesForeground }
        }

    private companion object {
        val selectableCommands = setOf(BotLiveIntentKind.PAUSE, BotLiveIntentKind.CANCEL, BotLiveIntentKind.AMEND, BotLiveIntentKind.RESUME)
    }
}

private fun BotLiveIntentKind.toLedgerCommand(): BotLiveCommandKind? = when (this) {
    BotLiveIntentKind.PAUSE -> BotLiveCommandKind.PAUSE
    BotLiveIntentKind.CANCEL -> BotLiveCommandKind.CANCEL
    BotLiveIntentKind.AMEND -> BotLiveCommandKind.AMEND
    BotLiveIntentKind.RESUME -> BotLiveCommandKind.RESUME
    BotLiveIntentKind.STATUS, BotLiveIntentKind.TAKEOVER, BotLiveIntentKind.RETURN,
    BotLiveIntentKind.ASK, BotLiveIntentKind.NEW_TASK, BotLiveIntentKind.CHAT,
    -> null
}

@OptIn(ExperimentalCoroutinesApi::class)
internal class BotLiveConversation(
    private val repository: AgentBotRepository,
    private val launches: CoroutineScope,
    private val spaceIds: Flow<String>,
    private val admission: Mutex,
    private val screenCurrent: (botId: String, sessionId: String) -> Boolean,
    private val ownsSession: suspend (botId: String, sessionId: String) -> Boolean,
    private val wakeTask: suspend (taskId: String) -> Unit,
    private val unavailable: () -> Unit,
) {
    private val ledger get() = repository.liveLedger
    private val bound = MutableStateFlow<Pair<String, String>?>(null)
    private val mutableTasks = MutableStateFlow<List<BotLiveRow>>(emptyList())
    private val mutableClarification = MutableStateFlow<List<String>>(emptyList())
    private val mutableClarificationMessageId = MutableStateFlow<String?>(null)
    private val mutableSelected = MutableStateFlow<String?>(null)
    val tasks: StateFlow<List<BotLiveRow>> = mutableTasks.asStateFlow()
    val clarification: StateFlow<List<String>> = mutableClarification.asStateFlow()
    val clarificationMessageId: StateFlow<String?> = mutableClarificationMessageId.asStateFlow()
    val selected: StateFlow<String?> = mutableSelected.asStateFlow()

    private data class Choice(val input: BotLiveChatInput, val messageId: String, val bindings: List<BotLiveBinding>)
    private var choice: Choice? = null
    private var displayedScope: BotLiveChatScope? = null

    init {
        launches.launch {
            combine(bound, spaceIds) { pair, spaceId ->
                pair?.let { (bot, session) ->
                    BotLiveChatScope(bot, session, spaceId, ProcessWriteGate.generation)
                }
            }.collectLatest { scope ->
                if (displayedScope != scope) clearPresentation()
                displayedScope = scope
                val currentLedger = ledger ?: return@collectLatest
                if (scope == null || !ownsSession(scope.botId, scope.sessionId)) return@collectLatest
                resultOf {
                    currentLedger.observeTasks(scope.botId, scope.sessionId, scope.spaceId, scope.generation)
                        .collectLatest { states ->
                            mutableTasks.value = verifiedRows(scope, states)
                        }
                }.onError { _, error -> Logger.w("BotLiveChat", "Could not observe live tasks", error) }
            }
        }
    }

    fun bind(botId: String, sessionId: String) {
        val next = (botId to sessionId).takeIf { botId.isNotBlank() && sessionId.isNotBlank() }
        if (bound.value == next) return
        clearPresentation()
        displayedScope = null
        bound.value = next
    }

    private fun clearPresentation() {
        mutableTasks.value = emptyList()
        mutableSelected.value = null
        dismissChoice()
    }

    suspend fun input(
        botId: String,
        sessionId: String,
        generation: Long,
        spaceId: String?,
        text: String,
        quotedMessageId: String?,
        trusted: Boolean,
        advisory: Boolean = false,
        hasImages: Boolean = false,
        allowAdvisorySupplement: Boolean = false,
        modelText: String = text,
        selectionAtSubmission: String? = selectionFor(botId, sessionId, spaceId, generation),
    ): BotLiveChatInput? {
        val scope = BotLiveChatScope(botId, sessionId, spaceId ?: return null, generation)
        if (!isCurrent(scope, requireEnabled = false)) return null
        val feature = BotLiveFeatures.observe(botId).value
        val advisoryIntent = BotLiveIntent(
            BotLiveIntentKind.CHAT, planOnly = BotLiveIntents.parse(text, emptyList()).planOnly, readOnly = true,
        )
        val maySupplement = advisory && allowAdvisorySupplement && !hasImages &&
            BotLiveIntents.isAdditiveResearchSupplement(text)
        if (advisory && !maySupplement) return BotLiveChatInput(scope, modelText, emptyList(), advisoryIntent)
        if (!feature.enabled && !trusted && !maySupplement || feature.enabled && ledger == null) return null
        val states = if (feature.enabled) ledger?.listTasks(botId, sessionId, scope.spaceId, generation).orEmpty() else emptyList()
        val rows = verifiedRows(scope, states)
        val goals = if (trusted || maySupplement) repository.goalChatTargets(scope.goalScope()) else emptyList()
        if (!isCurrent(scope, requireEnabled = feature.enabled) || BotLiveFeatures.observe(botId).value.enabledEpoch != feature.enabledEpoch) return null
        val quotedTask = quotedMessageId?.let { id ->
            val confirmations = (rows.map { it.task } + goals.map { it.task }).filter { it.requestMessageId == id }
            val drafts = goals.filter { it.plan.sourceMessageId == id && it.task.status in io.zer0.muse.data.agentbot.BotTaskStatus.NON_TERMINAL }
            when {
                confirmations.size == 1 -> confirmations.single().taskId
                drafts.size == 1 -> drafts.single().task.taskId
                drafts.size > 1 -> id
                else -> null
            }
        }
        val selectedTask = quotedTask ?: selectionAtSubmission
        val route = BotLiveChatRoute(text, quotedMessageId, advisory, feature.enabledEpoch)
        val input = BotLiveChatInput(scope, modelText, rows, advisoryIntent, goals = goals, selectedTaskId = selectedTask, route = route)
        val parsed = input.parse(text)
        val intent = when {
            advisory && parsed.command == BotLiveIntentKind.AMEND -> parsed
            advisory -> advisoryIntent
            !feature.enabled && parsed.command == BotLiveIntentKind.STATUS && goals.isNotEmpty() -> parsed.copy(readOnly = true)
            !feature.enabled && parsed.command !in goalChatCommands &&
                !parsed.readOnly && !parsed.researchReport -> return null
            !feature.enabled && parsed.command in goalChatCommands &&
                goals.none { it.task.taskId == parsed.targetTaskId } && goals.none { it.task.taskId in parsed.candidates } -> return null
            !feature.enabled && parsed.needsClarification -> parsed.copy(readOnly = true)
            trusted && hasImages && parsed.command == BotLiveIntentKind.NEW_TASK -> advisoryIntent
            trusted || parsed.requiresActionConfirmation -> parsed
            else -> BotLiveIntent(BotLiveIntentKind.CHAT)
        }
        return input.copy(intent = intent, blockedNewTask = !feature.enabled && parsed.researchReport)
    }

    suspend fun controlStillCurrent(input: BotLiveChatInput): Boolean {
        val route = input.route ?: return false
        val scope = input.scope
        if (BotLiveFeatures.observe(scope.botId).value.enabledEpoch != route.enabledEpoch) return false
        val current = this.input(
            scope.botId, scope.sessionId, scope.generation, scope.spaceId, route.text, route.quotedMessageId,
            trusted = !route.advisory, advisory = route.advisory, allowAdvisorySupplement = route.advisory,
        ) ?: return false
        val expectedGoal = input.goalTarget
        val actualGoal = current.goalTarget
        return current.route?.enabledEpoch == route.enabledEpoch && current.intent == input.intent &&
            current.command == input.command && current.freezeBindings == input.freezeBindings &&
            actualGoal?.task?.revision == expectedGoal?.task?.revision && actualGoal?.runId == expectedGoal?.runId
    }

    private suspend fun verifiedRows(scope: BotLiveChatScope, states: List<BotLiveState>): List<BotLiveRow> {
        val currentLedger = ledger ?: return emptyList()
        if (ProcessWriteGate.restoring || ProcessWriteGate.generation != scope.generation) return emptyList()
        return states.mapNotNull { observed ->
            val id = observed.binding.taskId
            val state = currentLedger.get(id) ?: return@mapNotNull null
            val task = repository.getTask(id) ?: return@mapNotNull null
            if (scope.matches(state.binding) && task.nativeLive && task.botId == scope.botId &&
                task.originSessionId == scope.sessionId && task.executionSpaceId() == scope.spaceId &&
                task.requestMessageId == state.binding.requestMessageId && task.revision == state.binding.revision
            ) {
                BotLiveRow(task, state)
            } else {
                null
            }
        }
    }

    suspend fun isCurrent(
        scope: BotLiveChatScope,
        requireEnabled: Boolean = true,
        requireScreen: Boolean = true,
    ): Boolean = isScopeCurrent(scope, requireEnabled, requireScreen) && spaceIds.first() == scope.spaceId &&
        ownsSession(scope.botId, scope.sessionId) && isScopeCurrent(scope, requireEnabled, requireScreen)

    fun isScreenCurrent(scope: BotLiveChatScope, requireEnabled: Boolean = true): Boolean =
        isScopeCurrent(scope, requireEnabled, requireScreen = true)

    fun isScopeCurrent(scope: BotLiveChatScope, requireEnabled: Boolean, requireScreen: Boolean): Boolean =
        !ProcessWriteGate.restoring && ProcessWriteGate.generation == scope.generation &&
            (!requireScreen || screenCurrent(scope.botId, scope.sessionId)) &&
            (!requireEnabled || BotLiveFeatures.enabled(scope.botId))

    fun afterCommit(input: BotLiveChatInput, messageId: String, frozen: List<String>) {
        if (input.intent.targetTaskId != null && input.command != null) {
            if (input.intent.targetTaskId in mutableClarification.value) dismissChoice()
        }
        if (input.intent.selectionConflict) {
            val candidates = input.conflictBindings
            if (candidates.isNotEmpty() && isScreenCurrent(input.scope)) {
                choice = Choice(input, messageId, candidates)
                mutableClarificationMessageId.value = messageId
                mutableClarification.value = candidates.map { it.taskId }
            }
            frozen.forEach(::wake)
            return
        }
        val candidates = input.freezeBindings.filter { it.taskId in frozen }
        if (input.intent.targetTaskId == null && candidates.isNotEmpty() && isScreenCurrent(input.scope)) {
            choice = Choice(input, messageId, candidates)
            mutableClarificationMessageId.value = messageId
            mutableClarification.value = candidates.map { it.taskId }
        }
        frozen.forEach(::wake)
    }

    fun choose(taskId: String) {
        val source = mutableClarificationMessageId.value ?: return
        choose(taskId, source)
    }

    fun choose(taskId: String, expectedMessageId: String) {
        val pending = choice ?: return
        if (pending.messageId != expectedMessageId) return
        val binding = pending.bindings.firstOrNull { it.taskId == taskId } ?: return
        launchControl {
            if (choice != pending || !isCurrent(pending.input.scope)) return@launchControl
            if (pending.input.intent.selectionConflict) {
                // 冲突未写 FREEZE，选定后按同一来源消息直接提交一次命令。
                val kind = pending.input.intent.command.toLedgerCommand()
                if (kind == null) {
                    select(taskId)
                    dismissChoice()
                    unavailable()
                    return@launchControl
                }
                val command = ledger?.enqueueCommand(binding, kind, pending.messageId)
                if (choice == pending) dismissChoice()
                if (command == null) {
                    unavailable()
                } else {
                    select(taskId)
                    wake(taskId)
                }
                return@launchControl
            }
            val resolved = BotLiveIntents.parse(pending.input.text, pending.input.rows.map { it.task }, taskId)
            val kind = resolved.command.toLedgerCommand()
            if (kind == null || resolved.targetTaskId != taskId || resolved.needsClarification || resolved.requiresActionConfirmation) {
                select(taskId)
                dismissChoice()
                unavailable()
                return@launchControl
            }
            val command = ledger?.resolveClarification(binding, kind, pending.messageId) {
                choice == pending && isCurrent(pending.input.scope) &&
                    BotLiveFeatures.observe(binding.botId).value.enabledEpoch == pending.input.route?.enabledEpoch &&
                    repository.goalChatTargets(pending.input.scope.goalScope()).none {
                        it.task.status in io.zer0.muse.data.agentbot.BotTaskStatus.NON_TERMINAL
                    }
            }
            if (choice == pending) dismissChoice()
            if (command == null) {
                unavailable()
            } else {
                select(taskId)
                wake(taskId)
            }
        }
    }

    fun dismissChoice() {
        choice = null
        mutableClarificationMessageId.value = null
        mutableClarification.value = emptyList()
    }

    fun select(taskId: String?) {
        val scope = displayedScope
        if (taskId == null) {
            mutableSelected.value = null
        } else if (scope != null && isScreenCurrent(scope, requireEnabled = false) &&
            tasks.value.any { it.task.taskId == taskId && scope.matches(it.state.binding) }
        ) {
            mutableSelected.value = taskId
        }
    }

    fun selectionFor(botId: String, sessionId: String, spaceId: String?, generation: Long): String? =
        mutableSelected.value.takeIf { displayedScope == BotLiveChatScope(botId, sessionId, spaceId.orEmpty(), generation) }

    fun selectGoal(run: BotGoalPlanRun) {
        val task = run.task
        val scope = displayedScope ?: return
        if (isScreenCurrent(scope, requireEnabled = false) && task.botId == scope.botId &&
            task.originSessionId == scope.sessionId && task.executionSpaceId() == scope.spaceId
        ) mutableSelected.value = task.taskId
    }

    fun control(taskId: String, kind: BotLiveCommandKind) {
        val row = tasks.value.firstOrNull { it.task.taskId == taskId } ?: return
        control(row, kind)
    }

    fun control(row: BotLiveRow, kind: BotLiveCommandKind) {
        if (kind !in uiControls) return
        val taskId = row.task.taskId
        val scope = displayedScope?.takeIf { it.matches(row.state.binding) } ?: return
        launchControl {
            if (!isCurrent(scope, requireEnabled = kind != BotLiveCommandKind.CANCEL)) return@launchControl
            val result = ledger?.enqueueUiCommand(row.state.binding, kind, UUID.randomUUID().toString(), row.state.stateVersion)
            if (result == null) {
                unavailable()
            } else {
                if (taskId in mutableClarification.value) dismissChoice()
                wake(taskId)
            }
        }
    }

    private fun launchControl(action: suspend () -> Unit) {
        launches.launch {
            resultOf { admission.withLock { action() } }.onError { _, error ->
                Logger.w("BotLiveChat", "Could not save task control", error)
                unavailable()
            }
        }
    }

    fun showReceiptAndWake(
        admission: BotLiveTaskAdmission,
        scope: BotLiveChatScope,
        show: (BotLiveTaskReceipt) -> Unit,
    ) {
        if (ProcessWriteGate.restoring || ProcessWriteGate.generation != scope.generation) return
        if (isScreenCurrent(scope) && BotLiveFeatures.enabled(scope.botId)) admission.receipt?.let(show)
        wake(admission.task.taskId)
    }

    fun wake(taskId: String) {
        val generation = ProcessWriteGate.generation
        launches.launch {
            if (ProcessWriteGate.restoring || ProcessWriteGate.generation != generation) return@launch
            resultOf { wakeTask(taskId) }.onError { _, error -> Logger.w("BotLiveChat", "Could not wake live task", error) }
        }
    }

    suspend fun latestConfirmedAt(row: BotLiveRow): Long? =
        ledger?.latestProgress(row.state.binding)?.takeUnless { it.superseded }?.createdAt

    private companion object {
        val uiControls = setOf(BotLiveCommandKind.PAUSE, BotLiveCommandKind.RESUME, BotLiveCommandKind.CANCEL)
    }
}
