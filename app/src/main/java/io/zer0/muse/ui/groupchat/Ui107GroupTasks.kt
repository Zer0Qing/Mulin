package io.zer0.muse.ui.groupchat

import android.app.DatePickerDialog
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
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
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.form.MuseTimePickerDialog
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.theme.MuseDateFormats
import io.zer0.muse.ui.theme.MusePaddings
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
        selectingSource -> MuseDialog(
            title = stringResource(R.string.ui107_group_bind_task),
            onDismissRequest = { selectingSource = false },
            dismissText = stringResource(R.string.action_back),
            content = {
                if (sources.isEmpty()) Text(stringResource(R.string.ui107_group_no_bindable))
                sources.forEach { task ->
                    key(task.id) {
                        MuseListItem(headlineContent = { Text(task.name) }, onClick = {
                            selectingSource = false
                            sourceId = task.id
                            draftId = task.id
                        })
                    }
                }
            },
        )
        selected != null -> key(selected.id) {
            GroupTaskDetails(chat, members, selected, groups, executionDao, onOpenResult, onBack = { selectedId = null })
        }
        else -> MuseDialog(
            title = stringResource(R.string.ui107_group_tasks),
            onDismissRequest = onDismiss,
            dismissText = stringResource(R.string.common_close),
            confirmText = stringResource(R.string.ui107_group_create_task),
            onConfirm = if (!chat.isArchived && members.isNotEmpty() && tasks != null && !loadFailed) {
                { sourceId = null; draftId = "group-task:${UUID.randomUUID()}" }
            } else null,
            content = {
                when {
                    loadFailed -> MuseListItem(
                        headlineContent = { Text(stringResource(R.string.ui107_group_task_load_failed)) },
                        supportingContent = { Text(stringResource(R.string.common_retry)) },
                        onClick = { retry += 1 },
                    )
                    tasks == null -> io.zer0.muse.ui.common.state.MuseSpinner()
                    bound.isEmpty() -> Text(stringResource(R.string.ui107_group_no_tasks))
                }
                if (draft != null && sourceId != null && tasks != null && source == null) {
                    MuseListItem(
                        headlineContent = { Text(stringResource(R.string.ui107_group_task_unavailable)) },
                        onClick = { draftId = null; sourceId = null },
                    )
                }
                if (!chat.isArchived && members.isNotEmpty() && tasks != null && !loadFailed) {
                    MuseListItem(
                        headlineContent = { Text(stringResource(R.string.ui107_group_bind_task)) },
                        onClick = { selectingSource = true },
                    )
                }
                bound.forEach { task ->
                    key(task.id) {
                        MuseListItem(
                            headlineContent = { Text(task.name) },
                            supportingContent = { Text(groupTaskStatus(task)) },
                            onClick = { selectedId = task.id },
                        )
                    }
                }
            },
        )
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
    val locale = LocalResources.current.configuration.locales[0]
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
        pickingMembers -> MuseDialog(
            title = stringResource(R.string.ui107_group_task_assistant),
            onDismissRequest = { pickingMembers = false },
            content = {
                members.forEach { member ->
                    key(member.id) {
                        MuseListItem(headlineContent = { Text(groupMemberLabel(member, members)) }, onClick = {
                            memberId = member.id
                            pickingMembers = false
                        })
                    }
                }
            },
        )
        pickingRepeat -> MuseDialog(
            title = stringResource(R.string.ui107_group_task_repeat),
            onDismissRequest = { pickingRepeat = false },
            content = {
                GroupTaskRepeat.entries.forEach { option ->
                    MuseListItem(headlineContent = { Text(stringResource(option.label)) }, onClick = {
                        repeatName = option.name
                        pickingRepeat = false
                    })
                }
            },
        )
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
                Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.itemGap)) {
                    Text(stringResource(R.string.ui107_group_task_confirmation, assistant.name, chat.name))
                    Text(stringResource(R.string.schedule_next_run, groupTaskTime(nextRun(System.currentTimeMillis()))))
                    Text(prompt.trim())
                    errorRes?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
                }
            },
        )
        else -> MuseDialog(
            title = stringResource(if (source == null) R.string.ui107_group_create_task else R.string.ui107_group_bind_task),
            onDismissRequest = onBack,
            confirmText = stringResource(R.string.ui107_group_review_task),
            confirmEnabled = label.isNotBlank() && prompt.isNotBlank() && assistant != null && !chat.isArchived,
            onConfirm = {
                val now = System.currentTimeMillis()
                if (nextRun(now) > now && !ScheduledTaskRunner.isPlaceholderNextRun(nextRun(now))) {
                    errorRes = null
                    confirming = true
                } else errorRes = R.string.ui107_group_task_future
            },
            content = {
                Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(MusePaddings.itemGap)) {
                    MuseTextField(label, { label = it.take(120) }, label = { Text(stringResource(R.string.schedule_task_name)) }, singleLine = true)
                    MuseTextField(prompt, { prompt = it.take(4000) }, label = { Text(stringResource(R.string.ui107_group_task_prompt)) }, minLines = 3)
                    MuseListItem(
                        headlineContent = { Text(stringResource(R.string.ui107_group_task_assistant)) },
                        supportingContent = assistant?.let { { Text(groupMemberLabel(it, members)) } },
                        onClick = { pickingMembers = true },
                    )
                    MuseListItem(
                        headlineContent = { Text(stringResource(R.string.ui107_group_task_repeat)) },
                        supportingContent = { Text(stringResource(repeat.label)) },
                        onClick = { pickingRepeat = true },
                    )
                    if (repeat != GroupTaskRepeat.DAILY) {
                        MuseListItem(
                            headlineContent = { Text(stringResource(R.string.ui107_group_task_date)) },
                            supportingContent = {
                                Text(
                                    if (repeat == GroupTaskRepeat.WEEKLY) localDate.dayOfWeek.getDisplayName(TextStyle.FULL, locale)
                                    else localDate.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale)),
                                )
                            },
                            onClick = {
                                DatePickerDialog(context, { _, year, month, dayOfMonth ->
                                    date = LocalDate.of(year, month + 1, dayOfMonth).toEpochDay()
                                }, localDate.year, localDate.monthValue - 1, localDate.dayOfMonth).show()
                            },
                        )
                    }
                    MuseListItem(
                        headlineContent = { Text(stringResource(R.string.schedule_time_once)) },
                        supportingContent = {
                            val example = localDate.atTime(time).atZone(zone).toInstant().toEpochMilli()
                            Text(android.text.format.DateFormat.getTimeFormat(context).format(Date(example)))
                        },
                        onClick = { showTime = true },
                    )
                    errorRes?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
                }
            },
        )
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
            MuseDialog(
                title = stringResource(R.string.ui107_group_task_result),
                onDismissRequest = { executionId = null },
                dismissText = stringResource(R.string.action_back),
                confirmText = stringResource(R.string.ui107_group_view_result),
                onConfirm = if (resultAvailable) { { onOpenResult(run.id) } } else null,
                content = {
                    Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.itemGap)) {
                        Text(groupTaskTime(run.executedAt))
                        Text(stringResource(groupRunStatus(run.status)))
                        if (run.replySummary.isNotBlank()) Text(run.replySummary)
                        if (run.scheduleErrorDetail.isNotBlank()) Text(run.scheduleErrorDetail)
                    }
                },
            )
        }
        else -> MuseDialog(
            title = task.name,
            onDismissRequest = onBack,
            dismissText = stringResource(R.string.action_back),
            confirmText = stringResource(if (task.enabled) R.string.ui107_group_pause_task else R.string.ui107_group_resume_task),
            confirmEnabled = !working && (task.enabled || canResume),
            onConfirm = {
                mutate { generation ->
                    val next = if (task.interval == "once") task.nextRunAt else
                        ScheduledTaskRunner.computeNextRun(task.interval, task.cronExpr, System.currentTimeMillis())
                    groups.setBoundTaskEnabled(chat, task.id, !task.enabled, next, generation)
                }
            },
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.itemGap)) {
                    Text(groupTaskStatus(task))
                    Text(task.prompt)
                    Text(stringResource(R.string.ui107_group_task_assistant) + " · " +
                        (assistant?.let { groupMemberLabel(it, members) } ?: stringResource(R.string.groupchat_member_unavailable)))
                    Text(stringResource(R.string.ui107_group_task_destination, chat.name))
                    GroupTaskRepeat.entries.firstOrNull { it.interval == task.interval }?.let { Text(stringResource(it.label)) }
                    if (task.nextRunAt > 0 && !ScheduledTaskRunner.isPlaceholderNextRun(task.nextRunAt)) {
                        Text(stringResource(R.string.schedule_next_run, groupTaskTime(task.nextRunAt)))
                    }
                    if (failed) Text(stringResource(R.string.common_save_failed), color = MaterialTheme.colorScheme.error)
                    Ui106GroupHeading(stringResource(R.string.ui107_group_task_history))
                    when {
                        historyFailed -> MuseListItem(
                            headlineContent = { Text(stringResource(R.string.ui107_group_task_load_failed)) },
                            supportingContent = { Text(stringResource(R.string.common_retry)) },
                            onClick = { retry += 1 },
                        )
                        history == null -> io.zer0.muse.ui.common.state.MuseSpinner()
                        history?.isEmpty() == true -> Text(stringResource(R.string.ui107_group_task_no_history))
                    }
                    history.orEmpty().forEach { item ->
                        key(item.id) {
                            MuseListItem(
                                headlineContent = { Text(groupTaskTime(item.executedAt)) },
                                supportingContent = { Text(stringResource(groupRunStatus(item.status))) },
                                onClick = { executionId = item.id },
                            )
                        }
                    }
                    MuseListItem(
                        headlineContent = { Text(stringResource(R.string.ui107_group_delete_task), color = MaterialTheme.colorScheme.error) },
                        onClick = if (!working) {
                            {
                                deleting = true
                                failed = false
                            }
                        } else null,
                    )
                }
            },
        )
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
