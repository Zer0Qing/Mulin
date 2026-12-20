@file:Suppress("FunctionNaming", "LongMethod", "LongParameterList")
@file:OptIn(ExperimentalLayoutApi::class)

package io.zer0.muse.ui.schedule

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.Resources
import android.os.Build
import android.icu.text.ListFormatter
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.material3.MuseDropdownAnchor
import io.zer0.material3.MuseDropdownMenu
import io.zer0.material3.MuseDropdownOption
import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.automation.core.AutomationExecutionState
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.schedule.AutomationConfig
import io.zer0.muse.data.schedule.AutomationConfig.toAction
import io.zer0.muse.data.schedule.AutomationConfig.toCondition
import io.zer0.muse.data.schedule.AutomationConfig.toIdsJson
import io.zer0.muse.data.schedule.AutomationConfig.toIdsList
import io.zer0.muse.data.schedule.AutomationConfig.toJson
import io.zer0.muse.data.schedule.SCHEDULE_COMPLETION_NOTICE
import io.zer0.muse.data.schedule.ScheduleRunSource
import io.zer0.muse.data.schedule.ScheduleRunStage
import io.zer0.muse.data.schedule.completionNoticeEnabled
import io.zer0.muse.data.schedule.hasScopedScheduleSource
import io.zer0.muse.data.schedule.scheduleErrorDetail
import io.zer0.muse.data.schedule.scheduleStage
import io.zer0.muse.data.schedule.SCHEDULED_TASK_CLAIM_TIMEOUT_MS
import io.zer0.muse.data.schedule.SCHEDULED_TASK_IN_PROGRESS
import io.zer0.muse.data.schedule.SCHEDULED_TOOL_DISPATCHED
import io.zer0.muse.data.schedule.ScheduleRetryBoundary
import io.zer0.muse.data.schedule.ScheduledTaskDao
import io.zer0.muse.data.schedule.ScheduledTaskEntity
import io.zer0.muse.data.schedule.ScheduledTaskExecutionDao
import io.zer0.muse.data.schedule.ScheduledTaskExecutionEntity
import io.zer0.muse.data.schedule.ScheduledTaskNoticeStatus
import io.zer0.muse.data.schedule.TaskIdName
import io.zer0.muse.data.schedule.executionPresentation
import io.zer0.muse.data.schedule.explicitScheduledAssistantId
import io.zer0.muse.data.schedule.isStalePausedClaim
import io.zer0.muse.data.schedule.parseScheduledToolParameters
import io.zer0.muse.data.schedule.pausedCopy
import io.zer0.muse.data.schedule.scheduledAssistantBinding
import io.zer0.muse.data.schedule.scheduledNoticeStatus
import io.zer0.muse.data.schedule.scheduledText
import io.zer0.muse.data.schedule.scheduleRetryBoundary
import io.zer0.muse.schedule.BackgroundWakeDiagnostics
import io.zer0.muse.schedule.CronExpression
import io.zer0.muse.schedule.DailyScheduleTimes
import io.zer0.muse.schedule.ScheduleInput
import io.zer0.muse.schedule.KeepAliveService
import io.zer0.muse.schedule.KeepAliveStatus
import io.zer0.muse.schedule.Ui107GroupScheduledTask
import io.zer0.muse.schedule.Ui107ScheduleCreation
import io.zer0.muse.schedule.Ui107ScheduleDraft
import io.zer0.muse.schedule.Ui107ScheduleRequest
import io.zer0.muse.schedule.deviceDisplayName
import io.zer0.muse.ui.navigation.LocalUi107Navigation
import io.zer0.muse.schedule.ScheduledTaskRunner
import io.zer0.muse.schedule.WakeDiagnostics
import io.zer0.muse.schedule.WakeState
import io.zer0.muse.schedule.WakeStopReason
import io.zer0.muse.schedule.WakeWorkEntry
import io.zer0.muse.schedule.WakeWorkKind
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.findActivity
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseAnchoredMenu
import io.zer0.muse.ui.common.form.MuseBottomSheet
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseDropdown
import io.zer0.muse.ui.common.form.MuseSwitch
import io.zer0.muse.ui.common.form.MuseSwitchIndicator
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.form.MuseTwoPageTabs
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.navigation.MuseTopBar
import io.zer0.muse.ui.common.settings.ConfirmDeleteDialog
import io.zer0.muse.ui.common.state.MuseErrorStateBox
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.common.surface.MuseDivider
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.theme.MuseAlpha
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseButtonSize
import io.zer0.muse.ui.theme.MuseDateFormats
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.largeCard
import io.zer0.muse.ui.theme.MuseStatusColors
import io.zer0.muse.ui.theme.statusColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import org.koin.compose.koinInject
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.time.LocalTime
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID
import io.zer0.muse.data.primaryLocale

/** Only describe patterns that can be rendered without losing any part of the rule. */
private fun describeCron(expr: String, res: Resources): String? {
    val parts = expr.trim().split(Regex("\\s+"))
    if (parts.size != 5) return null
    val (minute, hour, dom, month, dow) = parts
    val fixedMinute = minute.toIntOrNull()?.let { it in 0..59 } == true
    val fixedTime = fixedMinute && hour.toIntOrNull()?.let { it in 0..23 } == true

    fun weekdayName(day: String): String? = when (day) {
        "0", "7" -> res.getString(R.string.schedule_cron_sun)
        "1" -> res.getString(R.string.schedule_cron_mon)
        "2" -> res.getString(R.string.schedule_cron_tue)
        "3" -> res.getString(R.string.schedule_cron_wed)
        "4" -> res.getString(R.string.schedule_cron_thu)
        "5" -> res.getString(R.string.schedule_cron_fri)
        "6" -> res.getString(R.string.schedule_cron_sat)
        else -> null
    }
    fun fmtTime(h: String, m: String): String {
        val hh = h.padStart(2, '0')
        val mm = m.padStart(2, '0')
        return "$hh:$mm"
    }

    // 每天 H:M
    if (dom == "*" && month == "*" && dow == "*" && fixedTime) {
        return res.getString(R.string.schedule_cron_daily, fmtTime(hour, minute))
    }
    // 每小时 M 分
    if (hour == "*" && dom == "*" && month == "*" && dow == "*" && fixedMinute) {
        return res.getString(R.string.schedule_cron_hourly, minute)
    }
    // 每分钟
    if (minute == "*" && hour == "*" && dom == "*" && month == "*" && dow == "*") {
        return res.getString(R.string.schedule_cron_every_minute)
    }
    // 工作日 H:M(dow = 1-5)
    if (dom == "*" && month == "*" && dow == "1-5" && fixedTime) {
        return res.getString(R.string.schedule_cron_workday, fmtTime(hour, minute))
    }
    // 周末 H:M(dow = 0,6 或 6,0)
    if (dom == "*" && month == "*" && (dow == "0,6" || dow == "6,0") && fixedTime) {
        return res.getString(R.string.schedule_cron_weekend, fmtTime(hour, minute))
    }
    // 指定星期 H:M(dow 是单个数字或逗号列表)
    if (dom == "*" && month == "*" && dow != "*" && fixedTime) {
        val days = dow.split(",")
        val dayNames = days.mapNotNull { weekdayName(it) }
        if (dayNames.size == days.size) {
            val formattedDays = ListFormatter.getInstance(res.primaryLocale()).format(dayNames)
            return res.getString(R.string.schedule_cron_weekdays, formattedDays, fmtTime(hour, minute))
        }
    }
    // 每月指定日 H:M
    val fixedDay = dom.toIntOrNull()?.let { it in 1..31 } == true
    if (month == "*" && dow == "*" && fixedTime && fixedDay) {
        return res.getString(R.string.schedule_cron_monthly, dom, fmtTime(hour, minute))
    }
    return null
}

// M-SC2 修复: interval 原先直接显示英文值(once/hourly/daily/weekly/cron),
// 现统一映射为中文标签,避免用户看到原始枚举值
@Composable
private fun intervalToLabel(interval: String): String = when (interval) {
    "once" -> stringResource(R.string.schedule_interval_once)
    "hourly" -> stringResource(R.string.schedule_interval_hourly)
    "daily" -> stringResource(R.string.schedule_interval_daily)
    "weekly" -> stringResource(R.string.schedule_interval_weekly)
    "cron" -> stringResource(R.string.schedule_interval_cron)
    else -> interval
}

/**
 * U-13: CALL_TOOL 动作的常见工具速填模板(帮用户在高级页避免手写内部 toolId/JSON)。
 * 仅收录稳定、公开的公共工具(对应 ToolRegistry.BUILT_IN_TOOL_IDS),不含高风险工具。
 */
private data class ToolTemplate(
    val id: String,
    @androidx.annotation.StringRes val labelRes: Int,
    val paramsJson: String,
)

private val TOOL_TEMPLATES = listOf(
    ToolTemplate("get_current_time", R.string.audit_schedule_template_time, "{\"timezone\":\"Asia/Shanghai\"}"),
    ToolTemplate("calculator", R.string.audit_schedule_template_calculate, "{\"expression\":\"1+2*3\"}"),
    ToolTemplate("browser_navigate", R.string.audit_schedule_template_webpage, "{\"url\":\"https://example.com\"}"),
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScheduledTasksScreen(
    onBack: () -> Unit,
    initialTaskId: String? = null,
    initialExecutionId: String? = null,
    dao: ScheduledTaskDao = koinInject(),
    executionDao: ScheduledTaskExecutionDao = koinInject(),
    assistantRepository: AssistantRepository = koinInject(),
    runner: ScheduledTaskRunner = koinInject(),
    onOpenModels: (() -> Unit)? = null,
    onOpenReminderHistory: (() -> Unit)? = null,
) {
    val scope = rememberCoroutineScope()
    val localizedResources = LocalResources.current
    val listState = rememberLazyListState()
    val calendarListState = rememberLazyListState()
    var calendarVisible by rememberSaveable { mutableStateOf(false) }
    val now by produceState(System.currentTimeMillis()) {
        while (true) {
            value = System.currentTimeMillis()
            delay(60_000L)
        }
    }
    val today = java.time.Instant.ofEpochMilli(now).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
    var calendarDay by rememberSaveable { mutableStateOf<Long?>(null) }
    var runningTaskIds by remember { mutableStateOf(emptySet<String>()) }
    var updatingTaskIds by remember { mutableStateOf(emptySet<String>()) }
    var unconfirmedRuns by remember { mutableStateOf(emptyMap<String, ScheduleExtraRunRequest>()) }
    var rescheduling by remember { mutableStateOf(false) }
    // v1.48: h13 initialValue 用 null,首次进入显示加载态而非闪空状态
    // ST-01: DAO Flow 加错误捕获 + 重试。loadError 独立于 produceState,
    // producer 仅在 retryKey 变化时重启,避免在 producer 内写 loadError 触发重组死循环。
    var tasksRetryKey by remember { mutableStateOf(0) }
    var tasksLoadError by remember { mutableStateOf<String?>(null) }
    val tasks by produceState<List<ScheduledTaskEntity>?>(null, tasksRetryKey) {
        value = null
        try {
            dao.observeAll().collect { rows ->
                value = rows.filter { it.actionType != Ui107GroupScheduledTask.ACTION_TYPE || it.id == initialTaskId }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            value = null
            io.zer0.common.Logger.w("ScheduledTasks", "定时任务列表读取中断", e)
            tasksLoadError = localizedResources.getString(R.string.common_load_failed)
        }
    }
    // 助手列表(用于新建/编辑任务时选择执行助手)
    val assistants by assistantRepository.observeAll.collectAsStateWithLifecycle(initialValue = emptyList())
    var showCreate by rememberSaveable { mutableStateOf(false) }
    var showCreateForm by rememberSaveable { mutableStateOf(false) }
    var requestText by rememberSaveable { mutableStateOf("") }
    var requestParsedAt by rememberSaveable { mutableStateOf<Long?>(null) }
    var draftTimeZone by rememberSaveable { mutableStateOf("") }
    val naturalDraft = remember(requestText, requestParsedAt, draftTimeZone) {
        requestParsedAt?.let {
            Ui107ScheduleRequest.parse(requestText, java.time.Instant.ofEpochMilli(it), java.time.ZoneId.of(draftTimeZone))
        }
    }
    var taskToEdit by remember { mutableStateOf<ScheduledTaskEntity?>(null) }
    var taskCopy by remember { mutableStateOf<ScheduledTaskEntity?>(null) }
    var extraRunTarget by remember { mutableStateOf<ScheduleExtraRunTarget?>(null) }
    var wakeTaskId by rememberSaveable { mutableStateOf<String?>(null) }
    var showWakeDiagnostics by rememberSaveable { mutableStateOf(false) }
    var selectedTaskId by rememberSaveable(initialTaskId) { mutableStateOf(initialTaskId) }
    var detailsTaskId by rememberSaveable(initialTaskId, initialExecutionId) { mutableStateOf(initialTaskId) }
    var detailsExecutionId by rememberSaveable(initialTaskId, initialExecutionId) { mutableStateOf(initialExecutionId) }

    val selectedTask = tasks?.firstOrNull { it.id == selectedTaskId }
    val back = {
        if (selectedTaskId != null && initialTaskId == null) selectedTaskId = null else onBack()
    }
    BackHandler(enabled = selectedTaskId != null && initialTaskId == null, onBack = back)

    io.zer0.muse.ui.common.surface.MusePageScaffold(
        topBar = {
            MuseTopBar(
                title = stringResource(
                    if (selectedTaskId == null) R.string.schedule_title else R.string.ui106_schedule_task_details,
                ),
                onBack = back,
                actions = {
                    if (selectedTaskId == null && onOpenReminderHistory != null) {
                        MuseTactileButton(
                            icon = MuseIcons.bell,
                            onClick = onOpenReminderHistory,
                            contentDescription = stringResource(R.string.reminder_history_title),
                        )
                    }
                    MuseTactileButton(
                        icon = MuseIcons.gauge,
                        onClick = {
                            wakeTaskId = selectedTask?.id
                            showWakeDiagnostics = true
                        },
                        contentDescription = stringResource(R.string.wake_diagnostics_open),
                    )
                    if (selectedTaskId == null && (tasks?.isNotEmpty() == true || calendarVisible)) {
                        MuseTactileButton(
                            icon = MuseIcons.plus,
                            onClick = { showCreate = true },
                            contentDescription = stringResource(R.string.schedule_new_task),
                            enabled = tasks != null,
                        )
                    }
                },
            )
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { innerPadding ->
        val tasksList = tasks
        // ST-01: 加载失败错误态 + 重试(仅在无数据时显示,避免与已有列表重叠)
        if (tasksLoadError != null && tasksList == null) {
            Box(
                modifier = Modifier.fillMaxSize().padding(innerPadding),
                contentAlignment = Alignment.Center,
            ) {
                MuseErrorStateBox(
                    message = tasksLoadError.orEmpty(),
                    onRetry = {
                        tasksLoadError = null
                        tasksRetryKey++
                    },
                )
            }
        } else if (tasksList == null) {
            // v1.48: h13 首次加载显示居中加载指示器
            Column(
                Modifier.fillMaxSize().padding(innerPadding),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                MuseSpinner()
            }
        } else if (selectedTaskId == null) {
            val assistantNames = remember(assistants) { assistants.associateBy { it.id } }
            val assistantName: @Composable (ScheduledTaskEntity) -> String = { task ->
                ui106ScheduleAssistant(task, assistantNames)
            }
            val openTask: (ScheduledTaskEntity) -> Unit = { selectedTaskId = it.id }
            Column(Modifier.fillMaxSize().padding(innerPadding)) {
                MuseTwoPageTabs(
                    first = stringResource(R.string.ui106_schedule_list),
                    second = stringResource(R.string.ui106_schedule_calendar),
                    selectedIndex = if (calendarVisible) 1 else 0,
                    onSelect = { calendarVisible = it == 1 },
                    modifier = Modifier.padding(horizontal = MusePaddings.screen),
                )
                if (calendarVisible) {
                    Ui106ScheduleCalendar(
                        tasks = tasksList,
                        date = calendarDay?.let(LocalDate::ofEpochDay) ?: today,
                        today = today,
                        listState = calendarListState,
                        assistantName = assistantName,
                        onDateChange = { calendarDay = if (it == today) null else it.toEpochDay() },
                        onMonthStep = { step ->
                            val currentDate = calendarDay?.let(LocalDate::ofEpochDay) ?: today
                            calendarDay = currentDate.plusMonths(step).takeUnless { it == today }?.toEpochDay()
                        },
                        onOpen = openTask,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Ui106ScheduleAgenda(
                        tasks = tasksList,
                        runningTaskIds = runningTaskIds,
                        now = now,
                        listState = listState,
                        assistantName = assistantName,
                        rule = { ui106ScheduleRule(it) },
                        onOpen = openTask,
                        onCreate = { showCreate = true },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        } else if (selectedTask == null) {
            Box(Modifier.fillMaxSize().padding(innerPadding), contentAlignment = Alignment.Center) {
                Text(
                    stringResource(R.string.ui106_schedule_task_missing),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(MusePaddings.screen),
                )
            }
        } else {
            val task = selectedTask
            val assistantNames = remember(assistants) { assistants.associateBy { it.id } }
            key(task.id) {
                TaskCard(
                    task = task,
                    assistantName = ui106ScheduleAssistant(task, assistantNames),
                    executionDao = executionDao,
                    running = task.id in runningTaskIds,
                    updating = task.id in updatingTaskIds,
                    modifier = Modifier.fillMaxSize().padding(innerPadding),
                    onOpenExecution = { execution ->
                        detailsTaskId = task.id
                        detailsExecutionId = execution.id
                    },
                    onWakeCheck = {
                        wakeTaskId = task.id
                        showWakeDiagnostics = true
                    },
                    onToggle = toggle@{ enabled ->
                        if (task.id in updatingTaskIds || (enabled && task.id in runningTaskIds)) return@toggle
                        val now = System.currentTimeMillis()
                        if (enabled && task.interval == "once" &&
                            (task.nextRunAt <= now || ScheduledTaskRunner.isPlaceholderNextRun(task.nextRunAt))
                        ) {
                            if (task.hasScopedScheduleSource) {
                                MuseToast.show(localizedResources.getString(R.string.ui107_schedule_scope_expired))
                                return@toggle
                            }
                            rescheduling = true
                            taskToEdit = task
                            return@toggle
                        }
                        val nextRun = if (enabled && (task.nextRunAt <= now || ScheduledTaskRunner.isPlaceholderNextRun(task.nextRunAt))) {
                            ScheduledTaskRunner.computeNextRun(task.interval, task.cronExpr, now)
                        } else {
                            task.nextRunAt
                        }
                        if (enabled && (!ScheduleInput.valid(task.interval, task.cronExpr) || nextRun <= 0 || nextRun == CronExpression.NO_MATCH)) {
                            MuseToast.show(localizedResources.getString(R.string.schedule_enable_requires_time))
                            return@toggle
                        }
                        updatingTaskIds = updatingTaskIds + task.id
                        scope.launch {
                            try {
                                resultOf {
                                    if (enabled) {
                                        dao.saveConfiguration(task.copy(enabled = true, nextRunAt = nextRun, updatedAt = now), task)
                                    } else {
                                        dao.setEnabled(task.id, false, now) > 0
                                    }
                                }.onSuccess { saved ->
                                    if (!saved) MuseToast.show(localizedResources.getString(R.string.schedule_task_changed))
                                }.onError { _, error ->
                                    Logger.w("ScheduledTasks", "Could not change task schedule", error)
                                    MuseToast.show(localizedResources.getString(R.string.schedule_save_failed))
                                }
                            } finally {
                                updatingTaskIds = updatingTaskIds - task.id
                            }
                        }
                    },
                    onRun = run@{
                        if (task.id in runningTaskIds || task.id in updatingTaskIds) return@run
                        extraRunTarget = ScheduleExtraRunTarget(task)
                    },
                    onEdit = {
                        rescheduling = false
                        taskToEdit = task
                    },
                    onDuplicate = {
                        taskCopy = task.pausedCopy(
                            id = "task-" + UUID.randomUUID(),
                            name = localizedResources.getString(R.string.schedule_copy_name, task.name),
                            now = System.currentTimeMillis(),
                        )
                    },
                    onDelete = delete@{
                        if (task.id in runningTaskIds || task.id in updatingTaskIds) return@delete
                        updatingTaskIds = updatingTaskIds + task.id
                        scope.launch {
                            try {
                                resultOf { dao.deleteWithHistory(task.id) }.onSuccess { deleted ->
                                    if (deleted && selectedTaskId == task.id && initialTaskId == null) selectedTaskId = null
                                    MuseToast.show(
                                        localizedResources.getString(
                                            if (deleted) R.string.schedule_deleted else R.string.schedule_task_changed,
                                        ),
                                    )
                                }.onError { _, error ->
                                    Logger.w("ScheduledTasks", "Could not delete task", error)
                                    MuseToast.show(localizedResources.getString(R.string.schedule_delete_failed))
                                }
                            } finally {
                                updatingTaskIds = updatingTaskIds - task.id
                            }
                        }
                    },
                )
            }
        }
    }

    if (showCreate && !showCreateForm) {
        Ui107ScheduleRequestDialog(
            text = requestText,
            onTextChange = { requestText = it },
            onParse = parse@{
                val at = java.time.Instant.now()
                val zone = java.time.ZoneId.systemDefault()
                if (Ui107ScheduleRequest.parse(requestText, at, zone) == null) return@parse false
                requestParsedAt = at.toEpochMilli()
                draftTimeZone = zone.id
                showCreateForm = true
                true
            },
            onManual = {
                requestParsedAt = null
                draftTimeZone = ""
                showCreateForm = true
            },
            onDismiss = {
                showCreate = false
                requestText = ""
                requestParsedAt = null
                draftTimeZone = ""
            },
        )
    } else if (showCreate && showCreateForm) {
        TaskDialog(
            existingTask = null,
            assistants = assistants,
            naturalDraft = naturalDraft,
            onDismiss = { showCreateForm = false },
            onSave = { task -> Ui107ScheduleCreation.save(dao, task) },
            onSaved = { taskId ->
                selectedTaskId = taskId
                showCreateForm = false
                showCreate = false
                requestText = ""
                requestParsedAt = null
                draftTimeZone = ""
            },
        )
    }
    // 编辑任务弹窗(传入现有 task 时预填字段)
    (taskToEdit ?: taskCopy)?.let { editing ->
        val copying = taskCopy?.id == editing.id
        TaskDialog(
            existingTask = editing,
            copying = copying,
            rescheduling = rescheduling,
            assistants = assistants,
            onDismiss = {
                taskToEdit = null
                taskCopy = null
                rescheduling = false
            },
            onSave = { task -> dao.saveConfiguration(task, expected = editing.takeUnless { copying }) },
            onSaved = {
                if (copying) MuseToast.show(localizedResources.getString(R.string.schedule_copy_paused))
                taskToEdit = null
                taskCopy = null
                rescheduling = false
            },
        )
    }
    if (showWakeDiagnostics) {
        BackgroundWakeSheet(
            taskId = wakeTaskId,
            task = tasks?.firstOrNull { it.id == wakeTaskId },
            onDismiss = { showWakeDiagnostics = false },
        )
    }
    extraRunTarget?.let { target ->
        val task = target.task
        ScheduleExtraRunDialog(
            task = task,
            retryOf = target.retryOf,
            dao = dao,
            executionDao = executionDao,
            unconfirmedRequest = unconfirmedRuns[task.id]?.takeIf { it.taskCreatedAt == task.createdAt },
            onDismiss = { extraRunTarget = null },
            onRun = run@{
                if (extraRunTarget != target || task.id in runningTaskIds || task.id in updatingTaskIds) return@run
                extraRunTarget = null
                runningTaskIds = runningTaskIds + task.id
                unconfirmedRuns = unconfirmedRuns - task.id
                val request = ScheduleExtraRunRequest(task.createdAt, task.lastRunAt, System.currentTimeMillis(), receiptId = null)
                val run = runner.runNow(task, retryOf = target.retryOf)
                scope.launch {
                    try {
                        val execution = run.await()
                        when {
                            execution == null -> {
                                unconfirmedRuns = unconfirmedRuns + (task.id to request)
                                MuseToast.show(localizedResources.getString(R.string.ux89_schedule_run_unconfirmed))
                            }
                            execution.executionPresentation().state == AutomationExecutionState.RESULT_UNKNOWN -> {
                                unconfirmedRuns = unconfirmedRuns + (task.id to request.copy(receiptId = execution.id))
                                if (extraRunTarget == null && detailsExecutionId == null && taskToEdit == null &&
                                    taskCopy == null && !showCreate && !showWakeDiagnostics
                                ) {
                                    detailsTaskId = task.id
                                    detailsExecutionId = execution.id
                                } else {
                                    MuseToast.show(localizedResources.getString(R.string.schedule_result_unconfirmed))
                                }
                            }
                            else -> {
                                if (target.retryOf != null && selectedTaskId == task.id && detailsExecutionId == null && extraRunTarget == null) {
                                    detailsTaskId = task.id
                                    detailsExecutionId = execution.id
                                } else {
                                    MuseToast.show(extraRunReceiptMessage(localizedResources, execution))
                                }
                            }
                        }
                    } finally {
                        runningTaskIds = runningTaskIds - task.id
                    }
                }
            },
        )
    }
    val taskId = detailsTaskId
    val executionId = detailsExecutionId
    if (taskId != null && executionId != null) {
        key(taskId, executionId) {
            ExecutionDetailsDialog(
                taskId = taskId,
                executionId = executionId,
                task = tasks?.firstOrNull { it.id == taskId },
                executionDao = executionDao,
                onDismiss = { detailsExecutionId = null },
                onOpenModels = onOpenModels,
                onOpenRetryReceipt = { detailsExecutionId = it },
                onRetry = tasks?.firstOrNull {
                    it.id == taskId && it.id !in runningTaskIds && it.id !in updatingTaskIds &&
                        it.nextRunAt != SCHEDULED_TASK_IN_PROGRESS && it.actionType != Ui107GroupScheduledTask.ACTION_TYPE
                }?.let { task ->
                    {
                        selectedTaskId = task.id
                        detailsExecutionId = null
                        extraRunTarget = ScheduleExtraRunTarget(task, executionId)
                    }
                },
            )
        }
    }
}

private fun extraRunReceiptMessage(resources: Resources, execution: ScheduledTaskExecutionEntity): String =
    when (execution.executionPresentation().state) {
        AutomationExecutionState.FAILED -> resources.getString(
            R.string.schedule_run_failed_detail,
            execution.scheduleErrorDetail.ifBlank { execution.replySummary }.take(60),
        )
        AutomationExecutionState.NOT_DISPATCHED, AutomationExecutionState.CANCELLED -> execution.replySummary.ifBlank {
            resources.getString(R.string.schedule_occurrence_stopped)
        }
        AutomationExecutionState.SKIPPED -> execution.replySummary.ifBlank {
            resources.getString(R.string.schedule_condition_not_met)
        }
        AutomationExecutionState.COMPLETED -> resources.getString(R.string.ux89_schedule_run_completed)
        AutomationExecutionState.RESULT_UNKNOWN, AutomationExecutionState.RUNNING, AutomationExecutionState.NEEDS_REVIEW ->
            resources.getString(R.string.schedule_execution_unknown)
    }

private data class ScheduleExtraRunTarget(val task: ScheduledTaskEntity, val retryOf: String? = null)

@Composable
private fun ScheduleExtraRunDialog(
    task: ScheduledTaskEntity,
    retryOf: String?,
    dao: ScheduledTaskDao,
    executionDao: ScheduledTaskExecutionDao,
    unconfirmedRequest: ScheduleExtraRunRequest?,
    onDismiss: () -> Unit,
    onRun: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var check by remember(task) { mutableStateOf<ScheduleExtraRunCheck>(ScheduleExtraRunCheck.Checking) }
    var review by remember(task, unconfirmedRequest) { mutableStateOf(ScheduleExtraRunReview()) }
    suspend fun readCheck(): ScheduleExtraRunCheck = try {
        val recent = executionDao.queryByTaskId(task.id, limit = 100)
        val trackedReceipt = unconfirmedRequest?.receiptId?.let { executionDao.getExecution(task.id, it) }
        val receipts = recent.filterNot { it.id == unconfirmedRequest?.receiptId } + listOfNotNull(trackedReceipt)
        val current = dao.getById(task.id)
        val original = retryOf?.let { executionDao.getExecution(task.id, it) }
        val retried = retryOf?.let { executionDao.getExecution(task.id, ScheduleRunSource.retryId(task.id, it)) }
        val retryBoundary = retryOf?.let {
            original?.let { scheduleRetryBoundary(current, it, retried) } ?: ScheduleRetryBoundary.NotFailed
        }
        if (retryBoundary != null && retryBoundary !is ScheduleRetryBoundary.Allowed) {
            ScheduleExtraRunCheck.RetryBlocked(retryBoundary)
        } else {
            checkScheduleExtraRun(task, current, receipts, review, System.currentTimeMillis(), unconfirmedRequest)
        }
    } catch (error: kotlinx.coroutines.CancellationException) {
        throw error
    } catch (error: Exception) {
        Logger.w("ScheduledTasks", "Could not check extra run", error)
        ScheduleExtraRunCheck.ReadFailed
    }

    LaunchedEffect(task, dao, executionDao, unconfirmedRequest) { check = readCheck() }
    val displayed = check
    val action: (() -> Unit)? = when (displayed) {
        is ScheduleExtraRunCheck.Ready -> {
            {
                if (check == displayed) {
                    check = ScheduleExtraRunCheck.Checking
                    scope.launch {
                        val latest = readCheck()
                        if (latest == displayed) onRun() else check = latest
                    }
                }
            }
        }
        is ScheduleExtraRunCheck.Review, ScheduleExtraRunCheck.ReviewMissingReceipt -> {
            {
                if (check == displayed) {
                    review = if (displayed is ScheduleExtraRunCheck.Review) {
                        review.copy(reviewedIds = review.reviewedIds + displayed.execution.id)
                    } else {
                        review.copy(reviewedMissingReceipt = true)
                    }
                    check = ScheduleExtraRunCheck.Checking
                    scope.launch { check = readCheck() }
                }
            }
        }
        ScheduleExtraRunCheck.Checking, ScheduleExtraRunCheck.ReadFailed, ScheduleExtraRunCheck.Changed,
        ScheduleExtraRunCheck.Claimed, ScheduleExtraRunCheck.InvalidAction, is ScheduleExtraRunCheck.Due,
        is ScheduleExtraRunCheck.RetryBlocked,
        -> null
    }
    MuseDialog(
        title = stringResource(if (retryOf == null) R.string.schedule_run_now else R.string.ui107_schedule_retry),
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                Text(task.name, style = MaterialTheme.typography.titleSmall)
                when (displayed) {
                    ScheduleExtraRunCheck.Checking -> MuseSpinner()
                    ScheduleExtraRunCheck.ReadFailed -> Text(stringResource(R.string.ux89_schedule_check_failed))
                    ScheduleExtraRunCheck.Changed -> Text(stringResource(R.string.schedule_task_changed))
                    ScheduleExtraRunCheck.Claimed -> Text(stringResource(R.string.ux89_schedule_run_claimed))
                    ScheduleExtraRunCheck.InvalidAction -> Text(stringResource(R.string.ux89_schedule_action_invalid))
                    is ScheduleExtraRunCheck.Due -> Text(
                        stringResource(
                            if (retryOf != null && task.enabled && task.retryCount > 0) {
                                R.string.ui107_schedule_auto_retry_pending
                            } else {
                                R.string.ux89_schedule_run_due
                            },
                            extraRunTime(displayed.at),
                        ),
                    )
                    is ScheduleExtraRunCheck.Review -> {
                        Text(stringResource(R.string.ux89_schedule_review_result))
                        ExecutionRow(
                            displayed.execution,
                            receiptMotion = rememberScheduleReceiptMotion(listOf(displayed.execution)),
                            initiallyExpanded = true,
                        )
                    }
                    ScheduleExtraRunCheck.ReviewMissingReceipt -> Text(stringResource(R.string.ux89_schedule_run_unconfirmed))
                    is ScheduleExtraRunCheck.RetryBlocked -> Text(
                        scheduleRetryBoundaryText(displayed.boundary),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    is ScheduleExtraRunCheck.Ready -> {
                        if (retryOf != null) Text(stringResource(R.string.ui107_schedule_retry_effect))
                        Text(
                            stringResource(R.string.audit08_schedule_dry_run_notice),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            when (displayed.plan) {
                                ScheduleExtraRunPlan.Paused -> stringResource(R.string.ux89_schedule_stays_paused)
                                is ScheduleExtraRunPlan.Planned -> stringResource(
                                    R.string.ux89_schedule_next_kept,
                                    extraRunTime(displayed.plan.at),
                                )
                                ScheduleExtraRunPlan.NoNext, ScheduleExtraRunPlan.Running -> extraRunPlanText(displayed.plan)
                            },
                        )
                        Text(
                            when (val effect = displayed.effect) {
                                ScheduleExtraRunEffect.RequestModel -> stringResource(R.string.ux89_schedule_effect_model)
                                ScheduleExtraRunEffect.CreateNote -> stringResource(R.string.ux89_schedule_effect_note)
                                ScheduleExtraRunEffect.SendNotice -> stringResource(R.string.ux89_schedule_effect_notice)
                                ScheduleExtraRunEffect.QueueRoutine -> stringResource(R.string.ux89_schedule_effect_routine)
                                is ScheduleExtraRunEffect.CallTool -> stringResource(R.string.ux89_schedule_effect_tool, effect.id)
                            },
                        )
                        if (displayed.hasFollowUpTasks) Text(stringResource(R.string.ux89_schedule_effect_follow_up))
                        when (val danger = displayed.effect) {
                            ScheduleExtraRunEffect.SendNotice -> Text(
                                stringResource(R.string.audit08_schedule_reminder_no_model),
                                style = MaterialTheme.typography.bodySmall,
                            )
                            is ScheduleExtraRunEffect.CallTool -> Text(
                                stringResource(R.string.audit08_schedule_dry_run_tool_danger, danger.id),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                            ScheduleExtraRunEffect.QueueRoutine -> Text(
                                stringResource(R.string.audit08_schedule_dry_run_routine_danger),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                            else -> Unit
                        }
                    }
                }
            }
        },
        confirmText = stringResource(
            when (displayed) {
                is ScheduleExtraRunCheck.Review, ScheduleExtraRunCheck.ReviewMissingReceipt -> R.string.ux89_schedule_result_checked
                is ScheduleExtraRunCheck.RetryBlocked -> R.string.common_got_it
                else -> if (retryOf == null) R.string.schedule_run_now else R.string.ui107_schedule_confirm_retry
            },
        ),
        onConfirm = action,
        dismissText = stringResource(if (action == null) R.string.common_close else R.string.common_cancel),
        onDismiss = onDismiss,
        onDismissRequest = onDismiss,
    )
}

private fun extraRunTime(at: Long): String = MuseDateFormats.format(MuseDateFormats.DATE_TIME_FULL_TZ, at)

@Composable
private fun scheduleRetryBoundaryText(boundary: ScheduleRetryBoundary): String = when (boundary) {
    ScheduleRetryBoundary.Allowed -> stringResource(R.string.audit08_schedule_retry_scope_safe)
    ScheduleRetryBoundary.NotFailed -> stringResource(R.string.audit08_schedule_retry_not_failed)
    ScheduleRetryBoundary.MissedWindow -> stringResource(R.string.audit08_schedule_retry_missed)
    ScheduleRetryBoundary.PermissionExpired -> stringResource(R.string.audit08_schedule_retry_permission)
    is ScheduleRetryBoundary.BackoffPending -> stringResource(R.string.audit08_schedule_retry_backoff, extraRunTime(boundary.nextRunAt))
    ScheduleRetryBoundary.SaveStageCannotRetry -> stringResource(R.string.audit08_schedule_retry_save)
    is ScheduleRetryBoundary.AlreadyRetried -> stringResource(R.string.audit08_schedule_retry_already)
    ScheduleRetryBoundary.TaskBusy -> stringResource(R.string.audit08_schedule_retry_busy)
    ScheduleRetryBoundary.TaskUnavailable -> stringResource(R.string.audit08_schedule_retry_unavailable)
}

@Composable
private fun extraRunPlanText(plan: ScheduleExtraRunPlan): String = when (plan) {
    ScheduleExtraRunPlan.Paused -> stringResource(R.string.schedule_status_paused)
    ScheduleExtraRunPlan.NoNext -> stringResource(R.string.schedule_no_next_run)
    ScheduleExtraRunPlan.Running -> stringResource(R.string.schedule_status_running)
    is ScheduleExtraRunPlan.Planned -> stringResource(R.string.schedule_next_run, extraRunTime(plan.at))
}

@Composable
private fun ui106ScheduleAssistant(task: ScheduledTaskEntity, assistants: Map<String, AssistantEntity>): String {
    val id = scheduledAssistantBinding(task.assistantId)
        ?: return stringResource(R.string.schedule_default_assistant)
    val assistant = assistants[id] ?: return stringResource(R.string.schedule_bound_assistant_missing)
    return if (assistant.enabled) assistant.name else stringResource(R.string.schedule_bound_assistant_disabled)
}

@Composable
private fun ui106ScheduleRule(task: ScheduledTaskEntity): String {
    val resources = LocalResources.current
    return remember(task.cronExpr, resources) { describeCron(task.cronExpr, resources) } ?: intervalToLabel(task.interval)
}

@Composable
private fun TaskCard(
    task: ScheduledTaskEntity,
    assistantName: String,
    executionDao: ScheduledTaskExecutionDao,
    running: Boolean,
    updating: Boolean,
    modifier: Modifier,
    onOpenExecution: (ScheduledTaskExecutionEntity) -> Unit,
    onWakeCheck: () -> Unit,
    onToggle: (Boolean) -> Unit,
    onRun: () -> Unit,
    onEdit: () -> Unit,
    onDuplicate: () -> Unit,
    onDelete: () -> Unit,
) {
    var showDeleteConfirm by rememberSaveable { mutableStateOf(false) }
    var showAllHistory by rememberSaveable { mutableStateOf(false) }
    var historyGroupExpanded by rememberSaveable { mutableStateOf(false) }
    var showActions by remember { mutableStateOf(false) }
    var historyRetry by remember { mutableStateOf(0) }
    var historyError by remember { mutableStateOf(false) }
    val claimed = task.nextRunAt == SCHEDULED_TASK_IN_PROGRESS
    val legacyClaim = claimed && !task.enabled
    val limit = if (showAllHistory) 100 else 20
    val executions by produceState<List<ScheduledTaskExecutionEntity>?>(null, executionDao, task.id, limit, historyRetry) {
        historyError = false
        resultOf {
            executionDao.observeByTaskId(task.id, limit).collect { value = it }
        }.onError { _, error ->
            Logger.w("ScheduledTasks", "Could not read task history", error)
            historyError = true
        }
    }
    val receiptMotion = rememberScheduleReceiptMotion(executions)
    val finalizedClaim = legacyClaim && executions.orEmpty().any {
        it.executedAt >= task.lastRunAt &&
            it.status in setOf("success", "failed", "skipped", ScheduledTaskRunner.STATUS_UNKNOWN, ScheduledTaskRunner.STATUS_STOPPED)
    }
    val staleClaim by produceState(false, legacyClaim, task.updatedAt, finalizedClaim) {
        value = task.isStalePausedClaim(System.currentTimeMillis())
        if (legacyClaim && !finalizedClaim && !value) {
            delay((task.updatedAt - System.currentTimeMillis() + SCHEDULED_TASK_CLAIM_TIMEOUT_MS).coerceAtLeast(0L))
            value = true
        }
    }
    val executing = running || (claimed && !finalizedClaim && !staleClaim)
    val canChange = !executing && !updating
    val groupTask = task.actionType == Ui107GroupScheduledTask.ACTION_TYPE
    val plan = when {
        executing -> stringResource(R.string.schedule_status_running)
        staleClaim && !finalizedClaim -> stringResource(R.string.schedule_run_not_recorded)
        else -> extraRunPlanText(task.extraRunPlan())
    }

    LazyColumn(
        modifier = modifier.testTag("ui106_schedule_task_details"),
        contentPadding = PaddingValues(horizontal = MusePaddings.screen, vertical = MuseSpacing.lg),
    ) {
        item("overview") {
            Surface(
                shape = MuseShapes.largeCard,
                color = MaterialTheme.colorScheme.surface,
                border = androidx.compose.foundation.BorderStroke(MuseBorderWidth.hairline, MaterialTheme.colorScheme.outlineVariant),
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(MuseSpacing.lg),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                ) {
                    Text(plan, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(task.name, style = MaterialTheme.typography.headlineMedium, modifier = Modifier.semantics { heading() })
                    Text(assistantName, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (task.lastRunAt > 0 && !ScheduledTaskRunner.isPlaceholderNextRun(task.nextRunAt)) {
                        Text(
                            stringResource(R.string.schedule_last_attempt, ui106ScheduleDateTime(task.lastRunAt)),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (task.enabled && task.retryCount > 0 && task.nextRunAt > 0 &&
                        !ScheduledTaskRunner.isPlaceholderNextRun(task.nextRunAt)
                    ) {
                        Text(
                            stringResource(R.string.ui107_schedule_auto_retry_pending, ui106ScheduleDateTime(task.nextRunAt)),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    if (task.prompt.isNotBlank()) {
                        Text(task.prompt, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(top = MuseSpacing.sm))
                    }
                }
            }
        }
        item("controls") {
            Ui106ScheduleSection(stringResource(R.string.ui106_schedule_rule))
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = MusePaddings.touchTarget),
                horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs)) {
                    Text(ui106ScheduleRule(task), style = MaterialTheme.typography.bodyLarge)
                    if (updating) MuseSpinner()
                }
                if (!groupTask) MuseSwitch(
                    checked = task.enabled,
                    onCheckedChange = onToggle.takeIf { !updating && (!executing || task.enabled) },
                    contentDescription = stringResource(R.string.schedule_toggle_task, task.name),
                )
                if (!groupTask && (!task.hasScopedScheduleSource || canChange)) Box {
                    MuseTactileButton(
                        icon = MuseIcons.moreHorizontal,
                        onClick = { showActions = true },
                        contentDescription = stringResource(R.string.action_more),
                    )
                    MuseAnchoredMenu(expanded = showActions, onDismissRequest = { showActions = false }) {
                        if (!task.hasScopedScheduleSource) MuseListItem(
                            headlineContent = { Text(stringResource(R.string.schedule_copy_task)) },
                            onClick = {
                                showActions = false
                                onDuplicate()
                            },
                        )
                        if (canChange) {
                            MuseListItem(
                                headlineContent = { Text(stringResource(R.string.common_delete), color = MaterialTheme.colorScheme.error) },
                                onClick = {
                                    showActions = false
                                    showDeleteConfirm = true
                                },
                            )
                        }
                    }
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                if (!groupTask) MuseCapsuleButton(
                    text = stringResource(R.string.schedule_run_now),
                    onClick = onRun,
                    enabled = canChange && !claimed,
                    variant = IosCapsuleButtonVariant.Secondary,
                    fillWidth = false,
                    labelMaxLines = Int.MAX_VALUE,
                )
                if (!task.hasScopedScheduleSource) MuseCapsuleButton(
                    text = stringResource(R.string.common_edit),
                    onClick = onEdit,
                    enabled = canChange,
                    variant = IosCapsuleButtonVariant.Text,
                    fillWidth = false,
                    labelMaxLines = Int.MAX_VALUE,
                )
                MuseCapsuleButton(
                    text = stringResource(R.string.ui107_schedule_wake_check),
                    onClick = onWakeCheck,
                    variant = IosCapsuleButtonVariant.Text,
                    fillWidth = false,
                    labelMaxLines = Int.MAX_VALUE,
                )
            }
        }
        item("history") {
            Ui106ScheduleSection(stringResource(R.string.schedule_execution_history))
            when {
                historyError -> MuseErrorStateBox(stringResource(R.string.common_load_failed), onRetry = { historyRetry++ })
                executions == null -> MuseSpinner()
                executions.orEmpty().isEmpty() -> Text(
                    stringResource(R.string.schedule_no_executions),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        val history = executions.orEmpty()
        val visible = if (showAllHistory) history else history.take(5)
        val grouped = groupScheduleExecutions(visible, groupExpanded = historyGroupExpanded)
        items(
            grouped,
            key = { entry ->
                when (entry) {
                    is ScheduleHistoryEntry.Single -> "execution:${entry.execution.id}"
                    is ScheduleHistoryEntry.Group -> "execution-group:${entry.latest.id}"
                }
            },
        ) { entry ->
            when (entry) {
                is ScheduleHistoryEntry.Single -> ExecutionRow(
                    execution = entry.execution,
                    onOpenDetails = { onOpenExecution(entry.execution) },
                    receiptMotion = receiptMotion,
                    timeline = true,
                    timelineFirst = entry.execution.id == visible.firstOrNull()?.id,
                    timelineLast = entry.execution.id == visible.lastOrNull()?.id,
                )
                is ScheduleHistoryEntry.Group -> {
                    // 连续成功运行只占一行：显示最近一次、次数与可展开入口，失败运行不进入组。
                    ExecutionRow(
                        execution = entry.latest,
                        onOpenDetails = { onOpenExecution(entry.latest) },
                        receiptMotion = receiptMotion,
                        timeline = true,
                        groupCount = entry.count,
                        groupExpanded = entry.expanded,
                        onToggleGroup = { historyGroupExpanded = !historyGroupExpanded },
                    )
                }
            }
        }
        if (!showAllHistory && history.size > visible.size) {
            item("more-history") {
                MuseCapsuleButton(
                    text = stringResource(R.string.schedule_view_all_history),
                    onClick = { showAllHistory = true },
                    variant = IosCapsuleButtonVariant.Text,
                    fillWidth = false,
                    labelMaxLines = Int.MAX_VALUE,
                )
            }
        }
    }
    if (showDeleteConfirm) {
        ConfirmDeleteDialog(
            title = stringResource(R.string.schedule_delete_task),
            itemName = task.name,
            consequence = stringResource(R.string.schedule_delete_history_consequence),
            onConfirm = {
                showDeleteConfirm = false
                onDelete()
            },
            onDismiss = { showDeleteConfirm = false },
        )
    }
}

@Composable
private fun ExecutionDetailsDialog(
    taskId: String,
    executionId: String,
    task: ScheduledTaskEntity?,
    executionDao: ScheduledTaskExecutionDao,
    onDismiss: () -> Unit,
    onOpenModels: (() -> Unit)?,
    onOpenRetryReceipt: (String) -> Unit,
    onRetry: (() -> Unit)?,
) {
    val context = LocalContext.current
    val localizedResources = LocalResources.current
    var retry by remember(taskId, executionId) { mutableStateOf(0) }
    val state by produceState<ExecutionDetailsState>(ExecutionDetailsState.Loading, taskId, executionId, retry) {
        value = ExecutionDetailsState.Loading
        resultOf {
            executionDao.observeExecution(taskId, executionId).collect { execution ->
                value = if (execution == null) ExecutionDetailsState.Missing else ExecutionDetailsState.Found(execution)
            }
        }.onError { _, error ->
            Logger.w("ScheduledTasks", "无法读取指定执行记录", error)
            value = ExecutionDetailsState.Failed
        }
    }
    val retryId = remember(taskId, executionId) { ScheduleRunSource.retryId(taskId, executionId) }
    val retried by produceState<ScheduledTaskExecutionEntity?>(null, executionDao, taskId, retryId) {
        resultOf { executionDao.observeExecution(taskId, retryId).collect { value = it } }
            .onError { _, error -> Logger.w("ScheduledTasks", "Could not read the retry receipt", error) }
    }
    val navigation = LocalUi107Navigation.current
    val groupId = task?.let(Ui107GroupScheduledTask::binding)?.groupId
    val clipboard = remember(context) { context.getSystemService(ClipboardManager::class.java) }
    MuseDialog(
        title = stringResource(R.string.schedule_execution_details),
        onDismissRequest = onDismiss,
        content = {
            when (val current = state) {
                ExecutionDetailsState.Loading -> MuseSpinner()
                ExecutionDetailsState.Missing -> Text(stringResource(R.string.schedule_execution_not_found))
                ExecutionDetailsState.Failed -> MuseErrorStateBox(
                    message = stringResource(R.string.common_load_failed),
                    onRetry = { retry++ },
                )
                is ExecutionDetailsState.Found -> Column(
                    Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                ) {
                    if (task != null) {
                        Text(task.name, style = MaterialTheme.typography.titleSmall)
                        Text(extraRunPlanText(task.extraRunPlan()), style = MaterialTheme.typography.bodySmall)
                    }
                    key(current.execution.id) {
                        val receipt = remember(current.execution) { listOf(current.execution) }
                        ExecutionRow(
                            current.execution,
                            receiptMotion = rememberScheduleReceiptMotion(receipt),
                            initiallyExpanded = true,
                        )
                    }
                    val executionState = current.execution.executionPresentation().state
                    val existingRetry = retried
                    val retryBoundary = scheduleRetryBoundary(task, current.execution, existingRetry)
                    val failureDetail = current.execution.scheduleErrorDetail.ifBlank {
                        current.execution.replySummary
                    }.trim()
                    if (executionState == AutomationExecutionState.FAILED ||
                        current.execution.status == ScheduledTaskRunner.STATUS_PERMISSION_EXPIRED
                    ) {
                        Text(
                            stringResource(
                                R.string.audit08_schedule_failure_reason,
                                failureDetail.ifBlank { stringResource(R.string.agent_bot_status_failed) },
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    when (val plan = task?.extraRunPlan()) {
                        null -> Text(
                            stringResource(R.string.audit08_schedule_task_missing),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        ScheduleExtraRunPlan.Paused -> Text(
                            stringResource(R.string.audit08_schedule_pause_reason_disabled),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        ScheduleExtraRunPlan.NoNext -> Text(
                            stringResource(R.string.audit08_schedule_next_none),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        ScheduleExtraRunPlan.Running -> Text(
                            stringResource(R.string.schedule_status_running),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        is ScheduleExtraRunPlan.Planned -> Text(
                            stringResource(R.string.audit08_schedule_next_time, extraRunTime(plan.at)),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (executionState == AutomationExecutionState.FAILED ||
                        current.execution.status == ScheduledTaskRunner.STATUS_PERMISSION_EXPIRED ||
                        current.execution.status == ScheduledTaskRunner.STATUS_MISSED
                    ) {
                        Text(
                            scheduleRetryBoundaryText(retryBoundary),
                            style = MaterialTheme.typography.bodySmall,
                            color = if (retryBoundary == ScheduleRetryBoundary.Allowed) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                    if (existingRetry != null && existingRetry.status != SCHEDULED_TOOL_DISPATCHED) {
                        MuseCapsuleButton(
                            text = stringResource(R.string.ui107_schedule_open_retry),
                            onClick = { onOpenRetryReceipt(existingRetry.id) },
                            variant = IosCapsuleButtonVariant.Secondary,
                            fillWidth = false,
                        )
                    } else if (onRetry != null && retryBoundary == ScheduleRetryBoundary.Allowed) {
                        MuseCapsuleButton(
                            text = stringResource(R.string.ui107_schedule_retry),
                            onClick = onRetry,
                            variant = IosCapsuleButtonVariant.Secondary,
                            fillWidth = false,
                        )
                    }
                    if (onOpenModels != null && current.execution.scheduleStage == ScheduleRunStage.MODEL &&
                        executionState in setOf(AutomationExecutionState.FAILED, AutomationExecutionState.RESULT_UNKNOWN)
                    ) {
                        MuseCapsuleButton(
                            text = stringResource(R.string.ui107_schedule_model_settings),
                            onClick = onOpenModels,
                            variant = IosCapsuleButtonVariant.Text,
                            fillWidth = false,
                        )
                    }
                    if (groupId != null && navigation != null && executionState == AutomationExecutionState.COMPLETED) {
                        MuseCapsuleButton(
                            text = stringResource(R.string.ui107_schedule_open_group_result),
                            onClick = { navigation.openGroupMessage(groupId, Ui107GroupScheduledTask.resultMessageId(executionId), null) },
                            variant = IosCapsuleButtonVariant.Text,
                            fillWidth = false,
                        )
                    }
                    if (clipboard != null) {
                        ExecutionReceiptMenu(
                            modifier = Modifier.align(Alignment.End),
                            onCopy = {
                                clipboard.setPrimaryClip(
                                    ClipData.newPlainText(localizedResources.getString(R.string.schedule_copy_execution_id), executionId),
                                )
                                MuseToast.show(localizedResources.getString(R.string.chat_copied_toast))
                            },
                        )
                    }
                }
            }
        },
        dismissText = stringResource(R.string.common_close),
        onDismiss = onDismiss,
    )
}

@Composable
private fun ExecutionReceiptMenu(modifier: Modifier = Modifier, onCopy: () -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box(modifier) {
        MuseTactileButton(
            icon = MuseIcons.moreHorizontal,
            onClick = { expanded = true },
            contentDescription = stringResource(R.string.action_more),
        )
        MuseAnchoredMenu(expanded = expanded, onDismissRequest = { expanded = false }, alignEnd = true) {
            MuseListItem(
                headlineContent = { Text(stringResource(R.string.schedule_copy_execution_id)) },
                onClick = {
                    expanded = false
                    onCopy()
                },
            )
        }
    }
}

private sealed interface ExecutionDetailsState {
    data object Loading : ExecutionDetailsState
    data object Failed : ExecutionDetailsState
    data object Missing : ExecutionDetailsState
    data class Found(val execution: ScheduledTaskExecutionEntity) : ExecutionDetailsState
}

@Composable
private fun ExecutionRow(
    execution: ScheduledTaskExecutionEntity,
    receiptMotion: ScheduleReceiptMotion,
    initiallyExpanded: Boolean = false,
    onOpenDetails: (() -> Unit)? = null,
    timeline: Boolean = false,
    timelineFirst: Boolean = false,
    timelineLast: Boolean = false,
    groupCount: Int? = null,
    groupExpanded: Boolean = false,
    onToggleGroup: (() -> Unit)? = null,
) {
    val presentation = execution.executionPresentation()
    val state = presentation.state
    val failed = state == AutomationExecutionState.FAILED
    val unknown = state == AutomationExecutionState.RESULT_UNKNOWN
    val complete = state == AutomationExecutionState.COMPLETED
    val missed = execution.status == ScheduledTaskRunner.STATUS_MISSED
    val permissionExpired = execution.status == ScheduledTaskRunner.STATUS_PERMISSION_EXPIRED ||
        (failed && execution.scheduleStage == ScheduleRunStage.SOURCE)
    val summary = when {
        (failed || unknown) && execution.scheduleErrorDetail.isNotBlank() -> execution.scheduleErrorDetail
        execution.status == SCHEDULED_TOOL_DISPATCHED -> ""
        else -> execution.replySummary
    }
    val canExpand = summary.isNotBlank() && !initiallyExpanded && onOpenDetails == null
    var expanded by rememberSaveable(execution.id) { mutableStateOf(initiallyExpanded) }
    // L-SC3 修复: 用 MuseDateFormats.DATE_TIME_FULL_SEC 令牌替代硬编码 "MM-dd HH:mm:ss"
    val fmt = remember { SimpleDateFormat(MuseDateFormats.DATE_TIME_FULL_SEC, Locale.getDefault()) }
    val iconTint = when {
        failed -> MaterialTheme.colorScheme.error
        complete -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val rail = MaterialTheme.colorScheme.outlineVariant

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .animateContentSize(
                animationSpec = MuseMotion.tween(MuseAnimation.NORMAL_MS, easing = MuseAnimation.GrowEase),
            )
            .clickable(
                enabled = canExpand || onOpenDetails != null,
                role = Role.Button,
                onClick = onOpenDetails ?: { expanded = !expanded },
            )
            .heightIn(min = MusePaddings.touchTarget)
            .drawBehind {
                if (timeline) {
                    val center = (MuseSpacing.sm + MuseIconSizes.iconSmall / 2).toPx()
                    val node = (MuseSpacing.md + MuseIconSizes.iconSmall / 2).toPx()
                    val x = if (layoutDirection == androidx.compose.ui.unit.LayoutDirection.Ltr) center else size.width - center
                    drawLine(
                        color = rail,
                        start = Offset(x, if (timelineFirst) node else 0f),
                        end = Offset(x, if (timelineLast) node else size.height),
                        strokeWidth = MuseBorderWidth.hairline.toPx(),
                    )
                }
            }
            .padding(horizontal = MuseSpacing.sm, vertical = MuseSpacing.md),
        verticalAlignment = Alignment.Top,
    ) {
        Icon(
            imageVector = if (complete) MuseIcons.circleCheck else MuseIcons.alertCircle,
            contentDescription = null,
            tint = iconTint,
            modifier = Modifier.size(MuseIconSizes.iconSmall).then(
                if (timeline) Modifier.background(MaterialTheme.colorScheme.background, MuseShapes.small) else Modifier,
            ).drawBehind {
                val pulse = receiptMotion.pulseFor(execution.id)
                if (pulse > 0f) drawCircle(iconTint.copy(alpha = pulse * MuseAlpha.statusTint))
            },
        )
        Spacer(Modifier.size(MuseSpacing.md))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs)) {
            Text(
                text = stringResource(
                    when {
                        missed -> R.string.schedule_execution_missed
                        permissionExpired -> R.string.audit08_schedule_permission_expired
                        else -> state.label
                    },
                ),
                style = MaterialTheme.typography.titleSmall,
                color = iconTint,
            )
            Text(
                text = fmt.format(Date(execution.executedAt)),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = stringResource(scheduleRunSourceLabel(ScheduleRunSource.fromExecutionId(execution.id))),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (onOpenDetails == null) execution.scheduleStage?.let { stage ->
                Text(
                    text = stringResource(R.string.ui107_schedule_failed_stage, stringResource(scheduleRunStageLabel(stage))),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (summary.isNotEmpty() && (onOpenDetails == null || failed || unknown)) {
                Text(
                    text = summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = if (expanded) Int.MAX_VALUE else 2,
                    overflow = if (expanded) TextOverflow.Clip else TextOverflow.Ellipsis,
                )
            }
            if (onOpenDetails == null && !failed && !unknown && execution.scheduleErrorDetail.isNotBlank()) {
                Text(
                    text = execution.scheduleErrorDetail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            if (groupCount != null) {
                Text(
                    text = stringResource(R.string.schedule_history_group_count, groupCount),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            val noticeLabel = when (execution.scheduledNoticeStatus) {
                ScheduledTaskNoticeStatus.SENT -> R.string.schedule_notice_sent
                ScheduledTaskNoticeStatus.CANCELLED -> R.string.ui107_schedule_notice_cancelled
                ScheduledTaskNoticeStatus.RETRY -> R.string.schedule_notice_retry.takeIf { presentation.noticePending }
                ScheduledTaskNoticeStatus.PENDING -> R.string.schedule_notice_pending.takeIf { presentation.noticePending }
                null -> R.string.ui107_schedule_app_result.takeIf { complete && onOpenDetails == null }
            }
            if (noticeLabel != null) {
                Text(
                    text = stringResource(noticeLabel),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (onToggleGroup != null) {
            Icon(
                imageVector = if (groupExpanded) MuseIcons.chevronUp else MuseIcons.chevronDown,
                contentDescription = stringResource(
                    if (groupExpanded) R.string.schedule_collapse_history else R.string.schedule_expand_history,
                ),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(MuseIconSizes.iconMedium).clickable(onClick = onToggleGroup),
            )
        } else if (onOpenDetails != null || canExpand) {
            Icon(
                imageVector = when {
                    onOpenDetails != null -> MuseIcons.chevronRight
                    expanded -> MuseIcons.chevronUp
                    else -> MuseIcons.chevronDown
                },
                contentDescription = stringResource(
                    when {
                        onOpenDetails != null -> R.string.schedule_execution_details
                        expanded -> R.string.schedule_collapse_history
                        else -> R.string.schedule_expand_history
                    },
                ),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(MuseIconSizes.iconMedium),
            )
        }
    }
}

/**
 * v1.137: 新建/编辑任务弹窗(支持条件触发、多动作类型、链式任务)。
 */
@Composable
private fun TaskDialog(
    existingTask: ScheduledTaskEntity?,
    assistants: List<AssistantEntity>,
    dao: ScheduledTaskDao = koinInject(),
    onDismiss: () -> Unit,
    onSave: suspend (ScheduledTaskEntity) -> Boolean,
    onSaved: (String) -> Unit,
    copying: Boolean = false,
    rescheduling: Boolean = false,
    naturalDraft: Ui107ScheduleDraft? = null,
) {
    val localizedResources = LocalResources.current
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val taskId = rememberSaveable { existingTask?.id ?: "task-${UUID.randomUUID()}" }

    // 基础字段
    var name by rememberSaveable { mutableStateOf(existingTask?.name ?: naturalDraft?.title.orEmpty()) }
    var prompt by rememberSaveable { mutableStateOf(existingTask?.prompt ?: naturalDraft?.prompt.orEmpty()) }
    val draftAssistantId = if (naturalDraft != null) {
        val enabled = assistants.filter { it.enabled }
        (enabled.firstOrNull { it.id == "default" } ?: enabled.firstOrNull())?.id?.let(::explicitScheduledAssistantId)
    } else {
        null
    }
    var assistantId by rememberSaveable { mutableStateOf(existingTask?.assistantId ?: draftAssistantId ?: "default") }
    LaunchedEffect(draftAssistantId) {
        if (naturalDraft != null && assistantId == "default" && draftAssistantId != null) assistantId = draftAssistantId
    }
    var interval by rememberSaveable { mutableStateOf(existingTask?.interval ?: naturalDraft?.interval ?: "daily") }
    var cronExpr by rememberSaveable {
        mutableStateOf(existingTask?.takeIf { it.interval == "cron" }?.cronExpr ?: naturalDraft?.takeIf { it.interval == "cron" }?.expression.orEmpty())
    }
    var dailyExpression by rememberSaveable {
        mutableStateOf(existingTask?.takeIf { it.interval == "daily" }?.cronExpr ?: naturalDraft?.takeIf { it.interval == "daily" }?.expression.orEmpty())
    }
    var weeklyExpression by rememberSaveable {
        mutableStateOf(existingTask?.takeIf { it.interval == "weekly" }?.cronExpr ?: naturalDraft?.takeIf { it.interval == "weekly" }?.expression.orEmpty())
    }
    val scheduleExpression = when (interval) {
        "daily" -> dailyExpression
        "weekly" -> weeklyExpression
        "cron" -> cronExpr
        else -> ""
    }
    // 一次性任务的「何时执行」就是它的 nextRunAt；原来没有入口，建完就只能等下一轮轮询
    val initialOnceAt = existingTask?.takeIf { it.interval == "once" }
        ?.nextRunAt?.takeUnless { it == SCHEDULED_TASK_IN_PROGRESS } ?: naturalDraft?.onceAt ?: 0L
    var onceAt by rememberSaveable { mutableStateOf(initialOnceAt) }

    // 自动化字段
    val initialCondition =
        remember(existingTask?.conditionJson) { existingTask?.conditionJson?.toCondition() ?: AutomationConfig.Condition() }
    var conditionType by rememberSaveable { mutableStateOf(initialCondition.type) }
    var conditionKeyword by rememberSaveable { mutableStateOf(initialCondition.config["keyword"]?.toString()?.trim('"') ?: "") }
    var conditionTag by rememberSaveable { mutableStateOf(initialCondition.config["tag"]?.toString()?.trim('"') ?: "") }
    var conditionStartHour by rememberSaveable { mutableStateOf(initialCondition.config["startHour"]?.toString()?.trim('"') ?: "0") }
    var conditionEndHour by rememberSaveable { mutableStateOf(initialCondition.config["endHour"]?.toString()?.trim('"') ?: "23") }
    val initialBatteryChange = initialCondition.config["changePoints"]?.toString()?.trim('"')
        ?: AutomationConfig.Condition.DEFAULT_BATTERY_CHANGE_POINTS.toString()
    var batteryChange by rememberSaveable { mutableStateOf(initialBatteryChange) }

    val initialAction = remember(existingTask?.actionConfigJson) {
        existingTask?.actionConfigJson?.toAction() ?: AutomationConfig.Action()
    }
    val initialActionType = existingTask?.actionType ?: naturalDraft?.actionType ?: AutomationConfig.Action.AI_PROMPT
    val reminderDraft = naturalDraft?.takeIf {
        existingTask == null && it.actionType == AutomationConfig.Action.NOTIFY
    }
    val initialCompletionNotice = existingTask?.completionNoticeEnabled() ?: naturalDraft?.notify ?: true
    var completionNotice by rememberSaveable { mutableStateOf(initialCompletionNotice) }
    val legacyActionText = existingTask?.takeIf { it.actionConfigJson.isBlank() }?.prompt.orEmpty()
    val initialNoteContent = initialAction.scheduledText("content") ?: legacyActionText.takeIf {
        initialActionType == AutomationConfig.Action.CREATE_QUICK_NOTE
    }.orEmpty()
    val initialNotifyTitle = initialAction.scheduledText("title") ?: reminderDraft?.title.orEmpty()
    val initialNotifyMessage = initialAction.scheduledText("message") ?: legacyActionText.takeIf {
        initialActionType == AutomationConfig.Action.NOTIFY
    } ?: reminderDraft?.prompt.orEmpty()
    val initialToolParams = when (val params = initialAction.config["params"]) {
        null -> "{}"
        is kotlinx.serialization.json.JsonPrimitive -> params.content
        else -> params.toString()
    }
    var actionType by rememberSaveable { mutableStateOf(initialActionType) }
    var noteTitle by rememberSaveable { mutableStateOf(initialAction.scheduledText("title").orEmpty()) }
    var noteContent by rememberSaveable { mutableStateOf(initialNoteContent) }
    var noteTags by rememberSaveable { mutableStateOf(initialAction.scheduledText("tags").orEmpty()) }
    var toolId by rememberSaveable { mutableStateOf(initialAction.scheduledText("toolId").orEmpty()) }
    var toolParams by rememberSaveable { mutableStateOf(initialToolParams) }
    var notifyTitle by rememberSaveable { mutableStateOf(initialNotifyTitle) }
    var notifyMessage by rememberSaveable { mutableStateOf(initialNotifyMessage) }

    var nextTaskIds by rememberSaveable { mutableStateOf(existingTask?.nextTaskIdsJson?.toIdsList() ?: emptyList()) }
    var chainCandidates by remember { mutableStateOf<List<io.zer0.muse.data.schedule.TaskIdName>>(emptyList()) }
    // v1.0.17: 全量任务映射,用于链式任务循环检测(DFS 遍历 nextTaskIdsJson)
    var allTasksMap by remember { mutableStateOf<Map<String, ScheduledTaskEntity>>(emptyMap()) }
    var chainRetry by remember { mutableStateOf(0) }
    var chainFailed by remember { mutableStateOf(false) }
    var chainLoaded by remember { mutableStateOf(false) }
    LaunchedEffect(existingTask?.id, chainRetry) {
        chainFailed = false
        resultOf {
            val candidates = dao.listChainCandidates(existingTask?.id.orEmpty())
            val allTasks = dao.getAll().associateBy { it.id }
            chainCandidates = candidates.filterNot { allTasks[it.id]?.hasScopedScheduleSource == true }
            allTasksMap = allTasks
            chainLoaded = true
        }.onError { _, error ->
            Logger.w("ScheduledTasks", "Could not read linked tasks", error)
            chainFailed = true
        }
    }

    var showAdvanced by rememberSaveable {
        mutableStateOf(
            initialActionType != AutomationConfig.Action.AI_PROMPT ||
                initialCondition.type != AutomationConfig.Condition.ALWAYS || nextTaskIds.isNotEmpty(),
        )
    }
    var errorMessage by rememberSaveable { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    var reviewing by rememberSaveable { mutableStateOf(false) }
    var reviewedFirstAt by rememberSaveable { mutableStateOf<Long?>(null) }
    val requiresReview = existingTask == null || copying
    val reviewScroll = remember { BringIntoViewRequester() }
    val reviewStart = remember { BringIntoViewRequester() }

    val errNameRequired = stringResource(R.string.schedule_err_name_required)
    val errContentRequired = stringResource(R.string.schedule_err_content_required)
    val errCronInvalid = stringResource(R.string.schedule_err_cron_invalid)
    val errOnceTimeRequired = stringResource(R.string.schedule_err_once_time_required)

    val isEdit = existingTask != null
    val selectedAssistantId = scheduledAssistantBinding(assistantId)
    val selectedAssistantName = if (selectedAssistantId == null) {
        stringResource(R.string.schedule_default_assistant)
    } else {
        assistants.firstOrNull { it.id == selectedAssistantId }?.name
            ?: stringResource(R.string.schedule_bound_assistant_missing)
    }
    val scheduleDescription = remember(scheduleExpression, localizedResources) {
        describeCron(scheduleExpression, localizedResources)
    }
    val rule = scheduleDescription
        ?: scheduleExpression.trim().takeIf { interval == "cron" && it.isNotEmpty() }
        ?: intervalToLabel(interval)

    val upcomingRuns by produceState(emptyList<Long>(), interval, scheduleExpression, onceAt) {
        value = emptyList()
        value = withContext(Dispatchers.Default) {
            ScheduledTaskRunner.previewUpcomingRuns(interval, scheduleExpression, onceAt, System.currentTimeMillis())
        }
    }
    val unknownDevice = stringResource(R.string.audit08_schedule_device_unknown)
    val deviceLabel = remember(unknownDevice) {
        deviceDisplayName(Build.MANUFACTURER, Build.MODEL, unknownDevice)
    }
    val permissionLabel = stringResource(schedulePermissionLabelRes(actionType))
    val nextRunAt = upcomingRuns.firstOrNull()
    val nextRunLabel = if (nextRunAt != null) ui106ScheduleDateTime(nextRunAt) else null

    // 未保存修改检测
    var showDiscardConfirm by rememberSaveable { mutableStateOf(false) }
    val initialName = remember(existingTask?.name) { existingTask?.name ?: "" }
    val initialPrompt = remember(existingTask?.prompt) { existingTask?.prompt ?: "" }
    val initialAssistantId = remember(existingTask?.assistantId) { existingTask?.assistantId ?: "default" }
    val initialInterval = remember(existingTask?.interval) { existingTask?.interval ?: "daily" }
    val initialCronExpr = remember(existingTask?.cronExpr) { existingTask?.cronExpr ?: "" }
    val initialNextTaskIds = remember(existingTask?.nextTaskIdsJson) { existingTask?.nextTaskIdsJson?.toIdsList() ?: emptyList<String>() }
    val hasUnsavedChanges = remember(
        name, prompt, assistantId, interval, scheduleExpression, onceAt, actionType, conditionType,
        conditionKeyword, conditionTag, conditionStartHour, conditionEndHour, batteryChange,
        noteTitle, noteContent, noteTags, toolId, toolParams, notifyTitle, notifyMessage, nextTaskIds, completionNotice,
        initialName, initialPrompt, initialAssistantId, initialInterval, initialCronExpr, initialActionType, initialNextTaskIds,
    ) {
        val conditionChanged = conditionType != initialCondition.type ||
            conditionKeyword != (initialCondition.config["keyword"]?.toString()?.trim('"') ?: "") ||
            conditionTag != (initialCondition.config["tag"]?.toString()?.trim('"') ?: "") ||
            conditionStartHour != (initialCondition.config["startHour"]?.toString()?.trim('"') ?: "0") ||
            conditionEndHour != (initialCondition.config["endHour"]?.toString()?.trim('"') ?: "23") ||
            batteryChange != initialBatteryChange
        val actionChanged = actionType != initialActionType || when (actionType) {
            AutomationConfig.Action.CREATE_QUICK_NOTE -> noteTitle != initialAction.scheduledText("title").orEmpty() ||
                noteContent != initialNoteContent || noteTags != initialAction.scheduledText("tags").orEmpty()
            AutomationConfig.Action.CALL_TOOL -> toolId != initialAction.scheduledText("toolId").orEmpty() || toolParams != initialToolParams
            AutomationConfig.Action.NOTIFY -> notifyTitle != initialNotifyTitle || notifyMessage != initialNotifyMessage
            else -> false
        }
        name != initialName || prompt != initialPrompt || assistantId != initialAssistantId ||
            interval != initialInterval || scheduleExpression != initialCronExpr || onceAt != initialOnceAt ||
            actionChanged || conditionChanged || nextTaskIds != initialNextTaskIds || completionNotice != initialCompletionNotice
    }
    val dismissWithCheck = {
        if (!saving) {
            when {
                reviewing -> {
                    reviewing = false
                    errorMessage = null
                }
                hasUnsavedChanges -> showDiscardConfirm = true
                else -> onDismiss()
            }
        }
    }
    BackHandler { dismissWithCheck() }

    MuseDialog(
        onDismissRequest = { dismissWithCheck() },
        title = stringResource(
            when {
                reviewing -> R.string.ui106_schedule_review
                copying -> R.string.schedule_copy_task
                rescheduling -> R.string.schedule_reschedule_task
                isEdit || naturalDraft != null -> R.string.schedule_edit_title
                else -> R.string.schedule_new_task
            },
        ),
        content = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(MuseSpacing.md)) {
                errorMessage?.let { message ->
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.bringIntoViewRequester(reviewScroll).semantics { liveRegion = LiveRegionMode.Polite },
                    )
                    LaunchedEffect(message) { reviewScroll.bringIntoView() }
                }
                if (reviewing) {
                    Ui106ScheduleReview(
                        name = name,
                        content = when (actionType) {
                            AutomationConfig.Action.CREATE_QUICK_NOTE -> noteContent
                            AutomationConfig.Action.CALL_TOOL -> toolId
                            AutomationConfig.Action.NOTIFY -> notifyMessage.ifBlank { prompt }
                            else -> prompt
                        },
                        assistant = selectedAssistantName,
                        action = stringResource(ui106ScheduleActionLabel(actionType)),
                        rule = rule,
                        upcomingRuns = upcomingRuns,
                        modifier = Modifier.bringIntoViewRequester(reviewStart),
                        copying = copying,
                        completionNotice = completionNotice.takeIf { actionType == AutomationConfig.Action.AI_PROMPT },
                        deviceLabel = deviceLabel,
                        nextRunLabel = nextRunLabel,
                        permissionLabel = permissionLabel,
                    )
                    LaunchedEffect(Unit) { reviewStart.bringIntoView() }
                } else {
                    MuseTextField(
                        value = name,
                        onValueChange = {
                            name = it
                            errorMessage = null
                        },
                        label = { Text(stringResource(R.string.schedule_task_name)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    MuseTextField(
                        value = prompt,
                        onValueChange = { prompt = it },
                        label = { Text(stringResource(R.string.schedule_task_content)) },
                        minLines = 2,
                        maxLines = 6,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    AssistantSelector(
                        selectedName = selectedAssistantName,
                        selectedId = selectedAssistantId,
                        assistants = assistants,
                        onSelect = { assistantId = if (naturalDraft != null && it == "default") draftAssistantId ?: it else it },
                    )
                    if (actionType == AutomationConfig.Action.AI_PROMPT) {
                        Ui107CompletionNoticeToggle(completionNotice) { completionNotice = it }
                    }
                    Ui106ScheduleSection(stringResource(R.string.ui106_schedule_rule))
                    if (interval == "cron" && scheduleDescription != null) {
                        Text(scheduleDescription, style = MaterialTheme.typography.bodyMedium)
                    }
                    MuseDropdown(
                        label = stringResource(R.string.ui106_schedule_repeat),
                        value = interval,
                        options = listOf(
                            "once" to stringResource(R.string.schedule_interval_once),
                            "hourly" to stringResource(R.string.schedule_interval_hourly),
                            "daily" to stringResource(R.string.schedule_interval_daily),
                            "weekly" to stringResource(R.string.schedule_interval_weekly),
                            "cron" to stringResource(R.string.schedule_interval_cron),
                        ),
                        onValueChange = { interval = it },
                    )
                    val dailyTimes = remember(dailyExpression) { DailyScheduleTimes.editableTimes(dailyExpression) }
                    if (interval == "daily" && dailyTimes != null) {
                        DailyScheduleTimeRows(
                            times = dailyTimes,
                            onTimesChanged = { dailyExpression = DailyScheduleTimes.encode(it) },
                        )
                    } else if (interval == "daily" || interval == "weekly" || interval == "once") {
                        ScheduleTimeRow(
                            interval = interval,
                            cronExpr = scheduleExpression,
                            onceAt = onceAt,
                            onDailyTime = { hour, minute ->
                                dailyExpression = DailyScheduleTimes.encode(listOf(LocalTime.of(hour, minute)))
                            },
                            weeklyAnchor = existingTask?.takeIf { it.interval == "weekly" }?.nextRunAt,
                            onWeeklyTime = { hour, minute, weekday -> weeklyExpression = "$minute $hour * * $weekday" },
                            onOnceAt = { millis -> onceAt = millis },
                        )
                    }
                    if (interval == "cron") {
                        MuseTextField(value = cronExpr, onValueChange = {
                            cronExpr = it
                        }, label = {
                            Text(stringResource(R.string.schedule_cron_label))
                        }, placeholder = {
                            Text(
                                stringResource(R.string.schedule_cron_placeholder),
                            )
                        }, singleLine = true, modifier = Modifier.fillMaxWidth())
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                        ) {
                            listOf(
                                stringResource(R.string.schedule_preset_workday_9) to "0 9 * * 1-5",
                                stringResource(R.string.schedule_preset_daily_8) to "0 8 * * *",
                                stringResource(R.string.schedule_interval_hourly) to "0 * * * *",
                                stringResource(R.string.schedule_preset_midnight) to "0 0 * * *",
                            ).forEach { (label, expr) ->
                                MuseCapsuleButton(
                                    text = label,
                                    onClick = { cronExpr = expr },
                                    variant = IosCapsuleButtonVariant.Secondary,
                                    fillWidth = false,
                                    size = MuseButtonSize.Compact,
                                )
                            }
                        }
                    }
                    if (interval == "cron" && cronExpr.isNotBlank() && !ScheduleInput.valid(interval, cronExpr.trim())) {
                        Text(errCronInvalid, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                    if (upcomingRuns.isNotEmpty() && (!requiresReview || interval == "cron")) {
                        Text(
                            stringResource(R.string.schedule_upcoming_runs),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        upcomingRuns.forEach { timestamp ->
                            Text(ui106ScheduleDateTime(timestamp), style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    if (copying) {
                        Text(
                            stringResource(R.string.schedule_copy_paused),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    // v1.137: 高级自动化配置
                    MuseCapsuleButton(
                        text = stringResource(if (showAdvanced) R.string.schedule_hide_advanced else R.string.schedule_show_advanced),
                        onClick = { showAdvanced = !showAdvanced },
                        variant = IosCapsuleButtonVariant.Text,
                        fillWidth = false,
                    )
                    if (showAdvanced) {
                        AutomationConditionSection(
                            conditionType = conditionType,
                            onConditionTypeChange = { conditionType = it },
                            keyword = conditionKeyword,
                            onKeywordChange = { conditionKeyword = it },
                            tag = conditionTag,
                            onTagChange = { conditionTag = it },
                            startHour = conditionStartHour,
                            onStartHourChange = { conditionStartHour = it },
                            endHour = conditionEndHour,
                            onEndHourChange = { conditionEndHour = it },
                            batteryChange = batteryChange,
                            onBatteryChange = { batteryChange = it },
                        )
                        AutomationActionSection(
                            actionType = actionType,
                            onActionTypeChange = { actionType = it },
                            noteTitle = noteTitle,
                            onNoteTitleChange = { noteTitle = it },
                            noteContent = noteContent,
                            onNoteContentChange = { noteContent = it },
                            noteTags = noteTags,
                            onNoteTagsChange = { noteTags = it },
                            toolId = toolId,
                            onToolIdChange = { toolId = it },
                            toolParams = toolParams,
                            onToolParamsChange = { toolParams = it },
                            notifyTitle = notifyTitle,
                            onNotifyTitleChange = { notifyTitle = it },
                            notifyMessage = notifyMessage,
                            onNotifyMessageChange = { notifyMessage = it },
                        )
                        when {
                            chainFailed -> MuseErrorStateBox(
                                message = stringResource(R.string.common_load_failed),
                                onRetry = { chainRetry++ },
                            )
                            !chainLoaded -> MuseSpinner()
                            else -> AutomationChainSection(
                                candidates = chainCandidates,
                                selectedIds = nextTaskIds,
                                onSelectionChange = { newIds ->
                                    // v1.0.17: 链式任务循环检测 — 勾选新任务时检查是否会形成环
                                    val currentTaskId = existingTask?.id ?: ""
                                    val addedId = newIds.firstOrNull { it !in nextTaskIds }
                                    if (addedId != null && currentTaskId.isNotBlank() &&
                                        hasChainCycle(addedId, currentTaskId, allTasksMap)
                                    ) {
                                        MuseToast.show(localizedResources.getString(R.string.schedule_chain_cycle_error)) // 前端修复 (i18n-5)
                                    } else {
                                        nextTaskIds = newIds
                                    }
                                },
                            )
                        }
                    }
                }
            }
        },
        confirmText = stringResource(
            when {
                saving -> R.string.ui106_schedule_saving
                requiresReview && !reviewing -> R.string.ui107_schedule_preview_task
                rescheduling -> R.string.schedule_save_and_enable
                isEdit && !copying -> R.string.common_save
                else -> R.string.schedule_create_btn
            },
        ),
        confirmEnabled = !saving,
        onConfirm = {
            if (saving) return@MuseDialog
            if (name.isBlank()) {
                errorMessage = errNameRequired
                return@MuseDialog
            }
            if (naturalDraft != null && (selectedAssistantId == null ||
                    assistants.none { it.id == selectedAssistantId && it.enabled })
            ) {
                errorMessage = localizedResources.getString(R.string.schedule_err_no_assistant)
                return@MuseDialog
            }
            if (prompt.isBlank() && (actionType == AutomationConfig.Action.AI_PROMPT || conditionType == AutomationConfig.Condition.CONTAINS)) {
                errorMessage = errContentRequired
                return@MuseDialog
            }
            if (actionType == AutomationConfig.Action.NOTIFY && notifyMessage.isBlank() && prompt.isBlank()) {
                errorMessage = localizedResources.getString(R.string.schedule_err_notification_required)
                return@MuseDialog
            }
            val batteryChangePoints = if (conditionType == AutomationConfig.Condition.BATTERY_CHANGE) {
                if (interval == "once") {
                    errorMessage = localizedResources.getString(R.string.schedule_condition_battery_recurring)
                    return@MuseDialog
                }
                batteryChange.toIntOrNull()?.takeIf { it in 1..100 } ?: run {
                    errorMessage = localizedResources.getString(R.string.schedule_condition_battery_invalid)
                    return@MuseDialog
                }
            } else {
                AutomationConfig.Condition.DEFAULT_BATTERY_CHANGE_POINTS
            }
            // U-13: CALL_TOOL 动作前置校验 — 工具 ID 非空 + 参数必须是合法 JSON
            val parsedToolParams = if (actionType == AutomationConfig.Action.CALL_TOOL) {
                if (toolId.isBlank()) {
                    errorMessage = localizedResources.getString(R.string.schedule_err_tool_id_required)
                    return@MuseDialog
                }
                resultOf { parseScheduledToolParameters(toolParams) }.getOrNull() ?: run {
                    errorMessage = localizedResources.getString(R.string.schedule_err_tool_params_object)
                    return@MuseDialog
                }
            } else {
                JsonObject(emptyMap())
            }
            val now = System.currentTimeMillis()
            val changingOnce = rescheduling || copying || !isEdit || existingTask?.interval != "once" || onceAt != initialOnceAt
            if (interval == "once" && (onceAt <= 0L || (changingOnce && onceAt <= now))) {
                errorMessage = if (onceAt <= 0L) errOnceTimeRequired else localizedResources.getString(R.string.schedule_err_once_future)
                return@MuseDialog
            }
            val cronValue = scheduleExpression.trim()
            if (!ScheduleInput.valid(interval, cronValue)) {
                errorMessage = errCronInvalid
                return@MuseDialog
            }
            val nextRun = if (interval == "once") {
                onceAt
            } else {
                ScheduledTaskRunner.initialNextRunAt(interval, cronValue, now)
            }
            if (nextRun <= 0 || ScheduledTaskRunner.isPlaceholderNextRun(nextRun)) {
                errorMessage = localizedResources.getString(R.string.schedule_enable_requires_time)
                return@MuseDialog
            }

            val start = ScheduleInput.hour(conditionStartHour)
            val end = ScheduleInput.hour(conditionEndHour)
            if (conditionType == AutomationConfig.Condition.TIME_RANGE && (start == null || end == null)) {
                errorMessage = localizedResources.getString(R.string.schedule_input_hour_range)
                return@MuseDialog
            }
            if (conditionType == AutomationConfig.Condition.CONTAINS && conditionKeyword.isBlank()) {
                errorMessage = localizedResources.getString(R.string.schedule_input_keyword)
                return@MuseDialog
            }
            if (conditionType == AutomationConfig.Condition.QUICK_NOTE_EXISTS && conditionKeyword.isBlank() && conditionTag.isBlank()) {
                errorMessage = localizedResources.getString(R.string.schedule_input_note)
                return@MuseDialog
            }
            val conditionConfig = when (conditionType) {
                AutomationConfig.Condition.TIME_RANGE -> JsonObject(
                    mapOf(
                        "startHour" to kotlinx.serialization.json.JsonPrimitive(requireNotNull(start)),
                        "endHour" to kotlinx.serialization.json.JsonPrimitive(requireNotNull(end)),
                    ),
                )
                AutomationConfig.Condition.QUICK_NOTE_EXISTS -> JsonObject(
                    mapOf(
                        "tag" to kotlinx.serialization.json.JsonPrimitive(conditionTag),
                        "keyword" to kotlinx.serialization.json.JsonPrimitive(conditionKeyword),
                    ),
                )
                AutomationConfig.Condition.CONTAINS -> JsonObject(
                    mapOf("keyword" to kotlinx.serialization.json.JsonPrimitive(conditionKeyword)),
                )
                AutomationConfig.Condition.BATTERY_CHANGE -> JsonObject(
                    mapOf("changePoints" to kotlinx.serialization.json.JsonPrimitive(batteryChangePoints)),
                )
                else -> if (conditionType == initialCondition.type) initialCondition.config else JsonObject(emptyMap())
            }
            val condition = AutomationConfig.Condition(type = conditionType, config = conditionConfig)

            val actionConfig = when (actionType) {
                AutomationConfig.Action.CREATE_QUICK_NOTE -> JsonObject(
                    mapOf(
                        "title" to kotlinx.serialization.json.JsonPrimitive(noteTitle.ifBlank { name.trim() }),
                        "content" to kotlinx.serialization.json.JsonPrimitive(noteContent),
                        "tags" to kotlinx.serialization.json.JsonPrimitive(noteTags),
                    ),
                )
                AutomationConfig.Action.CALL_TOOL -> JsonObject(
                    mapOf(
                        "toolId" to kotlinx.serialization.json.JsonPrimitive(toolId.trim()),
                        "params" to parsedToolParams,
                    ),
                )
                AutomationConfig.Action.NOTIFY -> JsonObject(
                    mapOf(
                        "title" to kotlinx.serialization.json.JsonPrimitive(notifyTitle.ifBlank { name.trim() }),
                        "message" to kotlinx.serialization.json.JsonPrimitive(notifyMessage.ifBlank { prompt.trim() }),
                    ),
                )
                else -> JsonObject(initialAction.config + (
                    SCHEDULE_COMPLETION_NOTICE to kotlinx.serialization.json.JsonPrimitive(completionNotice)
                    ))
            }
            val action = AutomationConfig.Action(type = actionType, config = actionConfig)

            val task = ScheduledTaskEntity(
                id = taskId,
                name = name.trim(),
                prompt = prompt.trim(),
                assistantId = assistantId,
                interval = interval,
                cronExpr = cronValue,
                enabled = rescheduling || existingTask?.enabled != false,
                nextRunAt = nextRun,
                lastRunAt = existingTask?.lastRunAt ?: 0,
                createdAt = existingTask?.createdAt ?: now,
                updatedAt = now,
                dedicatedSessionId = existingTask?.dedicatedSessionId ?: "",
                conditionJson = condition.toJson(),
                actionType = action.type,
                actionConfigJson = action.toJson(),
                nextTaskIdsJson = nextTaskIds.toIdsJson(),
                parentTaskId = existingTask?.parentTaskId ?: "",
                createdBy = existingTask?.createdBy ?: "user",
                retryCount = existingTask?.retryCount ?: 0,
                maxRetries = existingTask?.maxRetries ?: 3,
            )
            errorMessage = null
            if (requiresReview && !reviewing) {
                focusManager.clearFocus()
                keyboard?.hide()
                reviewedFirstAt = nextRun
                reviewing = true
                return@MuseDialog
            }
            if (naturalDraft != null && (interval == "once" || cronValue.isNotBlank()) && reviewedFirstAt != nextRun) {
                reviewedFirstAt = nextRun
                errorMessage = localizedResources.getString(R.string.ui107_schedule_plan_shifted)
                return@MuseDialog
            }
            saving = true
            scope.launch {
                try {
                    resultOf { onSave(task) }.onSuccess { saved ->
                        if (saved) onSaved(task.id) else errorMessage = localizedResources.getString(R.string.schedule_save_conflict)
                    }.onError { _, error ->
                        Logger.w("ScheduledTasks", "Could not save task", error)
                        errorMessage = localizedResources.getString(R.string.schedule_save_failed)
                    }
                } finally {
                    saving = false
                }
            }
        },
        dismissText = stringResource(if (reviewing) R.string.common_edit else R.string.common_cancel),
        onDismiss = { dismissWithCheck() },
    )
    if (showDiscardConfirm) {
        MuseDialog(
            onDismissRequest = { showDiscardConfirm = false },
            title = stringResource(R.string.schedule_unsaved_title),
            content = { Text(text = stringResource(R.string.schedule_unsaved_message), style = MaterialTheme.typography.bodyMedium) },
            confirmText = stringResource(R.string.schedule_discard),
            onConfirm = {
                showDiscardConfirm = false
                onDismiss()
            },
            dismissText = stringResource(R.string.common_cancel),
            onDismiss = { showDiscardConfirm = false },
            destructive = true,
        )
    }
}

/**
 * 助手选择器:展示当前选中助手名称,点击展开下拉菜单选择,绑定 assistantId。
 */
@Composable
private fun AssistantSelector(
    selectedName: String,
    selectedId: String?,
    assistants: List<AssistantEntity>,
    onSelect: (String) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    MuseDropdownAnchor(onOpen = { expanded = true }) { open ->
        Surface(
            shape = MuseShapes.small,
            color = MaterialTheme.colorScheme.surfaceVariant,
            modifier = Modifier.fillMaxWidth().clickable(onClick = open),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = MusePaddings.touchTarget)
                    .padding(horizontal = MuseSpacing.md, vertical = MuseSpacing.mdTight),
                horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.schedule_assistant), style = MaterialTheme.typography.labelMedium)
                    Text(selectedName, style = MaterialTheme.typography.bodyMedium)
                }
                Icon(
                    MuseIcons.chevronDown,
                    stringResource(R.string.schedule_select_assistant),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(MuseIconSizes.iconMedium),
                )
            }
        }
        MuseDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
        ) {
            MuseDropdownOption(
                selected = selectedId == null,
                onClick = {
                    onSelect("default")
                    expanded = false
                },
                text = { Text(stringResource(R.string.schedule_default_assistant)) },
            )
            if (assistants.isEmpty()) {
                MuseDropdownOption(
                    enabled = false,
                    onClick = { expanded = false },
                    text = { Text(stringResource(R.string.schedule_no_assistants)) },
                )
            } else {
                assistants.forEach { a ->
                    MuseDropdownOption(
                        selected = a.id == selectedId,
                        onClick = {
                            onSelect(explicitScheduledAssistantId(a.id))
                            expanded = false
                        },
                        text = {
                            Column {
                                Text(a.name.ifBlank { a.id })
                                // v1.0.17: 能力标签 — 模型名 + 绑定工具数
                                val toolCount = runCatching {
                                    AppJson.decodeFromString<List<String>>(a.toolIdsJson).size
                                }.getOrNull() ?: 0
                                val modelLabel = a.modelId ?: stringResource(R.string.schedule_default_model) // 前端修复 (i18n-5)
                                Text(
                                    stringResource(R.string.schedule_assistant_tools, modelLabel, toolCount), // 前端修复 (i18n-5)
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        },
                    )
                }
            }
        }
    }
}

/**
 * v1.137: 条件触发配置区。
 *
 * 支持选择条件类型并填写对应参数:
 *  - always: 无条件执行
 *  - network_available: 有可用网络时执行
 *  - time_range: 在指定小时范围内执行
 *  - contains: task.prompt 包含指定关键词时执行
 *  - quick_note_exists: 存在匹配标签/关键词的快速记录时执行
 */
@Composable
private fun AutomationConditionSection(
    conditionType: String,
    onConditionTypeChange: (String) -> Unit,
    keyword: String,
    onKeywordChange: (String) -> Unit,
    tag: String,
    onTagChange: (String) -> Unit,
    startHour: String,
    onStartHourChange: (String) -> Unit,
    endHour: String,
    onEndHourChange: (String) -> Unit,
    batteryChange: String,
    onBatteryChange: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
        MuseDropdown(
            label = stringResource(R.string.schedule_condition_title),
            value = conditionType,
            options = listOf(
                AutomationConfig.Condition.ALWAYS to stringResource(R.string.schedule_condition_type_always),
                AutomationConfig.Condition.NETWORK_AVAILABLE to stringResource(R.string.schedule_condition_type_network_available),
                AutomationConfig.Condition.TIME_RANGE to stringResource(R.string.schedule_condition_type_time_range),
                AutomationConfig.Condition.CONTAINS to stringResource(R.string.schedule_condition_type_contains),
                AutomationConfig.Condition.QUICK_NOTE_EXISTS to stringResource(R.string.schedule_condition_type_quick_note_exists),
                AutomationConfig.Condition.BATTERY_CHANGE to stringResource(R.string.schedule_condition_type_battery_change),
            ),
            onValueChange = onConditionTypeChange,
        )
        when (conditionType) {
            AutomationConfig.Condition.TIME_RANGE -> {
                Row(horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm), modifier = Modifier.fillMaxWidth()) {
                    MuseTextField(
                        value = startHour,
                        onValueChange = { onStartHourChange(it) },
                        label = { Text(stringResource(R.string.schedule_condition_start_hour)) },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    MuseTextField(
                        value = endHour,
                        onValueChange = { onEndHourChange(it) },
                        label = { Text(stringResource(R.string.schedule_condition_end_hour)) },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            AutomationConfig.Condition.BATTERY_CHANGE -> {
                MuseTextField(
                    value = batteryChange,
                    onValueChange = { onBatteryChange(it.filter { character -> character in '0'..'9' }.take(3)) },
                    label = { Text(stringResource(R.string.schedule_condition_battery_threshold)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            AutomationConfig.Condition.CONTAINS -> {
                MuseTextField(
                    value = keyword,
                    onValueChange = onKeywordChange,
                    label = { Text(stringResource(R.string.schedule_condition_keyword)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            AutomationConfig.Condition.QUICK_NOTE_EXISTS -> {
                MuseTextField(
                    value = tag,
                    onValueChange = onTagChange,
                    label = { Text(stringResource(R.string.schedule_condition_tag)) },
                    placeholder = { Text(stringResource(R.string.schedule_condition_tag_placeholder)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                MuseTextField(
                    value = keyword,
                    onValueChange = onKeywordChange,
                    label = { Text(stringResource(R.string.schedule_condition_keyword)) },
                    placeholder = { Text(stringResource(R.string.schedule_condition_keyword_placeholder)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

/**
 * v1.137: 动作配置区。
 *
 * 支持选择动作类型并填写对应参数:
 *  - ai_prompt: 调用 AI 执行 prompt(默认)
 *  - create_quick_note: 创建一条快速记录
 *  - call_tool: 调用指定工具
 *  - notify: 发送通知
 */
@Composable
private fun AutomationActionSection(
    actionType: String,
    onActionTypeChange: (String) -> Unit,
    noteTitle: String,
    onNoteTitleChange: (String) -> Unit,
    noteContent: String,
    onNoteContentChange: (String) -> Unit,
    noteTags: String,
    onNoteTagsChange: (String) -> Unit,
    toolId: String,
    onToolIdChange: (String) -> Unit,
    toolParams: String,
    onToolParamsChange: (String) -> Unit,
    notifyTitle: String,
    onNotifyTitleChange: (String) -> Unit,
    notifyMessage: String,
    onNotifyMessageChange: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
        MuseDropdown(
            label = stringResource(R.string.schedule_action_title),
            value = actionType,
            options = listOf(
                AutomationConfig.Action.AI_PROMPT,
                AutomationConfig.Action.CREATE_QUICK_NOTE,
                AutomationConfig.Action.CALL_TOOL,
                AutomationConfig.Action.NOTIFY,
            ).map { it to stringResource(ui106ScheduleActionLabel(it)) },
            onValueChange = onActionTypeChange,
        )
        when (actionType) {
            AutomationConfig.Action.CREATE_QUICK_NOTE -> {
                MuseTextField(
                    value = noteTitle,
                    onValueChange = onNoteTitleChange,
                    label = { Text(stringResource(R.string.schedule_action_note_title)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                MuseTextField(
                    value = noteContent,
                    onValueChange = onNoteContentChange,
                    label = { Text(stringResource(R.string.schedule_action_note_content)) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = MusePaddings.touchTarget + MuseSpacing.md),
                )
                MuseTextField(
                    value = noteTags,
                    onValueChange = onNoteTagsChange,
                    label = { Text(stringResource(R.string.schedule_action_note_tags)) },
                    placeholder = { Text(stringResource(R.string.schedule_action_note_tags_placeholder)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            AutomationConfig.Action.CALL_TOOL -> {
                MuseTextField(
                    value = toolId,
                    onValueChange = onToolIdChange,
                    label = { Text(stringResource(R.string.schedule_action_tool_id)) },
                    placeholder = { Text(stringResource(R.string.schedule_action_tool_id_placeholder)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                MuseTextField(
                    value = toolParams,
                    onValueChange = onToolParamsChange,
                    label = { Text(stringResource(R.string.schedule_action_tool_params)) },
                    placeholder = { Text(stringResource(R.string.schedule_action_tool_params_placeholder)) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = MusePaddings.touchTarget + MuseSpacing.md),
                )
                // U-13: 常见工具速填模板(选中自动填入工具 ID 与示例参数)
                var showToolTemplates by remember { mutableStateOf(false) }
                MuseDropdownAnchor(onOpen = { showToolTemplates = true }) { open ->
                    Surface(
                        shape = MuseShapes.small,
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.fillMaxWidth().clickable(onClick = open),
                    ) {
                        Text(
                            text = stringResource(R.string.schedule_tool_templates_title),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = MuseSpacing.md, vertical = MuseSpacing.sm),
                        )
                    }
                    MuseDropdownMenu(
                        expanded = showToolTemplates,
                        onDismissRequest = { showToolTemplates = false },
                    ) {
                        TOOL_TEMPLATES.forEach { t ->
                            MuseDropdownOption(
                                onClick = {
                                    onToolIdChange(t.id)
                                    onToolParamsChange(t.paramsJson)
                                    showToolTemplates = false
                                },
                                text = { Text(stringResource(t.labelRes)) },
                            )
                        }
                    }
                }
                // U-13: 高级工具说明,引导用户优先用 AI 描述
                Text(
                    text = stringResource(R.string.schedule_tool_advanced_hint),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            AutomationConfig.Action.NOTIFY -> {
                MuseTextField(
                    value = notifyTitle,
                    onValueChange = onNotifyTitleChange,
                    label = { Text(stringResource(R.string.schedule_action_notify_title)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                MuseTextField(
                    value = notifyMessage,
                    onValueChange = onNotifyMessageChange,
                    label = { Text(stringResource(R.string.schedule_action_notify_message)) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = MusePaddings.touchTarget + MuseSpacing.md),
                )
            }
        }
    }
}

/**
 * v1.0.17: 检测从 taskId 出发沿 nextTaskIdsJson 链是否能回到 targetId(形成环)。
 *
 * DFS 遍历后续任务链,若途中遇到 targetId 则说明加入该任务会形成循环链。
 */
private fun hasChainCycle(
    taskId: String,
    targetId: String,
    allTasks: Map<String, ScheduledTaskEntity>,
    visited: MutableSet<String> = mutableSetOf(),
): Boolean {
    if (taskId == targetId) return true
    if (taskId in visited) return false
    visited.add(taskId)
    val task = allTasks[taskId] ?: return false
    val nextIds = task.nextTaskIdsJson.toIdsList()
    for (nextId in nextIds) {
        if (hasChainCycle(nextId, targetId, allTasks, visited)) return true
    }
    return false
}

/**
 * v1.137: 链式任务配置区。
 *
 * 从候选任务列表多选后续任务,当前任务成功执行后会触发这些任务立即执行。
 */
@Composable
private fun AutomationChainSection(candidates: List<TaskIdName>, selectedIds: List<String>, onSelectionChange: (List<String>) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
        Text(
            stringResource(R.string.schedule_chain_title),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
        )
        if (candidates.isEmpty()) {
            Text(
                stringResource(R.string.schedule_chain_empty),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            candidates.forEach { candidate ->
                val selected = selectedIds.contains(candidate.id)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .toggleable(value = selected, role = Role.Switch) { checked ->
                            onSelectionChange(if (checked) selectedIds + candidate.id else selectedIds - candidate.id)
                        }
                        .heightIn(min = MusePaddings.touchTarget)
                        .padding(vertical = MuseSpacing.smTight),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MuseSwitchIndicator(checked = selected)
                    Spacer(Modifier.size(MuseSpacing.md))
                    Text(candidate.name, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

// ── 后台唤醒状态 ─────────────────────────────────────────────────────
// 定时任务「一次都没跑」时,应用自己的执行历史里不会留下任何痕迹:
// 没有唤醒 → 没有执行记录 → 用户在任务页只看到「上次执行」停在很久以前。
// 唯一能回答「系统到底有没有排这次唤醒」的就是 WorkManager 队列本身,
// 所以这里把队列原样摊开(状态 / 下次运行 / 系统停跑原因),并给一份可复制的纯文本快照。
// 只读:不注册、不取消、不重排任何任务。

/**
 * 后台唤醒状态面板。
 *
 * 数据源是 WorkManager 队列本身(见 [BackgroundWakeDiagnostics]):定时任务「一次都没跑」时,
 * 应用自己的执行历史里不会留下任何痕迹,只有这里能回答「系统到底有没有排这次唤醒」。
 */
@Composable
private fun BackgroundWakeSheet(taskId: String?, task: ScheduledTaskEntity?, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var reloadKey by remember { mutableStateOf(0) }
    val keepAlive by KeepAliveService.status.collectAsStateWithLifecycle()
    val diagnostics by produceState<WakeDiagnostics?>(initialValue = null, reloadKey, taskId) {
        value = BackgroundWakeDiagnostics.collectWithSettings(context)
    }
    MuseBottomSheet(onDismissRequest = onDismiss) {
        Text(
            text = stringResource(if (taskId == null) R.string.wake_diagnostics_title else R.string.ui107_schedule_wake_check),
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.size(MuseSpacing.xs))
        if (taskId == null) {
            Text(
                text = stringResource(R.string.wake_diagnostics_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else if (task == null) {
            Text(stringResource(R.string.ui106_schedule_task_missing), style = MaterialTheme.typography.bodyMedium)
        } else {
            Text(task.name, style = MaterialTheme.typography.titleMedium)
            Text(extraRunPlanText(task.extraRunPlan()), style = MaterialTheme.typography.bodyMedium)
            Text(ui106ScheduleRule(task), style = MaterialTheme.typography.bodySmall)
        }
        Spacer(Modifier.size(MuseSpacing.md))
        val report = diagnostics
        if (report == null) {
            Box(Modifier.fillMaxWidth().padding(vertical = MuseSpacing.xxl), contentAlignment = Alignment.Center) {
                MuseSpinner()
            }
        } else {
            WakeDiagnosticsHeader(report)
            Spacer(Modifier.size(MuseSpacing.sm))
            val entries = if (taskId == null) report.entries else report.entries.filter { it.kind == WakeWorkKind.SCHEDULED_TASK }
            if (taskId != null) {
                Text(
                    stringResource(
                        when (keepAlive) {
                            KeepAliveStatus.Stopped -> R.string.perf_keep_alive_stopped
                            KeepAliveStatus.Starting -> R.string.perf_keep_alive_starting
                            KeepAliveStatus.Running -> R.string.ui106_permissions_background_running
                            KeepAliveStatus.StartFailed -> R.string.perf_keep_alive_failed
                            KeepAliveStatus.StopFailed -> R.string.perf_keep_alive_stop_failed
                        },
                    ),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (entries.isEmpty()) {
                Text(
                    text = stringResource(R.string.wake_diagnostics_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                entries.forEachIndexed { index, entry ->
                    if (index > 0) MuseDivider(startIndent = Dp.Hairline, color = MaterialTheme.colorScheme.outlineVariant)
                    WakeEntryRow(entry)
                }
            }
            Spacer(Modifier.size(MuseSpacing.md))
            MuseCapsuleButton(
                text = stringResource(R.string.wake_diagnostics_copy),
                onClick = { copyWakeSnapshot(context, report.copy(entries = entries)) },
                leadingIcon = MuseIcons.copy,
            )
            Spacer(Modifier.size(MuseSpacing.sm))
            MuseCapsuleButton(
                text = stringResource(R.string.wake_diagnostics_refresh),
                onClick = { reloadKey++ },
                variant = IosCapsuleButtonVariant.Secondary,
                leadingIcon = MuseIcons.refresh,
            )
            Spacer(Modifier.size(MuseSpacing.mdTight))
            Text(
                text = stringResource(R.string.wake_diagnostics_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** 顶部环境事实:总控开关、电池优化豁免、WorkManager 是否可用。 */
@Composable
private fun WakeDiagnosticsHeader(report: WakeDiagnostics) {
    val statusColors = MaterialTheme.statusColors
    Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.removeDotPadding)) {
        val masterState = when (report.backgroundWorkEnabled) {
            true -> stringResource(R.string.wake_diagnostics_total_control_on)
            false -> stringResource(R.string.wake_diagnostics_total_control_off)
            null -> stringResource(R.string.wake_diagnostics_total_control_unknown)
        }
        Text(
            text = stringResource(R.string.wake_diagnostics_total_control, masterState),
            style = MaterialTheme.typography.bodySmall,
            color = if (report.backgroundWorkEnabled == false) {
                statusColors.warning
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
        )
        Text(
            text = stringResource(
                R.string.wake_diagnostics_battery,
                stringResource(
                    when (report.batteryOptimizationExempt) {
                        true -> R.string.wake_diagnostics_granted
                        false -> R.string.wake_diagnostics_denied
                        null -> R.string.wake_diagnostics_total_control_unknown
                    },
                ),
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        report.error?.let { message ->
            Text(
                text = stringResource(R.string.wake_diagnostics_read_failed, message),
                style = MaterialTheme.typography.bodySmall,
                color = statusColors.error,
            )
        }
    }
}

/** 单条任务:类型 + 状态 + 下次运行 + 重试次数 + 系统停跑原因。 */
@Composable
private fun WakeEntryRow(entry: WakeWorkEntry) {
    val statusColors = MaterialTheme.statusColors
    Column(
        modifier = Modifier.fillMaxWidth().padding(vertical = MuseSpacing.sm),
        verticalArrangement = Arrangement.spacedBy(MusePaddings.removeDotPadding),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = wakeKindLabel(entry.kind),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = wakeStateLabel(entry.state),
                style = MaterialTheme.typography.labelMedium,
                color = wakeStateColor(entry.state, statusColors),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        // 原始队列名保留：它是 adb / 系统日志里能直接搜到的写法，
        // 支持排查时用户要复制的就是这一串
        Text(
            text = entry.uniqueName,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = wakeNextRunLabel(entry),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        val extras = buildList {
            if (entry.runAttemptCount > 0) add(stringResource(R.string.wake_diagnostics_attempts, entry.runAttemptCount))
            if (entry.historyCount > 1) add(stringResource(R.string.wake_diagnostics_history, entry.historyCount - 1))
            if (entry.constrained) add(stringResource(R.string.wake_diagnostics_constrained))
        }
        Text(
            text = extras.joinToString(" · "),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (entry.stopReason != WakeStopReason.NOT_STOPPED) {
            Text(
                text = stringResource(
                    R.string.wake_diagnostics_stop_reason,
                    wakeStopReasonLabel(entry.stopReason),
                ),
                style = MaterialTheme.typography.bodySmall,
                color = if (entry.stopReason.isExternalLimit) {
                    statusColors.warning
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
        }
    }
}

@Composable
private fun wakeKindLabel(kind: WakeWorkKind): String = when (kind) {
    WakeWorkKind.SCHEDULED_TASK -> stringResource(R.string.wake_kind_scheduled_task)
    WakeWorkKind.PROACTIVE -> stringResource(R.string.wake_kind_proactive)
    WakeWorkKind.DAILY_SUMMARY -> stringResource(R.string.wake_kind_daily_summary)
    WakeWorkKind.CLOUD_BACKUP -> stringResource(R.string.wake_kind_cloud_backup)
    WakeWorkKind.AUTO_BACKUP -> stringResource(R.string.wake_kind_auto_backup)
    WakeWorkKind.STATS_CACHE -> stringResource(R.string.wake_kind_stats_cache)
}

@Composable
private fun wakeStateLabel(state: WakeState): String = when (state) {
    WakeState.ENQUEUED -> stringResource(R.string.wake_state_enqueued)
    WakeState.RUNNING -> stringResource(R.string.wake_state_running)
    WakeState.BLOCKED -> stringResource(R.string.wake_state_blocked)
    WakeState.SUCCEEDED -> stringResource(R.string.wake_state_succeeded)
    WakeState.FAILED -> stringResource(R.string.wake_state_failed)
    WakeState.CANCELLED -> stringResource(R.string.wake_state_cancelled)
    WakeState.NOT_REGISTERED -> stringResource(R.string.wake_state_not_registered)
    WakeState.UNKNOWN -> stringResource(R.string.wake_state_unknown)
}

@Composable
private fun wakeStopReasonLabel(reason: WakeStopReason): String = when (reason) {
    WakeStopReason.NOT_STOPPED -> stringResource(R.string.wake_stop_not_stopped)
    WakeStopReason.UNKNOWN -> stringResource(R.string.wake_stop_unknown)
    WakeStopReason.CANCELLED_BY_APP -> stringResource(R.string.wake_stop_cancelled_by_app)
    WakeStopReason.PREEMPT -> stringResource(R.string.wake_stop_preempt)
    WakeStopReason.TIMEOUT -> stringResource(R.string.wake_stop_timeout)
    WakeStopReason.DEVICE_STATE -> stringResource(R.string.wake_stop_device_state)
    WakeStopReason.CONSTRAINT_BATTERY -> stringResource(R.string.wake_stop_battery)
    WakeStopReason.CONSTRAINT_CHARGING -> stringResource(R.string.wake_stop_charging)
    WakeStopReason.CONSTRAINT_NETWORK -> stringResource(R.string.wake_stop_network)
    WakeStopReason.DEVICE_IDLE -> stringResource(R.string.wake_stop_device_idle)
    WakeStopReason.CONSTRAINT_STORAGE -> stringResource(R.string.wake_stop_storage)
    WakeStopReason.QUOTA -> stringResource(R.string.wake_stop_quota)
    WakeStopReason.BACKGROUND_RESTRICTION -> stringResource(R.string.wake_stop_background_restriction)
    WakeStopReason.APP_STANDBY -> stringResource(R.string.wake_stop_app_standby)
    WakeStopReason.USER -> stringResource(R.string.wake_stop_user)
    WakeStopReason.SYSTEM_PROCESSING -> stringResource(R.string.wake_stop_system_processing)
    WakeStopReason.ESTIMATED_APP_LAUNCH_TIME_CHANGED -> stringResource(R.string.wake_stop_launch_time)
}

private fun wakeStateColor(state: WakeState, colors: MuseStatusColors): Color = when (state) {
    WakeState.ENQUEUED -> colors.info
    WakeState.RUNNING -> colors.success
    WakeState.BLOCKED -> colors.warning
    WakeState.SUCCEEDED -> colors.success
    WakeState.FAILED -> colors.error
    WakeState.CANCELLED -> colors.neutral
    WakeState.NOT_REGISTERED -> colors.error
    WakeState.UNKNOWN -> colors.neutral
}

/** 面板里给用户看的本地时间;快照里的时间由 [BackgroundWakeDiagnostics.formatSnapshot] 固定格式输出。 */
private fun formatWakeTime(millis: Long?): String? = millis?.let { at ->
    MuseDateFormats.format(MuseDateFormats.DATE_TIME_FULL, at)
}

/**
 * 「下次运行」那一行。
 *
 * WorkManager 在任务被推迟（约束未满足、Doze、应用待机）时会把 `nextScheduleTimeMillis`
 * 一直冻在原定的那个时刻，于是界面会把几个小时前的时间当成「下次运行」显示出来。
 * 过去的时间必须换个说法：已经到点了，正在等系统把它捞起来。
 */
@Composable
private fun wakeNextRunLabel(entry: WakeWorkEntry): String {
    val at = entry.nextRunAtMillis
        ?: return stringResource(R.string.wake_diagnostics_next_run, stringResource(R.string.wake_diagnostics_next_run_none))
    val formatted = formatWakeTime(at) ?: return stringResource(R.string.wake_diagnostics_next_run, at.toString())
    // 60s 容差：刚好到点的那一瞬间不算「已过期」，避免文案在两行之间抖动。
    val overdue = entry.state == WakeState.ENQUEUED && at < System.currentTimeMillis() - 60_000L
    return if (overdue) {
        val template = if (entry.constrained) {
            R.string.wake_diagnostics_next_run_overdue_constrained
        } else {
            R.string.wake_diagnostics_next_run_overdue
        }
        stringResource(template, formatted)
    } else {
        stringResource(R.string.wake_diagnostics_next_run, formatted)
    }
}

private fun copyWakeSnapshot(context: Context, report: WakeDiagnostics) {
    val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return
    clipboard.setPrimaryClip(
        ClipData.newPlainText("Mulin Wake Snapshot", BackgroundWakeDiagnostics.formatSnapshot(report)),
    )
    MuseToast.show(context.getString(R.string.wake_diagnostics_copied))
}

@Composable
private fun DailyScheduleTimeRows(times: List<LocalTime>, onTimesChanged: (List<LocalTime>) -> Unit) {
    val context = LocalContext.current
    val localizedResources = LocalResources.current
    val editTime = { existing: LocalTime? ->
        context.findActivity()?.let { activity ->
            val initial = existing ?: LocalTime.now()
            TimePickerDialog(
                activity,
                { _, hour, minute ->
                    val selected = LocalTime.of(hour, minute)
                    if (selected != existing && selected in times) {
                        MuseToast.show(localizedResources.getString(R.string.schedule_time_duplicate))
                    } else {
                        onTimesChanged(times.filterNot { it == existing } + selected)
                    }
                },
                initial.hour,
                initial.minute,
                android.text.format.DateFormat.is24HourFormat(activity),
            ).show()
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
        times.forEach { time ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                MuseCapsuleButton(
                    text = time.toString(),
                    onClick = { editTime(time) },
                    variant = IosCapsuleButtonVariant.Secondary,
                    fillWidth = false,
                    size = MuseButtonSize.Compact,
                )
                MuseTactileButton(
                    icon = MuseIcons.x,
                    onClick = { onTimesChanged(times - time) },
                    contentDescription = stringResource(R.string.schedule_time_remove, time.toString()),
                )
            }
        }
        MuseCapsuleButton(
            text = stringResource(R.string.schedule_time_add),
            onClick = { editTime(null) },
            variant = IosCapsuleButtonVariant.Text,
            fillWidth = false,
            size = MuseButtonSize.Compact,
        )
    }
}

/**
 * 定点时间选择行：weekly 写 cronExpr，once 写绝对时刻。
 *
 * 原来只有"自定义 cron"一条路能设时间，普通用户想"每天早上 8 点提醒"就卡死在这里。
 */
@Composable
private fun ScheduleTimeRow(
    interval: String,
    cronExpr: String,
    onceAt: Long,
    onDailyTime: (Int, Int) -> Unit,
    weeklyAnchor: Long?,
    onWeeklyTime: (Int, Int, String) -> Unit,
    onOnceAt: (Long) -> Unit,
) {
    val context = LocalContext.current
    val timeFmt = remember { SimpleDateFormat(MuseDateFormats.TIME_SHORT, Locale.getDefault()) }
    val fullFmt = remember { MuseDateFormats.dateTimeShort() }
    val label = when (interval) {
        "weekly" -> stringResource(R.string.schedule_time_weekly)
        "once" -> stringResource(R.string.schedule_time_once)
        else -> stringResource(R.string.schedule_time_daily)
    }
    val unset = stringResource(R.string.schedule_time_unset)
    val value = when {
        interval == "once" -> if (onceAt > 0L) fullFmt.format(Date(onceAt)) else unset
        interval == "weekly" -> describeCron(cronExpr, context.resources) ?: cronTimeText(cronExpr, timeFmt) ?: unset
        else -> cronTimeText(cronExpr, timeFmt) ?: unset
    }
    Surface(
        shape = MuseShapes.small,
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = MusePaddings.touchTarget)
            .clickable(role = Role.Button) {
                // 原生日期/时间对话框必须有 Activity 的窗口 token（见笔记提醒同类崩溃）
                val activity = context.findActivity() ?: return@clickable
                val now = Calendar.getInstance()
                val initial = if (interval == "once") onceAt.takeIf { it > 0 && !ScheduledTaskRunner.isPlaceholderNextRun(it) }
                    else weeklyAnchor?.takeIf { it > 0 && !ScheduledTaskRunner.isPlaceholderNextRun(it) }
                val pickerTime = Calendar.getInstance().apply { if (initial != null) timeInMillis = initial }
                val is24Hour = android.text.format.DateFormat.is24HourFormat(activity)
                if (interval == "once") {
                    DatePickerDialog(
                        activity,
                        { _, year, month, day ->
                            TimePickerDialog(
                                activity,
                                { _, hour, minute ->
                                    val cal = Calendar.getInstance().apply {
                                        set(year, month, day, hour, minute, 0)
                                        set(Calendar.MILLISECOND, 0)
                                    }
                                    onOnceAt(cal.timeInMillis)
                                },
                                pickerTime.get(Calendar.HOUR_OF_DAY),
                                pickerTime.get(Calendar.MINUTE),
                                is24Hour,
                            ).show()
                        },
                        pickerTime.get(Calendar.YEAR),
                        pickerTime.get(Calendar.MONTH),
                        pickerTime.get(Calendar.DAY_OF_MONTH),
                    ).show()
                } else {
                    TimePickerDialog(
                        activity,
                        { _, hour, minute ->
                            if (interval == "weekly") {
                                val anchor = weeklyAnchor?.takeIf { it > 0 && !ScheduledTaskRunner.isPlaceholderNextRun(it) }
                                val weekday = Calendar.getInstance().apply {
                                    timeInMillis = anchor ?: now.timeInMillis
                                }.get(Calendar.DAY_OF_WEEK) - 1
                                onWeeklyTime(hour, minute, ScheduleInput.weeklyDay(cronExpr, weekday))
                            } else {
                                onDailyTime(hour, minute)
                            }
                        },
                        pickerTime.get(Calendar.HOUR_OF_DAY),
                        pickerTime.get(Calendar.MINUTE),
                        is24Hour,
                    ).show()
                }
            },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = MuseSpacing.md, vertical = MuseSpacing.mdTight),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = value,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

/** 把写好的 cron 读回成「08:00」这样的时刻；表达式坏掉或永不匹配时返回 null，界面回落到「点选时间」。 */
private fun cronTimeText(cronExpr: String, fmt: SimpleDateFormat): String? {
    if (cronExpr.isBlank()) return null
    val next = runCatching { CronExpression.parse(cronExpr.trim()).nextRunAfter(System.currentTimeMillis()) }
        .getOrNull()
        ?.takeIf { it > 0L && !ScheduledTaskRunner.isPlaceholderNextRun(it) }
        ?: return null
    return fmt.format(Date(next))
}
