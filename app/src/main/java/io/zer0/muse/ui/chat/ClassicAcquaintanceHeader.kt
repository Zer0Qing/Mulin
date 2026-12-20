package io.zer0.muse.ui.chat

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.text.format.DateFormat
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.Logger
import io.zer0.material3.MuseDropdownAnchor
import io.zer0.material3.MuseDropdownMenu
import io.zer0.material3.MuseDropdownOption
import io.zer0.muse.R
import io.zer0.muse.data.AcquaintanceDatesStore
import io.zer0.muse.data.AcquaintanceOwner
import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.acquaintanceDays
import io.zer0.muse.data.museSettingsDataStore
import io.zer0.muse.data.resolveAcquaintanceDate
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCalendarGrid
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.IOException
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import io.zer0.muse.data.primaryLocale

@Composable
internal fun useMuseClassicHeader(settings: SettingsRepository?): Boolean {
    val preferences = settings?.chatPreferencesFlow ?: return false
    val selected by preferences.collectAsStateWithLifecycle(initialValue = ChatPreferences())
    return selected.useClassicConversationHeader
}

internal data class AcquaintanceHeader(val duration: String?, val editAction: ChatMoreRow.Editor)

@Composable
internal fun classicAcquaintanceHeader(owner: AcquaintanceOwner, createdAtMillis: Long?): AcquaintanceHeader = key(owner) {
    val context = LocalContext.current.applicationContext
    val store = remember(context) { AcquaintanceDatesStore(context.museSettingsDataStore) }
    val flow = remember(store, owner) { store.observe(owner) }
    val override by flow.collectAsStateWithLifecycle(initialValue = null)
    val day = currentAcquaintanceDay()
    val start = resolveAcquaintanceDate(override, createdAtMillis, day.date, day.zone)
    val days = start?.let { acquaintanceDays(it, day.date) }
    val group = owner.kind == AcquaintanceOwner.Kind.GROUP
    val title = stringResource(if (group) R.string.chat_group_start_date else R.string.chat_acquaintance_date)
    val duration = when (days) {
        null -> null
        0 -> stringResource(if (group) R.string.chat_group_days_zero else R.string.chat_companion_days_zero)
        else -> pluralStringResource(if (group) R.plurals.chat_group_days else R.plurals.chat_companion_days, days, days)
    }
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val edit = ChatMoreRow.Editor(owner.preferenceName, MuseIcons.calendar, title) { close ->
        AcquaintanceDatePicker(title, start ?: day.date, day, override != null, close) { selected ->
            close()
            scope.launch {
                try {
                    if (!store.save(owner, selected)) {
                        MuseToast.show(resources.getString(R.string.chat_acquaintance_future_date))
                    }
                } catch (error: IOException) {
                    Logger.w("AcquaintanceDates", "Could not save the date", error)
                    MuseToast.show(resources.getString(R.string.common_save_failed))
                }
            }
        }
    }
    AcquaintanceHeader(duration, edit)
}

private data class AcquaintanceDay(val date: LocalDate, val zone: ZoneId) {
    companion object {
        fun now(): AcquaintanceDay = ZonedDateTime.now().let { AcquaintanceDay(it.toLocalDate(), it.zone) }
    }
}

@Composable
private fun currentAcquaintanceDay(): AcquaintanceDay {
    val context = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var day by remember { mutableStateOf(AcquaintanceDay.now()) }
    var clockRevision by remember { mutableIntStateOf(0) }
    DisposableEffect(context, lifecycle) {
        fun syncClock() {
            day = AcquaintanceDay.now()
            clockRevision++
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                syncClock()
            }
        }
        val clockChanges = IntentFilter().apply {
            addAction(Intent.ACTION_DATE_CHANGED)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) syncClock()
        }
        ContextCompat.registerReceiver(context, receiver, clockChanges, ContextCompat.RECEIVER_NOT_EXPORTED)
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            context.unregisterReceiver(receiver)
        }
    }
    LaunchedEffect(day, clockRevision) {
        val nextMidnight = day.date.plusDays(1).atStartOfDay(day.zone).toInstant().toEpochMilli()
        delay((nextMidnight - System.currentTimeMillis()).coerceAtLeast(1L))
        day = AcquaintanceDay.now()
    }
    return day
}

@Composable
private fun AcquaintanceDatePicker(
    title: String,
    initialSelection: LocalDate,
    day: AcquaintanceDay,
    canReset: Boolean,
    onDismiss: () -> Unit,
    onSave: (LocalDate?) -> Unit,
) {
    val today = day.date
    val locale = LocalResources.current.primaryLocale()
    var selectedDay by rememberSaveable { mutableStateOf(initialSelection.toEpochDay()) }
    val selection = LocalDate.ofEpochDay(selectedDay).coerceAtMost(today)
    var visible by rememberSaveable { mutableStateOf(YearMonth.from(selection)) }
    val lastMonth = YearMonth.from(today)
    val month = visible.coerceAtMost(lastMonth)
    val firstYear = minOf(1900, initialSelection.year)
    val firstMonth = YearMonth.of(firstYear, 1)
    val yearFormat = remember(locale) { DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, "y"), locale) }
    val monthFormat = remember(locale) { DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, "MMM"), locale) }
    Text(title, style = MaterialTheme.typography.titleLarge)
    Column {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            MuseTactileButton(
                icon = MuseIcons.chevronLeft,
                onClick = {
                    val current = visible.coerceAtMost(lastMonth)
                    if (current > firstMonth) visible = current.minusMonths(1)
                },
                enabled = month > firstMonth,
                contentDescription = stringResource(R.string.ui106_schedule_previous_month),
            )
            Row(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CalendarSelector(
                    value = month.year,
                    options = today.year downTo firstYear,
                    label = { year -> YearMonth.of(year, 1).format(yearFormat) },
                    onSelect = { visible = month.withYear(it).coerceAtMost(lastMonth) },
                )
                CalendarSelector(
                    value = month.monthValue,
                    options = 1..(if (month.year == today.year) today.monthValue else 12),
                    label = { number -> month.withMonth(number).format(monthFormat) },
                    onSelect = { visible = month.withMonth(it) },
                )
            }
            MuseTactileButton(
                icon = MuseIcons.chevronRight,
                onClick = {
                    if (visible < lastMonth) visible = visible.plusMonths(1)
                },
                enabled = month < lastMonth,
                contentDescription = stringResource(R.string.ui106_schedule_next_month),
            )
        }
        MuseCalendarGrid(
            month = month,
            selection = selection,
            today = today,
            latest = today,
            onDateChange = { selectedDay = it.toEpochDay() },
        )
    }
    if (canReset) {
        MuseCapsuleButton(
            text = stringResource(R.string.chat_acquaintance_reset_date),
            onClick = { onSave(null) },
            variant = IosCapsuleButtonVariant.Text,
            labelMaxLines = 2,
        )
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
        MuseCapsuleButton(
            text = stringResource(R.string.common_cancel),
            onClick = onDismiss,
            modifier = Modifier.weight(1f),
            variant = IosCapsuleButtonVariant.Secondary,
        )
        MuseCapsuleButton(
            text = stringResource(R.string.common_confirm),
            onClick = { onSave(selection) },
            enabled = YearMonth.from(selection) == month,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun CalendarSelector(
    value: Int,
    options: IntProgression,
    label: (Int) -> String,
    onSelect: (Int) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    MuseDropdownAnchor(onOpen = { expanded = true }) { open ->
        Row(
            modifier = Modifier.clip(MuseShapes.medium)
                .clickable(role = Role.Button, onClick = open)
                .heightIn(min = MusePaddings.touchTarget)
                .padding(horizontal = MuseSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
        ) {
            Text(
                label(value),
                modifier = Modifier.weight(1f, fill = false),
                style = MaterialTheme.typography.titleMedium,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Icon(
                if (expanded) MuseIcons.chevronUp else MuseIcons.chevronDown,
                contentDescription = null,
                modifier = Modifier.size(MuseIconSizes.iconSmall),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        MuseDropdownMenu(expanded, onDismissRequest = { expanded = false }) {
            for (option in options) {
                MuseDropdownOption(
                    text = { Text(label(option)) },
                    selected = option == value,
                    onClick = {
                        expanded = false
                        onSelect(option)
                    },
                )
            }
        }
    }
}
