package io.zer0.muse.ui.schedule

import android.text.format.DateFormat
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import io.zer0.muse.R
import io.zer0.muse.data.schedule.ScheduledTaskEntity
import io.zer0.muse.schedule.ScheduledTaskRunner
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCalendarGrid
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.state.MuseEmptyState
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.common.surface.MuseDivider
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.accentColors
import io.zer0.muse.ui.theme.largeCard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import io.zer0.muse.data.primaryLocale

@Composable
internal fun Ui106ScheduleAgenda(
    tasks: List<ScheduledTaskEntity>,
    runningTaskIds: Set<String>,
    now: Long,
    listState: LazyListState,
    assistantName: @Composable (ScheduledTaskEntity) -> String,
    rule: @Composable (ScheduledTaskEntity) -> String,
    onOpen: (ScheduledTaskEntity) -> Unit,
    onCreate: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val planned = remember(tasks, runningTaskIds) {
        tasks.mapNotNull { task ->
            if (task.id in runningTaskIds) return@mapNotNull null
            (task.extraRunPlan() as? ScheduleExtraRunPlan.Planned)?.let { Ui106ScheduleSlot(task, it.at) }
        }.sortedBy { it.at }
    }
    val next = planned.firstOrNull()
    val order = planned.mapIndexed { index, slot -> slot.task.id to index }.toMap()
    val active = tasks.filter { it.enabled && it.id != next?.task?.id }.sortedWith(
        compareBy<ScheduledTaskEntity> { it.id !in runningTaskIds && it.extraRunPlan() != ScheduleExtraRunPlan.Running }
            .thenBy { order[it.id] ?: Int.MAX_VALUE },
    )
    val paused = tasks.filterNot { it.enabled }
    LazyColumn(
        state = listState,
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = MusePaddings.screen, vertical = MuseSpacing.lg),
    ) {
        if (tasks.isEmpty()) {
            item {
                MuseEmptyState(
                    icon = MuseIcons.clock,
                    title = stringResource(R.string.schedule_empty_title),
                    actionText = stringResource(R.string.schedule_new_task),
                    onAction = onCreate,
                )
            }
        }
        if (next != null) {
            item("next") {
                Ui106ScheduleNext(next, assistantName(next.task), rule(next.task), next.at <= now) { onOpen(next.task) }
            }
        }
        if (active.isNotEmpty()) item("active") { Ui106ScheduleSection(stringResource(R.string.drawer_schedule_active)) }
        items(active, key = { "task:${it.id}" }) { task ->
            val plan = task.extraRunPlan()
            val status = when {
                task.id in runningTaskIds || plan == ScheduleExtraRunPlan.Running -> stringResource(R.string.schedule_status_running)
                plan is ScheduleExtraRunPlan.Planned -> ui106ScheduleDateTime(plan.at)
                else -> stringResource(R.string.schedule_no_next_run)
            }
            Ui106ScheduleTaskRow(task.name, assistantName(task), status) { onOpen(task) }
        }
        if (paused.isNotEmpty()) item("paused") { Ui106ScheduleSection(stringResource(R.string.schedule_status_paused)) }
        items(paused, key = { "task:${it.id}" }) { task ->
            val status = if (task.id in runningTaskIds) stringResource(R.string.schedule_status_running) else rule(task)
            Ui106ScheduleTaskRow(task.name, assistantName(task), status) { onOpen(task) }
        }
    }
}

@Composable
private fun Ui106ScheduleNext(slot: Ui106ScheduleSlot, assistant: String, rule: String, due: Boolean, onOpen: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onOpen,
        shape = MuseShapes.largeCard,
        color = colors.surface,
        border = BorderStroke(MuseBorderWidth.hairline, colors.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(MuseSpacing.lg), verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(MuseIcons.clock, null, tint = MaterialTheme.accentColors.accent, modifier = Modifier.size(MuseIconSizes.iconSmall))
                Text(
                    stringResource(if (due) R.string.ui106_schedule_due else R.string.ui106_schedule_next),
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.weight(1f),
                )
                Icon(MuseIcons.chevronRight, null, tint = colors.onSurfaceVariant, modifier = Modifier.size(MuseIconSizes.iconSmall))
            }
            Text(ui106ScheduleDateTime(slot.at), style = MaterialTheme.typography.headlineMedium)
            Text(slot.task.name, style = MaterialTheme.typography.titleLarge)
            Text(assistant, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            Text(rule, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
    }
}

@Composable
internal fun Ui106ScheduleSection(title: String, modifier: Modifier = Modifier) {
    Text(
        title,
        modifier = modifier.fillMaxWidth().padding(top = MuseSpacing.lg, bottom = MuseSpacing.sm).semantics { heading() },
        style = MaterialTheme.typography.titleMedium,
    )
}

@Composable
private fun Ui106ScheduleTaskRow(title: String, assistant: String, status: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = MusePaddings.touchTarget)
            .clip(MuseShapes.small).clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = MuseSpacing.md, horizontal = MuseSpacing.xs),
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(assistant, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(status, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Icon(
            MuseIcons.chevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(MuseIconSizes.iconSmall),
        )
    }
    MuseDivider(startIndent = MuseSpacing.xs)
}

private data class Ui106ScheduleSlot(val task: ScheduledTaskEntity, val at: Long)

@Composable
internal fun Ui106ScheduleCalendar(
    tasks: List<ScheduledTaskEntity>,
    date: LocalDate,
    today: LocalDate,
    listState: LazyListState,
    assistantName: @Composable (ScheduledTaskEntity) -> String,
    onDateChange: (LocalDate) -> Unit,
    onMonthStep: (Long) -> Unit,
    onOpen: (ScheduledTaskEntity) -> Unit,
    modifier: Modifier = Modifier,
) {
    val locale = LocalResources.current.primaryLocale()
    val month = YearMonth.from(date)
    val zone = ZoneId.systemDefault()
    val previousMonthFocus = remember { FocusRequester() }
    val slots by produceState<Map<LocalDate, List<Ui106ScheduleSlot>>?>(null, month, tasks, today, zone) {
        value = null
        value = withContext(Dispatchers.Default) { ui106ScheduleMonth(tasks, month, today, zone) }
    }
    LazyColumn(
        state = listState,
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = MusePaddings.screen, vertical = MuseSpacing.lg),
    ) {
        item("month") {
            Ui106ScheduleMonthGrid(date, today, locale, slots.orEmpty().keys, onDateChange, onMonthStep, previousMonthFocus)
            if (date != today) {
                var todayFocused by remember { mutableStateOf(false) }
                MuseCapsuleButton(
                    text = stringResource(R.string.ui106_schedule_today),
                    onClick = {
                        if (todayFocused) previousMonthFocus.requestFocus()
                        onDateChange(today)
                    },
                    modifier = Modifier.onFocusChanged { todayFocused = it.isFocused },
                    variant = IosCapsuleButtonVariant.Text,
                    fillWidth = false,
                )
            }
        }
        item("date") { Ui106ScheduleSection(ui106ScheduleDate(date, locale, "MMMMEEEEd")) }
        val day = slots?.get(date).orEmpty()
        if (slots == null) {
            item("loading") { MuseSpinner() }
        } else if (day.isEmpty()) {
            item("empty") {
                Text(
                    stringResource(R.string.ui106_schedule_no_day_tasks),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        items(day, key = { it.task.id }) { slot ->
            Ui106ScheduleTaskRow(slot.task.name, assistantName(slot.task), DateFormat.getTimeFormat(LocalContext.current).format(java.util.Date(slot.at))) { onOpen(slot.task) }
        }
    }
}

@Composable
private fun Ui106ScheduleMonthGrid(
    date: LocalDate,
    today: LocalDate,
    locale: Locale,
    planned: Set<LocalDate>,
    onDateChange: (LocalDate) -> Unit,
    onMonthStep: (Long) -> Unit,
    previousMonthFocus: FocusRequester,
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = MuseShapes.largeCard,
        border = BorderStroke(MuseBorderWidth.hairline, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(vertical = MuseSpacing.sm)) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = MuseSpacing.xs),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MuseTactileButton(
                    icon = MuseIcons.chevronLeft,
                    onClick = { onMonthStep(-1) },
                    modifier = Modifier.focusRequester(previousMonthFocus),
                    contentDescription = stringResource(R.string.ui106_schedule_previous_month),
                )
                Text(
                    ui106ScheduleDate(date, locale, "yMMMM"),
                    style = MaterialTheme.typography.titleMedium,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f).semantics { heading() },
                )
                MuseTactileButton(MuseIcons.chevronRight, { onMonthStep(1) },
                    contentDescription = stringResource(R.string.ui106_schedule_next_month))
            }
            MuseCalendarGrid(
                month = YearMonth.from(date),
                selection = date,
                today = today,
                planned = planned,
                onDateChange = onDateChange,
            )
        }
    }
}

private suspend fun ui106ScheduleMonth(
    tasks: List<ScheduledTaskEntity>,
    month: YearMonth,
    today: LocalDate,
    zone: ZoneId,
): Map<LocalDate, List<Ui106ScheduleSlot>> {
    val days = (1..month.lengthOfMonth()).map(month::atDay)
    val starts = (days + days.last().plusDays(1)).map { it.atStartOfDay(zone).toInstant().toEpochMilli() }
    val planned = mutableMapOf<LocalDate, MutableList<Ui106ScheduleSlot>>()
    for (task in tasks) {
        val plan = task.extraRunPlan() as? ScheduleExtraRunPlan.Planned ?: continue
        var next = plan.at
        val period = if (task.cronExpr.isBlank() && task.interval != "once") {
            ScheduledTaskRunner.computeNextRun(task.interval, "", 0L)
        } else {
            0L
        }
        for ((index, day) in days.withIndex()) {
            currentCoroutineContext().ensureActive()
            val start = starts[index]
            val end = starts[index + 1]
            if (day < today && plan.at !in start until end) continue
            if (next < start) {
                next = when {
                    task.interval == "once" -> break
                    period > 0 -> {
                        // Keep the saved phase beyond the scheduler's catch-up window.
                        val remainder = (start - plan.at) % period
                        start + (period - remainder) % period
                    }
                    else -> ScheduledTaskRunner.computeNextRun(task.interval, task.cronExpr, start - 1)
                }
            }
            if (next <= 0 || ScheduledTaskRunner.isPlaceholderNextRun(next)) break
            if (next in start until end) planned.getOrPut(day) { mutableListOf() }.add(Ui106ScheduleSlot(task, next))
        }
    }
    return planned.mapValues { (_, slots) -> slots.sortedBy { it.at } }
}

private fun ui106ScheduleDate(date: LocalDate, locale: Locale, skeleton: String): String =
    date.format(DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, skeleton), locale))

@Composable
internal fun ui106ScheduleDateTime(at: Long): String {
    val locale = LocalResources.current.primaryLocale()
    val date = Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).toLocalDate()
    val formatted = ui106ScheduleDate(date, locale, "MMMEd")
    val time = DateFormat.getTimeFormat(LocalContext.current).format(java.util.Date(at))
    return stringResource(R.string.ui106_schedule_date_time, formatted, time)
}
