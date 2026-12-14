package io.zer0.muse.ui.common

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.R
import io.zer0.muse.data.BriefingConversations
import io.zer0.muse.data.DAILY_ACTION_STEP_LIMIT
import io.zer0.muse.data.DAILY_ACTION_TEXT_LIMIT
import io.zer0.muse.data.DAILY_ACTION_TITLE_LIMIT
import io.zer0.muse.data.DailyBriefingRecord
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.Ui107DailyActionPlan
import io.zer0.muse.data.Ui107DailyActionSources
import io.zer0.muse.data.agentbot.AgentBotRepository
import io.zer0.muse.data.agentbot.BotTaskEntity
import io.zer0.muse.data.agentbot.BotTaskScheduler
import io.zer0.muse.data.agentbot.BotTaskStatus
import io.zer0.muse.data.matchesUi107DailyAction
import io.zer0.muse.data.ui107DailyActionId
import io.zer0.muse.ui.common.form.MuseSelectionSheet
import io.zer0.muse.ui.common.form.MuseTextAction
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

internal enum class DailyActionPanel { DISCUSS, PLAN }

@Composable
internal fun Ui107DailyActionSheet(
    entry: DailyBriefingRecord,
    conversations: BriefingConversations,
    panel: DailyActionPanel,
    onDiscuss: suspend (String, suspend () -> Boolean) -> Boolean,
    onOpenSource: () -> Unit,
    onDismiss: () -> Unit,
) {
    val taskId = entry.ui107DailyActionId() ?: return
    val settings: SettingsRepository = koinInject()
    val tasks: AgentBotRepository = koinInject()
    val scheduler: BotTaskScheduler = koinInject()
    val sources = remember(settings, conversations) { Ui107DailyActionSources(settings, conversations) }
    val generation by ProcessWriteGate.restoreChanges.collectAsStateWithLifecycle()
    val live = rememberBriefingContent(entry, conversations, includeImage = false)
    val observedTask by remember(tasks, taskId) { tasks.observeTask(taskId) }
        .collectAsStateWithLifecycle(initialValue = null, minActiveState = Lifecycle.State.RESUMED)
    val task = observedTask?.takeIf { it.matchesUi107DailyAction(entry) }
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val selected = panel
    var seeded by remember(taskId, generation, panel) { mutableStateOf(false) }
    var discussion by remember(taskId, generation) { mutableStateOf("") }
    var plan by remember(taskId, generation) { mutableStateOf<Ui107DailyActionPlan?>(null) }
    var planSteps by remember(taskId, generation) { mutableStateOf("") }
    var readingExcerpts by remember(taskId, generation) { mutableStateOf<List<String>?>(null) }
    var working by remember(taskId, generation) { mutableStateOf(false) }
    var failed by remember(taskId, generation) { mutableStateOf(false) }
    val available = live as? BriefingConversations.Content.Available
    LaunchedEffect(taskId, generation, selected, available) {
        if (seeded || available == null) return@LaunchedEffect
        when (selected) {
            DailyActionPanel.DISCUSS -> {
                discussion = available.article?.suggestion
                    ?: resources.getString(R.string.ui107_dailyact_discuss_seed, available.excerpt)
            }
            DailyActionPanel.PLAN -> {
                val initial = initialUi107DailyPlan(available, resources)
                plan = initial
                planSteps = initial.steps.joinToString("\n")
            }
        }
        seeded = true
    }
    val currentGeneration = ProcessWriteGate.generation
    LaunchedEffect(taskId, generation, selected, available != null, task == null) {
        if (selected != DailyActionPanel.PLAN || available == null || task != null) {
            readingExcerpts = null
            return@LaunchedEffect
        }
        try {
            readingExcerpts = sources.excerpts(entry)?.takeIf { sources.isCurrent(entry, currentGeneration) }
            failed = readingExcerpts.isNullOrEmpty()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Logger.w("DailyAction", "Could not load the confirmed reading scope", error)
            failed = true
        }
    }
    MuseSelectionSheet(
        title = stringResource(
            if (selected == DailyActionPanel.DISCUSS) R.string.ui107_dailyact_discuss
            else R.string.ui107_dailyact_plan,
        ),
        onDismissRequest = onDismiss,
        canDismiss = { !working },
    ) {
        if (live == null) {
            MuseSpinner()
            return@MuseSelectionSheet
        }
        if (available == null) {
            Text(stringResource(R.string.ux91_daily_source_unavailable))
            return@MuseSelectionSheet
        }
        when (selected) {
            DailyActionPanel.DISCUSS -> {
                Ui107DailyActionField(discussion, R.string.ui107_dailyact_draft, !working) {
                    discussion = it.take(DAILY_ACTION_TEXT_LIMIT)
                }
                MuseTextAction(
                    stringResource(R.string.ui107_dailyact_open_discussion),
                    enabled = !working && discussion.isNotBlank(),
                    onClick = {
                        val confirmed = discussion.trim()
                        working = true
                        failed = false
                        scope.launch {
                            try {
                                val canOpen: suspend () -> Boolean = { sources.isCurrent(entry, currentGeneration) }
                                if (canOpen() && onDiscuss(confirmed, canOpen)) onDismiss()
                                else failed = true
                            } catch (error: CancellationException) {
                                throw error
                            } catch (error: Exception) {
                                Logger.w("DailyAction", "Could not open the discussion draft", error)
                                failed = true
                            } finally {
                                working = false
                            }
                        }
                    },
                )
            }
            DailyActionPanel.PLAN -> if (task != null) {
                Ui107DailyPlanReceipt(task, tasks, currentGeneration)
            } else {
                plan?.let { initial ->
                    Ui107DailyPlanEditor(
                        plan = initial,
                        steps = planSteps,
                        excerpts = readingExcerpts.orEmpty(),
                        sourceTitle = available.sourceTitle,
                        assistantName = entry.assistantName,
                        enabled = !working,
                        onPlanChange = { plan = it },
                        onStepsChange = { planSteps = it },
                        onConfirm = { approved ->
                            working = true
                            failed = false
                            scope.launch {
                                try {
                                    val accepted = tasks.acceptUi107DailyAction(entry, approved, currentGeneration, sources)
                                    failed = accepted == null
                                    if (accepted != null) scheduler.requestImmediateTick()
                                } catch (error: CancellationException) {
                                    throw error
                                } catch (error: Exception) {
                                    Logger.w("DailyAction", "Could not confirm the daily plan", error)
                                    failed = true
                                } finally {
                                    working = false
                                }
                            }
                        },
                    )
                }
            }
        }
        if (working) MuseSpinner()
        if (failed) Text(
            stringResource(R.string.ui107_dailyact_action_error),
            color = MaterialTheme.colorScheme.error,
        )
        MuseTextAction(stringResource(R.string.user_inbox_open_original), onClick = onOpenSource, enabled = !working)
    }
}

private fun initialUi107DailyPlan(
    live: BriefingConversations.Content.Available,
    resources: android.content.res.Resources,
): Ui107DailyActionPlan {
    val article = live.article
    val points = article?.points.orEmpty().ifEmpty { listOf(live.excerpt) }
    return Ui107DailyActionPlan(
        title = (article?.title ?: live.excerpt.ifBlank { resources.getString(R.string.ui107_dailyact_plan) })
            .lineSequence().first().take(DAILY_ACTION_TITLE_LIMIT).trim(),
        objective = (article?.suggestion ?: article?.lead ?: live.excerpt)
            .ifBlank { resources.getString(R.string.ui107_dailyact_deliverable_default) }
            .take(DAILY_ACTION_TEXT_LIMIT).trim(),
        steps = points.filter(String::isNotBlank).map {
            resources.getString(R.string.ui107_dailyact_review_step, it).take(DAILY_ACTION_STEP_LIMIT).trim()
        }.ifEmpty { listOf(resources.getString(R.string.ui107_dailyact_deliverable_default)) },
        deliverable = resources.getString(R.string.ui107_dailyact_deliverable_default),
    )
}

@Composable
private fun Ui107DailyPlanEditor(
    plan: Ui107DailyActionPlan,
    steps: String,
    excerpts: List<String>,
    sourceTitle: String?,
    assistantName: String?,
    enabled: Boolean,
    onPlanChange: (Ui107DailyActionPlan) -> Unit,
    onStepsChange: (String) -> Unit,
    onConfirm: (Ui107DailyActionPlan) -> Unit,
) {
    val approved = plan.copy(
        title = plan.title.trim(),
        objective = plan.objective.trim(),
        steps = steps.lineSequence().map(String::trim).filter(String::isNotBlank).toList(),
        deliverable = plan.deliverable.trim(),
    )
    Text(stringResource(R.string.ui107_dailyact_read_scope), style = MaterialTheme.typography.labelLarge)
    sourceTitle?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
    assistantName?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
    excerpts.forEach { excerpt -> SelectionContainer { Text(excerpt, style = MaterialTheme.typography.bodySmall) } }
    Text(stringResource(R.string.ui107_dailyact_model_scope), style = MaterialTheme.typography.bodySmall)
    Ui107DailyActionField(plan.title, R.string.ui107_dailyact_title, enabled) {
        onPlanChange(plan.copy(title = it.take(DAILY_ACTION_TITLE_LIMIT)))
    }
    Ui107DailyActionField(plan.objective, R.string.ui107_dailyact_objective, enabled) {
        onPlanChange(plan.copy(objective = it.take(DAILY_ACTION_TEXT_LIMIT)))
    }
    Ui107DailyActionField(steps, R.string.ui107_dailyact_steps, enabled) {
        onStepsChange(it.take(12 * (DAILY_ACTION_STEP_LIMIT + 1)))
    }
    if (steps.isNotBlank() && (approved.steps.size > 12 || approved.steps.any { it.length > DAILY_ACTION_STEP_LIMIT })) {
        Text(stringResource(R.string.ui107_dailyact_steps_limit), color = MaterialTheme.colorScheme.error)
    }
    Ui107DailyActionField(plan.deliverable, R.string.ui107_dailyact_deliverable, enabled) {
        onPlanChange(plan.copy(deliverable = it.take(DAILY_ACTION_TEXT_LIMIT)))
    }
    MuseTextAction(
        stringResource(R.string.ui107_dailyact_confirm),
        onClick = { onConfirm(approved) },
        enabled = enabled && excerpts.isNotEmpty() && approved.isValid(),
    )
}

@Composable
private fun Ui107DailyActionField(
    value: String,
    @StringRes label: Int,
    enabled: Boolean,
    onChange: (String) -> Unit,
) {
    MuseTextField(
        value = value,
        onValueChange = onChange,
        enabled = enabled,
        label = { Text(stringResource(label)) },
        modifier = Modifier.fillMaxWidth(),
        maxLines = 5,
    )
}

@Composable
private fun Ui107DailyPlanReceipt(task: BotTaskEntity, tasks: AgentBotRepository, generation: Long) {
    var approved by remember(task.taskId, task.revision) { mutableStateOf<Ui107DailyActionPlan?>(null) }
    var result by remember(task.taskId, task.revision, generation) { mutableStateOf<String?>(null) }
    var failed by remember(task.taskId, task.revision, generation) { mutableStateOf(false) }
    LaunchedEffect(task, generation) {
        try {
            approved = AppJson.decodeFromString(Ui107DailyActionPlan.serializer(), task.goal)
            result = tasks.ui107DailyActionResult(task, generation)
            failed = task.status == BotTaskStatus.SUCCEEDED && result.isNullOrBlank()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Logger.w("DailyAction", "Could not load the daily plan receipt", error)
            failed = true
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
        approved?.let { plan ->
            Text(plan.title, style = MaterialTheme.typography.titleMedium)
            Text(plan.objective, style = MaterialTheme.typography.bodyMedium)
            plan.steps.forEachIndexed { index, step ->
                Text(stringResource(R.string.ui107_dailyact_step_item, index + 1, step))
            }
            Text(plan.deliverable, style = MaterialTheme.typography.bodyMedium)
        }
        Text(stringResource(ui107DailyPlanStatus(task.status)), style = MaterialTheme.typography.labelLarge)
        if (failed) Text(stringResource(R.string.ui107_dailyact_result_unavailable))
        result?.let { text -> SelectionContainer { Text(text, style = MaterialTheme.typography.bodyMedium) } }
    }
}

@StringRes
private fun ui107DailyPlanStatus(status: String): Int = when (status) {
    BotTaskStatus.QUEUED -> R.string.agent_bot_status_queued
    BotTaskStatus.RUNNING -> R.string.agent_bot_status_running
    BotTaskStatus.REVIEWING -> R.string.agent_bot_status_reviewing
    BotTaskStatus.WAITING_RESOURCE -> R.string.agent_bot_status_waiting_resource
    BotTaskStatus.WAITING_APPROVAL -> R.string.agent_bot_status_waiting_approval
    BotTaskStatus.CANCEL_REQUESTED -> R.string.agent_bot_status_cancelling
    BotTaskStatus.CANCELLED -> R.string.agent_bot_status_cancelled
    BotTaskStatus.SUCCEEDED -> R.string.bot98_goalstore_completed
    BotTaskStatus.PARTIAL -> R.string.agent_bot_status_partial
    BotTaskStatus.FAILED -> R.string.agent_bot_status_failed
    BotTaskStatus.NEEDS_USER -> R.string.agent_bot_status_needs_user
    else -> R.string.agent_bot_status_unknown
}
