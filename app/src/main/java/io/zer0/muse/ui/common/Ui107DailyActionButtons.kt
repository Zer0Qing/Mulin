package io.zer0.muse.ui.common

import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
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
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseSelectionSheet
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.common.surface.MuseDivider
import io.zer0.muse.ui.common.surface.MuseSurface
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseButtonSize
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.labelMediumStrong
import io.zer0.muse.ui.theme.semiLarge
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
    val approvedPlan = plan?.let { current ->
        current.copy(
            title = current.title.trim(),
            objective = current.objective.trim(),
            steps = planSteps.lineSequence().map(String::trim).filter(String::isNotBlank).toList(),
            deliverable = current.deliverable.trim(),
        )
    }
    MuseSelectionSheet(
        title = stringResource(
            if (selected == DailyActionPanel.DISCUSS) R.string.ui107_dailyact_discuss
            else R.string.ui107_dailyact_plan,
        ),
        subtitle = available?.let { // essential: 简报日期与来源上下文
            listOfNotNull(entry.date, it.sourceTitle, entry.assistantName).filter(String::isNotBlank).joinToString(" · ")
        },
        onDismissRequest = onDismiss,
        canDismiss = { !working },
        footerContent = if (available != null) {
            {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                ) {
                    when {
                        selected == DailyActionPanel.DISCUSS -> MuseCapsuleButton(
                            text = stringResource(R.string.ui107_dailyact_open_discussion),
                            enabled = !working && discussion.isNotBlank(),
                            loading = working,
                            variant = IosCapsuleButtonVariant.Primary,
                            size = MuseButtonSize.Medium,
                            modifier = Modifier.fillMaxWidth().heightIn(min = MuseIconSizes.touchTarget),
                            labelMaxLines = 2,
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
                        selected == DailyActionPanel.PLAN && task == null && approvedPlan != null -> MuseCapsuleButton(
                            text = stringResource(R.string.ui107_dailyact_confirm),
                            enabled = !working && !readingExcerpts.isNullOrEmpty() && approvedPlan.isValid(),
                            loading = working,
                            variant = IosCapsuleButtonVariant.Primary,
                            size = MuseButtonSize.Medium,
                            modifier = Modifier.fillMaxWidth().heightIn(min = MuseIconSizes.touchTarget),
                            labelMaxLines = 2,
                            onClick = {
                                working = true
                                failed = false
                                scope.launch {
                                    try {
                                        val accepted = tasks.acceptUi107DailyAction(entry, approvedPlan, currentGeneration, sources)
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
                    MuseCapsuleButton(
                        text = stringResource(R.string.user_inbox_open_original),
                        onClick = onOpenSource,
                        enabled = !working,
                        variant = IosCapsuleButtonVariant.Secondary,
                        size = MuseButtonSize.Medium,
                        modifier = Modifier.fillMaxWidth().heightIn(min = MuseIconSizes.touchTarget),
                        labelMaxLines = 2,
                    )
                }
            }
        } else {
            null
        },
    ) {
        if (live == null) {
            Box(
                modifier = Modifier.fillMaxWidth().padding(vertical = MuseSpacing.lg),
                contentAlignment = Alignment.Center,
            ) {
                MuseSpinner()
            }
            return@MuseSelectionSheet
        }
        if (available == null) {
            Text(
                stringResource(R.string.ux91_daily_source_unavailable),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            return@MuseSelectionSheet
        }
        when (selected) {
            DailyActionPanel.DISCUSS -> {
                Ui107DailyActionField(discussion, R.string.ui107_dailyact_draft, !working) {
                    discussion = it.take(DAILY_ACTION_TEXT_LIMIT)
                }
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
                    )
                }
            }
        }
        if (failed) {
            Text(
                stringResource(R.string.ui107_dailyact_action_error),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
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
) {
    val colors = MaterialTheme.colorScheme
    val approvedSteps = steps.lineSequence().map(String::trim).filter(String::isNotBlank).toList()
    MuseSurface(
        modifier = Modifier.fillMaxWidth(),
        shape = MuseShapes.semiLarge,
        color = colors.surfaceContainerLow,
        border = BorderStroke(MuseBorderWidth.hairline, colors.outlineVariant),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(MusePaddings.cardInner),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
        ) {
            Text(
                stringResource(R.string.ui107_dailyact_read_scope),
                style = MaterialTheme.typography.labelMediumStrong,
                color = colors.onSurfaceVariant,
            )
            val meta = listOfNotNull(sourceTitle, assistantName).filter(String::isNotBlank).joinToString(" · ")
            if (meta.isNotEmpty()) {
                Text(
                    meta,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            excerpts.forEach { excerpt ->
                SelectionContainer {
                    Text(excerpt, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                }
            }
            Text(
                stringResource(R.string.ui107_dailyact_model_scope),
                style = MaterialTheme.typography.labelSmall,
                color = colors.onSurfaceVariant,
            )
        }
    }
    Ui107DailyActionField(plan.title, R.string.ui107_dailyact_title, enabled) {
        onPlanChange(plan.copy(title = it.take(DAILY_ACTION_TITLE_LIMIT)))
    }
    Ui107DailyActionField(plan.objective, R.string.ui107_dailyact_objective, enabled) {
        onPlanChange(plan.copy(objective = it.take(DAILY_ACTION_TEXT_LIMIT)))
    }
    Ui107DailyActionField(steps, R.string.ui107_dailyact_steps, enabled) {
        onStepsChange(it.take(12 * (DAILY_ACTION_STEP_LIMIT + 1)))
    }
    if (steps.isNotBlank() && (approvedSteps.size > 12 || approvedSteps.any { it.length > DAILY_ACTION_STEP_LIMIT })) {
        Text(
            stringResource(R.string.ui107_dailyact_steps_limit),
            style = MaterialTheme.typography.bodySmall,
            color = colors.error,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
    Ui107DailyActionField(plan.deliverable, R.string.ui107_dailyact_deliverable, enabled) {
        onPlanChange(plan.copy(deliverable = it.take(DAILY_ACTION_TEXT_LIMIT)))
    }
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
    val colors = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
        Box(
            modifier = Modifier
                .clip(MuseShapes.small)
                .background(colors.surfaceContainer)
                .padding(horizontal = MuseSpacing.sm, vertical = MuseSpacing.xs),
        ) {
            Text(
                stringResource(ui107DailyPlanStatus(task.status)),
                style = MaterialTheme.typography.labelMediumStrong,
                color = colors.onSurface,
            )
        }
        approved?.let { plan ->
            MuseSurface(
                modifier = Modifier.fillMaxWidth(),
                shape = MuseShapes.semiLarge,
                color = colors.surfaceContainerLow,
                border = BorderStroke(MuseBorderWidth.hairline, colors.outlineVariant),
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(MusePaddings.cardInner),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                ) {
                    Text(plan.title, style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
                    Text(plan.objective, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                    if (plan.steps.isNotEmpty()) {
                        MuseDivider(startIndent = 0.dp)
                        plan.steps.forEachIndexed { index, step ->
                            Text(
                                stringResource(R.string.ui107_dailyact_step_item, index + 1, step),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurface,
                            )
                        }
                    }
                    if (plan.deliverable.isNotBlank()) {
                        MuseDivider(startIndent = 0.dp)
                        Text(plan.deliverable, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    }
                }
            }
        }
        if (failed) {
            Text(
                stringResource(R.string.ui107_dailyact_result_unavailable),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
        }
        result?.let { text ->
            MuseSurface(
                modifier = Modifier.fillMaxWidth(),
                shape = MuseShapes.semiLarge,
                color = colors.surfaceContainerLow,
                border = BorderStroke(MuseBorderWidth.hairline, colors.outlineVariant),
            ) {
                SelectionContainer(Modifier.fillMaxWidth().padding(MusePaddings.cardInner)) {
                    Text(text, style = MaterialTheme.typography.bodyMedium, color = colors.onSurface)
                }
            }
        }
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
