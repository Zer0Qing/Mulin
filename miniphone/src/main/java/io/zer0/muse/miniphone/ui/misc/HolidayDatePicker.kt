package io.zer0.muse.miniphone.ui.misc

import android.text.format.DateFormat
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.zer0.material3.MuseDropdownAnchor
import io.zer0.material3.MuseDropdownMenu
import io.zer0.material3.MuseDropdownOption
import io.zer0.muse.miniphone.R
import io.zer0.muse.miniphone.ui.icons.MiniPhoneIcons
import io.zer0.muse.miniphone.ui.misc.MiniPhoneMiscTags.Holiday
import io.zer0.muse.miniphone.ui.theme.MiniPhoneTheme
import java.text.NumberFormat
import java.time.LocalDate
import java.time.Month
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.time.temporal.WeekFields
import java.util.Locale

private const val DAYS_PER_WEEK = 7
private const val MAX_HOLIDAY_YEAR = 9999
private const val YEARS_PER_RANGE = 100

internal fun holidayDateFormatter(locale: Locale, once: Boolean, withWeekday: Boolean = false): DateTimeFormatter {
    val skeleton = when {
        !once -> "MMMMd"
        withWeekday -> "yMMMMEEEEd"
        else -> "yMMMMd"
    }
    return DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, skeleton), locale)
}

@Composable
internal fun HolidayDatePicker(
    once: Boolean,
    initial: LocalDate,
    onDismiss: () -> Unit,
    onConfirm: (LocalDate) -> Unit,
) {
    var draftDay by rememberSaveable(initial) { mutableStateOf(initial.toEpochDay()) }
    val selected = LocalDate.ofEpochDay(draftDay)
    val dimens = MiniPhoneTheme.dimens
    val colors = MiniPhoneTheme.colors
    val gap = dimens.pageMargin / 2
    val locale = LocalResources.current.configuration.locales[0]
    val numbers = remember(locale) { NumberFormat.getIntegerInstance(locale).apply { isGroupingUsed = false } }
    val monthNames = remember(locale) { Month.values().map { it.getDisplayName(TextStyle.FULL_STANDALONE, locale) } }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            color = colors.surface,
            shape = RoundedCornerShape(dimens.settingsCardRadius),
            modifier = Modifier.padding(dimens.pageMargin)
                .widthIn(max = dimens.pageHeaderHeight * (DAYS_PER_WEEK + 1))
                .fillMaxWidth()
                .testTag(Holiday.PICKER),
        ) {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()).padding(horizontal = gap, vertical = dimens.pageMargin),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(gap),
            ) {
                Text(
                    text = stringResource(R.string.mp_holiday_select_date),
                    color = colors.textPrimary,
                    style = MiniPhoneTheme.typography.title,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.semantics { heading() },
                )
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = gap),
                    horizontalArrangement = Arrangement.spacedBy(gap),
                ) {
                    if (once) {
                        HolidayYearDropdown(selected.year, numbers, Modifier.weight(1f)) {
                            draftDay = selected.withYear(it).toEpochDay()
                        }
                    }
                    HolidayPickerDropdown(
                        label = stringResource(R.string.mp_holiday_picker_month),
                        value = monthNames[selected.monthValue - 1],
                        tag = Holiday.PICKER_MONTH,
                        modifier = Modifier.weight(1f),
                        initialFocus = !once,
                    ) { dismiss ->
                        monthNames.forEachIndexed { index, month ->
                            val monthNumber = index + 1
                            MuseDropdownOption(
                                text = { Text(month, modifier = Modifier.testTag(Holiday.month(monthNumber))) },
                                selected = selected.monthValue == monthNumber,
                                onClick = {
                                    draftDay = selected.withMonth(monthNumber).toEpochDay()
                                    dismiss()
                                },
                            )
                        }
                    }
                }
                HolidayMonthGrid(selected, once, locale, numbers) { draftDay = it.toEpochDay() }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                    FilledTonalButton(
                        onClick = onDismiss,
                        modifier = Modifier.weight(1f).heightIn(min = dimens.pageHeaderHeight).testTag(Holiday.PICKER_CANCEL),
                    ) { Text(stringResource(R.string.mp_cancel), textAlign = TextAlign.Center) }
                    Button(
                        onClick = { onConfirm(selected) },
                        modifier = Modifier.weight(1f).heightIn(min = dimens.pageHeaderHeight).testTag(Holiday.PICKER_CONFIRM),
                    ) { Text(stringResource(R.string.mp_holiday_picker_confirm), textAlign = TextAlign.Center) }
                }
            }
        }
    }
}

@Composable
private fun HolidayYearDropdown(year: Int, numbers: NumberFormat, modifier: Modifier, onYear: (Int) -> Unit) {
    var firstYear by remember(year) { mutableStateOf(year / YEARS_PER_RANGE * YEARS_PER_RANGE) }
    var chooseRange by remember { mutableStateOf(false) }
    HolidayPickerDropdown(
        label = stringResource(R.string.mp_holiday_picker_year),
        value = numbers.format(year),
        tag = Holiday.PICKER_YEAR,
        modifier = modifier,
        initialFocus = true,
        menuKey = if (chooseRange) -1 else firstYear,
        onClose = {
            chooseRange = false
            firstYear = year / YEARS_PER_RANGE * YEARS_PER_RANGE
        },
    ) { dismiss ->
        if (chooseRange) {
            (0..MAX_HOLIDAY_YEAR step YEARS_PER_RANGE).forEach { start ->
                val first = numbers.format(start.coerceAtLeast(1))
                val last = numbers.format(start + YEARS_PER_RANGE - 1)
                MuseDropdownOption(
                    text = { Text("$first–$last") },
                    selected = start == firstYear,
                    onClick = {
                        firstYear = start
                        chooseRange = false
                    },
                )
            }
        } else {
            MuseDropdownOption(
                text = { Text(stringResource(R.string.mp_holiday_picker_other_years)) },
                onClick = { chooseRange = true },
            )
            (firstYear.coerceAtLeast(1) until firstYear + YEARS_PER_RANGE).forEach { option ->
                MuseDropdownOption(
                    text = { Text(numbers.format(option), modifier = Modifier.testTag(Holiday.year(option))) },
                    selected = year == option,
                    onClick = {
                        dismiss()
                        onYear(option)
                    },
                )
            }
        }
    }
}

@Composable
private fun HolidayPickerDropdown(
    label: String,
    value: String,
    tag: String,
    modifier: Modifier,
    initialFocus: Boolean,
    menuKey: Int = 0,
    onClose: () -> Unit = {},
    menu: @Composable (dismiss: () -> Unit) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val dimens = MiniPhoneTheme.dimens
    val shape = RoundedCornerShape(dimens.bubbleRadius)
    val focus = remember { FocusRequester() }
    var focused by remember { mutableStateOf(false) }
    var expanded by remember { mutableStateOf(false) }
    var restoreFocus by remember { mutableStateOf(initialFocus) }

    LaunchedEffect(restoreFocus) {
        if (restoreFocus) {
            focus.requestFocus()
            restoreFocus = false
        }
    }

    fun dismiss() {
        expanded = false
        onClose()
        restoreFocus = true
    }

    MuseDropdownAnchor(onOpen = { expanded = true }, modifier = modifier) { open ->
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = dimens.pageHeaderHeight)
                .clip(shape).background(colors.surfaceContainer)
                .focusRequester(focus).onFocusChanged { focused = it.isFocused }
                .then(if (focused) Modifier.border(dimens.hairline, colors.primary, shape) else Modifier)
                .clickable(role = Role.Button, onClick = open)
                .semantics {
                    contentDescription = label
                    stateDescription = value
                }
                .testTag(tag)
                .padding(horizontal = dimens.pageMargin / 2),
            horizontalArrangement = Arrangement.spacedBy(dimens.pageMargin / 4),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                value,
                modifier = Modifier.weight(1f).clearAndSetSemantics {},
                color = colors.onSurface,
                style = MiniPhoneTheme.typography.body,
            )
            Icon(
                MiniPhoneIcons.Chevron,
                contentDescription = null,
                modifier = Modifier.size(dimens.statusIcon).rotate(90f),
                tint = colors.onSurfaceVariant,
            )
        }
        key(menuKey) {
            MuseDropdownMenu(expanded = expanded, onDismissRequest = { dismiss() }) {
                menu { dismiss() }
            }
        }
    }
}

@Composable
private fun HolidayMonthGrid(
    selected: LocalDate,
    once: Boolean,
    locale: Locale,
    numbers: NumberFormat,
    onSelect: (LocalDate) -> Unit,
) {
    val colors = MiniPhoneTheme.colors
    val dimens = MiniPhoneTheme.dimens
    val firstWeekday = WeekFields.of(locale).firstDayOfWeek
    val firstDate = selected.withDayOfMonth(1)
    val leading = if (once) (firstDate.dayOfWeek.value - firstWeekday.value + DAYS_PER_WEEK) % DAYS_PER_WEEK else 0
    val days = selected.lengthOfMonth()
    val weekCount = (leading + days + DAYS_PER_WEEK - 1) / DAYS_PER_WEEK
    val formatter = remember(locale, once) { holidayDateFormatter(locale, once, withWeekday = true) }

    val cellWidth = dimens.pageHeaderHeight * maxOf(1f, LocalDensity.current.fontScale / 2f)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val gridWidth = maxOf(maxWidth, cellWidth * DAYS_PER_WEEK)
        Column(Modifier.horizontalScroll(rememberScrollState()).width(gridWidth).selectableGroup()) {
            if (once) {
                Row(Modifier.fillMaxWidth()) {
                    repeat(DAYS_PER_WEEK) { offset ->
                        Text(
                            firstWeekday.plus(offset.toLong()).getDisplayName(TextStyle.NARROW_STANDALONE, locale),
                            color = colors.textSecondary,
                            style = MiniPhoneTheme.typography.caption,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.weight(1f).clearAndSetSemantics {},
                        )
                    }
                }
            }
            repeat(weekCount) { row ->
                Row(Modifier.fillMaxWidth()) {
                    repeat(DAYS_PER_WEEK) { column ->
                        val day = row * DAYS_PER_WEEK + column - leading + 1
                        val cell = Modifier.weight(1f)
                        if (day in 1..days) {
                            val date = selected.withDayOfMonth(day)
                            HolidayDay(
                                label = date.format(formatter),
                                number = numbers.format(day),
                                selected = selected.dayOfMonth == day,
                                modifier = cell.testTag(Holiday.day(day)),
                                onClick = { onSelect(date) },
                            )
                        } else {
                            Box(cell)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HolidayDay(label: String, number: String, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val dimens = MiniPhoneTheme.dimens
    val colors = MiniPhoneTheme.colors
    val shape = RoundedCornerShape(dimens.bubbleRadius)
    var focused by remember { mutableStateOf(false) }
    Box(
        modifier = modifier.heightIn(min = dimens.pageHeaderHeight).clip(shape)
            .onFocusChanged { focused = it.isFocused }
            .then(if (focused) Modifier.border(dimens.hairline, colors.textPrimary, shape) else Modifier)
            .selectable(selected, role = Role.RadioButton, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier.fillMaxWidth().padding(dimens.pageMargin / 8).clip(shape)
                .then(if (selected) Modifier.background(colors.accent) else Modifier)
                .padding(vertical = dimens.pageMargin / 4),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                number,
                style = MiniPhoneTheme.typography.body,
                color = if (selected) colors.onAccent else colors.textPrimary,
                modifier = Modifier.clearAndSetSemantics {},
            )
        }
    }
}
