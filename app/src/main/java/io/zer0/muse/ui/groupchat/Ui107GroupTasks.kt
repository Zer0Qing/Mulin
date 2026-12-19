package io.zer0.muse.ui.groupchat

import android.app.DatePickerDialog
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.groupchat.GroupChatEntity
import io.zer0.muse.data.groupchat.GroupChatRepository
import io.zer0.muse.data.groupchat.groupMemberLabel
import io.zer0.muse.data.schedule.SCHEDULED_TASK_IN_PROGRESS
import io.zer0.muse.data.schedule.ScheduledTaskDao
import io.zer0.muse.data.schedule.ScheduledTaskEntity
import io.zer0.muse.data.schedule.ScheduledTaskExecutionDao
import io.zer0.muse.data.schedule.ScheduledTaskExecutionEntity
import io.zer0.muse.data.schedule.explicitScheduledAssistantId
import io.zer0.muse.data.schedule.scheduledAssistantBinding
import io.zer0.muse.data.schedule.scheduleErrorDetail
import io.zer0.muse.schedule.GroupTaskBinding
import io.zer0.muse.schedule.ScheduledTaskRunner
import io.zer0.muse.schedule.Ui107GroupScheduledTask
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseChoiceRow
import io.zer0.muse.ui.common.form.MuseSelectionGroup
import io.zer0.muse.ui.common.form.MuseSelectionSheet
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.form.MuseTimePickerDialog
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.surface.MuseDivider
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.common.surface.MuseSurface
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseButtonSize
import io.zer0.muse.ui.theme.MuseDateFormats
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.semiLarge
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle
import java.util.Date
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import io.zer0.muse.data.primaryLocale

@Composable
internal fun Ui107GroupTasks(
    chat: GroupChatEntity,
    members: List<AssistantEntity>,
    onOpenResult: (String) -> Unit,
    onDismiss: () -> Unit,
    groups: GroupChatRepository = koinInject(),
    dao: ScheduledTaskDao = koinInject(),
    executionDao: ScheduledTaskExecutionDao = koinInject(),
) {
    var retry by remember { mutableStateOf(0) }
    var loadFailed by remember { mutableStateOf(false) }
    val tasks by produceState<List<ScheduledTaskEntity>?>(null, dao, retry) {
        loadFailed = false
        try {
            dao.observeAll().collect { value = it }
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            Logger.w("GroupScheduledTask", "Could not load group tasks", error)
            loadFailed = true
        }
    }
    var selectedId by rememberSaveable(chat.id) { mutableStateOf<String?>(null) }
    var draftId by rememberSaveable(chat.id) { mutableStateOf<String?>(null) }
    var sourceId by rememberSaveable(chat.id) { mutableStateOf<String?>(null) }
    var selectingSource by rememberSaveable(chat.id) { mutableStateOf(false) }
    val bound = tasks.orEmpty().filter { Ui107GroupScheduledTask.binding(it)?.matches(chat) == true }
    val sources = tasks.orEmpty().filter(Ui107GroupScheduledTask::canBind)
    val selected = bound.firstOrNull { it.id == selectedId }
    val source = sources.firstOrNull { it.id == sourceId }
    val draft = draftId
    when {
        draft != null && (sourceId == null || source != null) -> key(draft) {
            GroupTaskEditor(chat, members, draft, source, groups, onSaved = { id ->
                draftId = null
                sourceId = null
                selectedId = id
            }, onBack = { draftId = null; sourceId = null })
        }
        selectingSource -> MuseSelectionSheet(
            title = stringResource(R.string.ui107_group_bind_task),
            onDismissRequest = { selectingSource = false },
        ) {
            val colors = MaterialTheme.colorScheme
            if (sources.isEmpty()) {
                Text(
                    stringResource(R.string.ui107_group_no_bindable),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                )
            } else {
                MuseSurface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MuseShapes.semiLarge,
                    color = colors.surfaceContainerLow,
                    border = BorderStroke(MuseBorderWidth.hairline, colors.outlineVariant),
                ) {
                    Column(Modifier.fillMaxWidth()) {
                        sources.forEachIndexed { index, task ->
                            key(task.id) {
                                if (index > 0) MuseDivider(startIndent = MuseSpacing.md)
                                MuseListItem(
                                    headlineContent = {
                                        Text(task.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    },
                                    trailingContent = {
                                        Icon(
                                            MuseIcons.chevronRight,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(MuseIconSizes.iconSmall),
                                        )
                                    },
                                    onClick = {
                                        selectingSource = false
                                        sourceId = task.id
                                        draftId = task.id
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
        selected != null -> key(selected.id) {
            GroupTaskDetails(chat, members, selected, groups, executionDao, onOpenResult, onBack = { selectedId = null })
        }
        else -> {
            val canCreateOrBind = !chat.isArchived && members.isNotEmpty() && tasks != null && !loadFailed
            val colors = MaterialTheme.colorScheme
            MuseSelectionSheet(
                title = stringResource(R.string.ui107_group_tasks),
                onDismissRequest = onDismiss,
                footerContent = if (canCreateOrBind) {
                    {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                        ) {
                            MuseCapsuleButton(
                                text = stringResource(R.string.ui107_group_create_task),
                                onClick = { sourceId = null; draftId = "group-task:${UUID.randomUUID()}" },
                                variant = IosCapsuleButtonVariant.Primary,
                                size = MuseButtonSize.Medium,
                                modifier = Modifier.fillMaxWidth().heightIn(min = MuseIconSizes.touchTarget),
                                labelMaxLines = 2,
                            )
                            MuseCapsuleButton(
                                text = stringResource(R.string.ui107_group_bind_task),
                                onClick = { selectingSource = true },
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
                when {
                    loadFailed -> MuseSurface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = MuseShapes.semiLarge,
                        color = colors.surfaceContainerLow,
                        border = BorderStroke(MuseBorderWidth.hairline, colors.outlineVariant),
                    ) {
                        MuseListItem(
                            headlineContent = { Text(stringResource(R.string.ui107_group_task_load_failed)) },
                            supportingContent = { Text(stringResource(R.string.common_retry)) }, // essential: 失败重试提示
                            onClick = { retry += 1 },
                        )
                    }
                    tasks == null -> Box(
                        modifier = Modifier.fillMaxWidth().padding(vertical = MuseSpacing.lg),
                        contentAlignment = Alignment.Center,
                    ) {
                        io.zer0.muse.ui.common.state.MuseSpinner()
                    }
                    bound.isEmpty() -> Text(
                        stringResource(R.string.ui107_group_no_tasks),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant,
                    )
                }
                if (draft != null && sourceId != null && tasks != null && source == null) {
                    MuseSurface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = MuseShapes.semiLarge,
                        color = colors.surfaceContainerLow,
                        border = BorderStroke(MuseBorderWidth.hairline, colors.outlineVariant),
                    ) {
                        MuseListItem(
                            headlineContent = { Text(stringResource(R.string.ui107_group_task_unavailable)) },
                            onClick = { draftId = null; sourceId = null },
                        )
                    }
                }
                if (bound.isNotEmpty()) {
                    MuseSurface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = MuseShapes.semiLarge,
                        color = colors.surfaceContainerLow,
                        border = BorderStroke(MuseBorderWidth.hairline, colors.outlineVariant),
                    ) {
                        Column(Modifier.fillMaxWidth()) {
                            bound.forEachIndexed { index, task ->
                                key(task.id) {
                                    if (index > 0) MuseDivider(startIndent = MuseSpacing.md)
                                    MuseListItem(
                                        headlineContent = {
                                            Text(task.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                        },
                                        supportingContent = { // essential: 任务动态状态
                                            Text(groupTaskStatus(task), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        },
                                        trailingContent = {
                                        Icon(
                                            MuseIcons.chevronRight,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(MuseIconSizes.iconSmall),
                                        )
                                    },
                                        onClick = { selectedId = task.id },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private enum class GroupTaskRepeat(val interval: String, val label: Int) {
    ONCE("once", R.string.schedule_interval_once),
    DAILY("daily", R.string.schedule_interval_daily),
    WEEKLY("weekly", R.string.schedule_interval_weekly),
}

@Composable
private fun GroupTaskEditor(
    chat: GroupChatEntity,
    members: List<AssistantEntity>,
    id: String,
    source: ScheduledTaskEntity?,
    groups: GroupChatRepository,
    onSaved: (String) -> Unit,
    onBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val locale = LocalResources.current.primaryLocale()
    val zone = ZoneId.systemDefault()
    val defaultStart = remember(id) {
        val now = System.currentTimeMillis()
        val at = source?.nextRunAt?.takeIf { it > now && !ScheduledTaskRunner.isPlaceholderNextRun(it) } ?: (now + 3_600_000L)
        Instant.ofEpochMilli(at).atZone(zone)
    }
    var label by rememberSaveable { mutableStateOf(source?.name.orEmpty()) }
    var prompt by rememberSaveable { mutableStateOf(source?.prompt.orEmpty()) }
    var memberId by rememberSaveable { mutableStateOf(source?.assistantId?.let(::scheduledAssistantBinding)) }
    var repeatName by rememberSaveable {
        mutableStateOf(GroupTaskRepeat.entries.firstOrNull { it.interval == source?.interval }?.name ?: GroupTaskRepeat.ONCE.name)
    }
    val repeat = GroupTaskRepeat.valueOf(repeatName)
    var date by rememberSaveable { mutableStateOf(defaultStart.toLocalDate().toEpochDay()) }
    var minuteOfDay by rememberSaveable { mutableStateOf(defaultStart.hour * 60 + defaultStart.minute) }
    var showTime by rememberSaveable { mutableStateOf(false) }
    var pickingMembers by rememberSaveable { mutableStateOf(false) }
    var pickingRepeat by rememberSaveable { mutableStateOf(false) }
    var confirming by rememberSaveable { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var errorRes by remember { mutableStateOf<Int?>(null) }
    val assistant = members.firstOrNull { it.id == memberId }
    val localDate = LocalDate.ofEpochDay(date)
    val time = LocalTime.of(minuteOfDay / 60, minuteOfDay % 60)
    val day = if (repeat == GroupTaskRepeat.WEEKLY) localDate.dayOfWeek.value % 7 else null
    val cron = if (repeat == GroupTaskRepeat.ONCE) "" else "${time.minute} ${time.hour} * * ${day ?: "*"}"
    fun nextRun(now: Long): Long = if (repeat == GroupTaskRepeat.ONCE) {
        localDate.atTime(time).atZone(zone).toInstant().toEpochMilli()
    } else {
        ScheduledTaskRunner.computeNextRun(repeat.interval, cron, now)
    }

    when {
        pickingMembers -> MuseSelectionSheet(
            title = stringResource(R.string.ui107_group_task_assistant),
            onDismissRequest = { pickingMembers = false },
        ) {
            MuseSelectionGroup {
                members.forEach { member ->
                    key(member.id) {
                        MuseChoiceRow(
                            title = groupMemberLabel(member, members),
                            selected = memberId == member.id,
                            onClick = {
                                memberId = member.id
                                pickingMembers = false
                            },
                        )
                    }
                }
            }
        }
        pickingRepeat -> MuseSelectionSheet(
            title = stringResource(R.string.ui107_group_task_repeat),
            onDismissRequest = { pickingRepeat = false },
        ) {
            MuseSelectionGroup {
                GroupTaskRepeat.entries.forEach { option ->
                    MuseChoiceRow(
                        title = stringResource(option.label),
                        selected = repeat == option,
                        onClick = {
                            repeatName = option.name
                            pickingRepeat = false
                        },
                    )
                }
            }
        }
        showTime -> MuseTimePickerDialog(
            title = stringResource(R.string.schedule_time_once),
            initialHour = time.hour,
            initialMinute = time.minute,
            onDismiss = { showTime = false },
            onConfirm = { hour, minute -> minuteOfDay = hour * 60 + minute; showTime = false },
        )
        confirming && assistant != null -> MuseDialog(
            title = stringResource(if (source == null) R.string.ui107_group_create_task else R.string.ui107_group_bind_task),
            onDismissRequest = { if (!saving) confirming = false },
            confirmText = stringResource(if (source == null) R.string.ui107_group_create_task else R.string.ui107_group_bind_task),
            confirmEnabled = !saving && !chat.isArchived,
            onConfirm = {
                if (!saving) {
                    saving = true
                    val generation = ProcessWriteGate.generation
                    val now = System.currentTimeMillis()
                    val at = nextRun(now)
                    val binding = GroupTaskBinding(chat.id, chat.createdAt, assistant.id, assistant.createdAt)
                    val task = (source ?: ScheduledTaskEntity(id = id, name = label.trim())).copy(
                        name = label.trim(),
                        prompt = prompt.trim(),
                        assistantId = explicitScheduledAssistantId(assistant.id),
                        interval = repeat.interval,
                        cronExpr = cron,
                        actionType = Ui107GroupScheduledTask.ACTION_TYPE,
                        actionConfigJson = binding.encode(),
                        conditionJson = "",
                        nextTaskIdsJson = "",
                        enabled = true,
                        nextRunAt = at,
                        updatedAt = now,
                    )
                    scope.launch {
                        try {
                            when {
                                at <= now || ScheduledTaskRunner.isPlaceholderNextRun(at) -> {
                                    errorRes = R.string.ui107_group_task_future
                                    confirming = false
                                }
                                groups.saveBoundTask(task, source, generation) -> onSaved(task.id)
                                else -> errorRes = R.string.common_save_failed
                            }
                        } catch (error: Exception) {
                            if (error is CancellationException) throw error
                            Logger.w("GroupScheduledTask", "Could not save group task", error)
                            errorRes = R.string.common_save_failed
                        } finally {
                            saving = false
                        }
                    }
                }
            },
            content = {
                val colors = MaterialTheme.colorScheme
                Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(MusePaddings.itemGap)) {
                    Text(
                        stringResource(R.string.ui107_group_task_confirmation, assistant.name, chat.name),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurface,
                    )
                    Text(
                        stringResource(R.string.schedule_next_run, groupTaskTime(nextRun(System.currentTimeMillis()))),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                    MuseSurface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = MuseShapes.medium,
                        color = colors.surfaceContainerLow,
                        border = BorderStroke(MuseBorderWidth.hairline, colors.outlineVariant),
                    ) {
                        Text(
                            prompt.trim(),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                            modifier = Modifier.padding(MusePaddings.cardInner),
                        )
                    }
                    errorRes?.let {
                        Text(stringResource(it), style = MaterialTheme.typography.bodySmall, color = colors.error)
                    }
                }
            },
        )
        else -> {
            val colors = MaterialTheme.colorScheme
            MuseSelectionSheet(
                title = stringResource(if (source == null) R.string.ui107_group_create_task else R.string.ui107_group_bind_task),
                onDismissRequest = onBack,
                maxHeightFraction = 0.86f,
                footerContent = {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                    ) {
                        MuseCapsuleButton(
                            text = stringResource(R.string.action_back),
                            onClick = onBack,
                            variant = IosCapsuleButtonVariant.Secondary,
                            size = MuseButtonSize.Medium,
                            modifier = Modifier.weight(1f).heightIn(min = MuseIconSizes.touchTarget),
                        )
                        MuseCapsuleButton(
                            text = stringResource(R.string.ui107_group_review_task),
                            enabled = label.isNotBlank() && prompt.isNotBlank() && assistant != null && !chat.isArchived,
                            variant = IosCapsuleButtonVariant.Primary,
                            size = MuseButtonSize.Medium,
                            modifier = Modifier.weight(1f).heightIn(min = MuseIconSizes.touchTarget),
                            onClick = {
                                val now = System.currentTimeMillis()
                                if (nextRun(now) > now && !ScheduledTaskRunner.isPlaceholderNextRun(nextRun(now))) {
                                    errorRes = null
                                    confirming = true
                                } else errorRes = R.string.ui107_group_task_future
                            },
                        )
                    }
                },
            ) {
                Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                    MuseTextField(
                        value = label,
                        onValueChange = { label = it.take(120) },
                        label = { Text(stringResource(R.string.schedule_task_name)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    MuseTextField(
                        value = prompt,
                        onValueChange = { prompt = it.take(4000) },
                        label = { Text(stringResource(R.string.ui107_group_task_prompt)) },
                        minLines = 3,
                        maxLines = 6,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    MuseSurface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = MuseShapes.semiLarge,
                        color = colors.surfaceContainerLow,
                        border = BorderStroke(MuseBorderWidth.hairline, colors.outlineVariant),
                    ) {
                        Column(Modifier.fillMaxWidth()) {
                            MuseListItem(
                                headlineContent = { Text(stringResource(R.string.ui107_group_task_assistant)) },
                                supportingContent = assistant?.let { { Text(groupMemberLabel(it, members)) } }, // essential: 已选群成员
                                trailingContent = {
                                        Icon(
                                            MuseIcons.chevronRight,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(MuseIconSizes.iconSmall),
                                        )
                                    },
                                onClick = { pickingMembers = true },
                            )
                            MuseDivider(startIndent = MuseSpacing.md)
                            MuseListItem(
                                headlineContent = { Text(stringResource(R.string.ui107_group_task_repeat)) },
                                supportingContent = { Text(stringResource(repeat.label)) }, // essential: 已选重复频率
                                trailingContent = {
                                        Icon(
                                            MuseIcons.chevronRight,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(MuseIconSizes.iconSmall),
                                        )
                                    },
                                onClick = { pickingRepeat = true },
                            )
                            if (repeat != GroupTaskRepeat.DAILY) {
                                MuseDivider(startIndent = MuseSpacing.md)
                                MuseListItem(
                                    headlineContent = { Text(stringResource(R.string.ui107_group_task_date)) },
                                    supportingContent = { // essential: 已选执行日期
                                        Text(
                                            if (repeat == GroupTaskRepeat.WEEKLY) localDate.dayOfWeek.getDisplayName(TextStyle.FULL, locale)
                                            else localDate.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale)),
                                        )
                                    },
                                    trailingContent = {
                                        Icon(
                                            MuseIcons.chevronRight,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(MuseIconSizes.iconSmall),
                                        )
                                    },
                                    onClick = {
                                        DatePickerDialog(context, { _, year, month, dayOfMonth ->
                                            date = LocalDate.of(year, month + 1, dayOfMonth).toEpochDay()
                                        }, localDate.year, localDate.monthValue - 1, localDate.dayOfMonth).show()
                                    },
                                )
                            }
                            MuseDivider(startIndent = MuseSpacing.md)
                            MuseListItem(
                                headlineContent = { Text(stringResource(R.string.schedule_time_once)) },
                                supportingContent = { // essential: 已选执行时间
                                    val example = localDate.atTime(time).atZone(zone).toInstant().toEpochMilli()
                                    Text(android.text.format.DateFormat.getTimeFormat(context).format(Date(example)))
                                },
                                trailingContent = {
                                        Icon(
                                            MuseIcons.chevronRight,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(MuseIconSizes.iconSmall),
                                        )
                                    },
                                onClick = { showTime = true },
                            )
                        }
                    }
                    errorRes?.let {
                        Text(stringResource(it), style = MaterialTheme.typography.bodySmall, color = colors.error)
                    }
                }
            }
        }
    }
}

@Composable
private fun GroupTaskDetails(
    chat: GroupChatEntity,
    members: List<AssistantEntity>,
    task: ScheduledTaskEntity,
    groups: GroupChatRepository,
    executionDao: ScheduledTaskExecutionDao,
    onOpenResult: (String) -> Unit,
    onBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var retry by remember { mutableStateOf(0) }
    var historyFailed by remember { mutableStateOf(false) }
    val history by produceState<List<ScheduledTaskExecutionEntity>?>(null, task.id, retry) {
        historyFailed = false
        try {
            executionDao.observeByTaskId(task.id, 30).collect { value = it }
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            Logger.w("GroupScheduledTask", "Could not load group task history", error)
            historyFailed = true
        }
    }
    var working by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var deleting by rememberSaveable { mutableStateOf(false) }
    var executionId by rememberSaveable { mutableStateOf<String?>(null) }
    val run = history?.firstOrNull { it.id == executionId }
    val binding = Ui107GroupScheduledTask.binding(task)
    val assistant = binding?.let { target -> members.firstOrNull { target.matches(it) } }
    val canResume = assistant != null && !chat.isArchived &&
        (task.interval != "once" || task.nextRunAt > System.currentTimeMillis()) &&
        task.nextRunAt != SCHEDULED_TASK_IN_PROGRESS

    fun mutate(operation: suspend (Long) -> Boolean) {
        if (working) return
        val generation = ProcessWriteGate.generation
        working = true
        failed = false
        scope.launch {
            try {
                failed = !operation(generation)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                Logger.w("GroupScheduledTask", "Could not update group task", error)
                failed = true
            } finally {
                working = false
            }
        }
    }

    when {
        deleting -> MuseDialog(
            title = stringResource(R.string.ui107_group_delete_task),
            onDismissRequest = { if (!working) deleting = false },
            confirmText = stringResource(R.string.common_delete),
            confirmEnabled = !working,
            onConfirm = { mutate { generation -> groups.deleteBoundTask(chat, task.id, generation).also { if (it) onBack() } } },
            destructive = true,
            content = {
                Text(stringResource(R.string.ui107_group_delete_hint))
                if (failed) Text(stringResource(R.string.common_save_failed), color = MaterialTheme.colorScheme.error)
            },
        )
        run != null -> {
            val resultAvailable by produceState(false, run.id, chat.id) {
                try {
                    val message = groups.readMessageInGroup(chat.id, Ui107GroupScheduledTask.resultMessageId(run.id))
                    value = message != null && message.messageType == Ui107GroupScheduledTask.RESULT_MESSAGE_TYPE && message.senderId == binding?.assistantId
                } catch (error: Exception) {
                    if (error is CancellationException) throw error
                    Logger.w("GroupScheduledTask", "Could not find group result", error)
                }
            }
            val colors = MaterialTheme.colorScheme
            MuseSelectionSheet(
                title = stringResource(R.string.ui107_group_task_result),
                subtitle = "${groupTaskTime(run.executedAt)} · ${stringResource(groupRunStatus(run.status))}", // essential: 执行时间与状态
                onDismissRequest = { executionId = null },
                footerContent = if (resultAvailable) {
                    {
                        MuseCapsuleButton(
                            text = stringResource(R.string.ui107_group_view_result),
                            onClick = { onOpenResult(run.id) },
                            variant = IosCapsuleButtonVariant.Primary,
                            size = MuseButtonSize.Medium,
                            modifier = Modifier.fillMaxWidth().heightIn(min = MuseIconSizes.touchTarget),
                        )
                    }
                } else {
                    null
                },
            ) {
                MuseSurface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MuseShapes.semiLarge,
                    color = colors.surfaceContainerLow,
                    border = BorderStroke(MuseBorderWidth.hairline, colors.outlineVariant),
                ) {
                    SelectionContainer(Modifier.fillMaxWidth().padding(MusePaddings.cardInner)) {
                        Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                            if (run.replySummary.isNotBlank()) {
                                Text(run.replySummary, style = MaterialTheme.typography.bodyMedium, color = colors.onSurface)
                            }
                            if (run.scheduleErrorDetail.isNotBlank()) {
                                Text(run.scheduleErrorDetail, style = MaterialTheme.typography.bodySmall, color = colors.error)
                            }
                        }
                    }
                }
            }
        }
        else -> {
            val colors = MaterialTheme.colorScheme
            MuseSelectionSheet(
                title = task.name,
                subtitle = groupTaskStatus(task), // essential: 任务实时状态
                onDismissRequest = onBack,
                maxHeightFraction = 0.86f,
                footerContent = {
                    MuseCapsuleButton(
                        text = stringResource(if (task.enabled) R.string.ui107_group_pause_task else R.string.ui107_group_resume_task),
                        enabled = !working && (task.enabled || canResume),
                        loading = working,
                        variant = IosCapsuleButtonVariant.Primary,
                        size = MuseButtonSize.Medium,
                        modifier = Modifier.fillMaxWidth().heightIn(min = MuseIconSizes.touchTarget),
                        onClick = {
                            mutate { generation ->
                                val next = if (task.interval == "once") task.nextRunAt else
                                    ScheduledTaskRunner.computeNextRun(task.interval, task.cronExpr, System.currentTimeMillis())
                                groups.setBoundTaskEnabled(chat, task.id, !task.enabled, next, generation)
                            }
                        },
                    )
                },
            ) {
                Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(MuseSpacing.md)) {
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
                            Text(task.prompt, style = MaterialTheme.typography.bodyMedium, color = colors.onSurface)
                            MuseDivider(startIndent = 0.dp)
                            Text(
                                stringResource(R.string.ui107_group_task_assistant) + " · " +
                                    (assistant?.let { groupMemberLabel(it, members) }
                                        ?: stringResource(R.string.groupchat_member_unavailable)),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant,
                            )
                            Text(
                                stringResource(R.string.ui107_group_task_destination, chat.name),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant,
                            )
                            GroupTaskRepeat.entries.firstOrNull { it.interval == task.interval }?.let {
                                Text(
                                    stringResource(it.label),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.onSurfaceVariant,
                                )
                            }
                            if (task.nextRunAt > 0 && !ScheduledTaskRunner.isPlaceholderNextRun(task.nextRunAt)) {
                                Text(
                                    stringResource(R.string.schedule_next_run, groupTaskTime(task.nextRunAt)),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.onSurfaceVariant,
                                )
                            }
                        }
                    }
                    if (failed) {
                        Text(
                            stringResource(R.string.common_save_failed),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.error,
                        )
                    }
                    Ui106GroupHeading(stringResource(R.string.ui107_group_task_history))
                    when {
                        historyFailed -> MuseSurface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = MuseShapes.semiLarge,
                            color = colors.surfaceContainerLow,
                            border = BorderStroke(MuseBorderWidth.hairline, colors.outlineVariant),
                        ) {
                            MuseListItem(
                                headlineContent = { Text(stringResource(R.string.ui107_group_task_load_failed)) },
                                supportingContent = { Text(stringResource(R.string.common_retry)) }, // essential: 失败重试提示
                                onClick = { retry += 1 },
                            )
                        }
                        history == null -> Box(
                            modifier = Modifier.fillMaxWidth().padding(vertical = MuseSpacing.md),
                            contentAlignment = Alignment.Center,
                        ) {
                            io.zer0.muse.ui.common.state.MuseSpinner()
                        }
                        history?.isEmpty() == true -> Text(
                            stringResource(R.string.ui107_group_task_no_history),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                        )
                        else -> MuseSurface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = MuseShapes.semiLarge,
                            color = colors.surfaceContainerLow,
                            border = BorderStroke(MuseBorderWidth.hairline, colors.outlineVariant),
                        ) {
                            Column(Modifier.fillMaxWidth()) {
                                history.orEmpty().forEachIndexed { index, item ->
                                    key(item.id) {
                                        if (index > 0) MuseDivider(startIndent = MuseSpacing.md)
                                        MuseListItem(
                                            headlineContent = { Text(groupTaskTime(item.executedAt)) },
                                            supportingContent = { Text(stringResource(groupRunStatus(item.status))) }, // essential: 历史执行状态
                                            trailingContent = {
                                        Icon(
                                            MuseIcons.chevronRight,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(MuseIconSizes.iconSmall),
                                        )
                                    },
                                            onClick = { executionId = item.id },
                                        )
                                    }
                                }
                            }
                        }
                    }
                    MuseDivider(startIndent = 0.dp)
                    MuseCapsuleButton(
                        text = stringResource(R.string.ui107_group_delete_task),
                        enabled = !working,
                        destructive = true,
                        variant = IosCapsuleButtonVariant.Text,
                        size = MuseButtonSize.Medium,
                        modifier = Modifier.fillMaxWidth().heightIn(min = MuseIconSizes.touchTarget),
                        onClick = {
                            deleting = true
                            failed = false
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun groupTaskStatus(task: ScheduledTaskEntity): String = when {
    task.nextRunAt == SCHEDULED_TASK_IN_PROGRESS -> stringResource(R.string.schedule_status_running)
    task.enabled -> stringResource(R.string.ui107_group_task_enabled)
    task.interval == "once" && task.lastRunAt > 0 && task.nextRunAt <= 0 -> stringResource(R.string.ui107_group_task_finished)
    else -> stringResource(R.string.schedule_status_paused)
}

private fun groupRunStatus(status: String): Int = when (status) {
    "success" -> R.string.ui107_group_run_success
    "failed" -> R.string.ui107_group_run_failed
    "skipped", ScheduledTaskRunner.STATUS_MISSED -> R.string.ui107_group_run_skipped
    ScheduledTaskRunner.STATUS_STOPPED -> R.string.ui107_group_paused
    else -> R.string.ui107_group_run_unknown
}

private fun groupTaskTime(at: Long): String = MuseDateFormats.dateTimeShort().format(Date(at))
