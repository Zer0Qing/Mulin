package io.zer0.muse.miniphone.ui.misc

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import io.zer0.muse.miniphone.R
import io.zer0.muse.miniphone.data.misc.MpHolidayStore
import io.zer0.muse.miniphone.ui.MiniWrite
import io.zer0.muse.miniphone.ui.icons.MiniPhoneIcons
import io.zer0.muse.miniphone.ui.misc.MiniPhoneMiscTags.Holiday
import io.zer0.muse.miniphone.ui.theme.MiniPhoneTheme
import java.time.LocalDate

@Stable
internal class HolidayFormState(
    once: Boolean = false,
    name: String = "",
    note: String = "",
    onceDay: Long? = null,
    yearlyDay: Long? = null,
) {
    var once by mutableStateOf(once)
    var name by mutableStateOf(name)
    var note by mutableStateOf(note)
    var onceDay by mutableStateOf(onceDay)
    var yearlyDay by mutableStateOf(yearlyDay)

    val selectedDay: Long?
        get() = if (once) onceDay else yearlyDay

    fun setSelectedDay(day: Long?) {
        if (once) onceDay = day else yearlyDay = day
    }

    companion object {
        val Saver = listSaver(
            save = { form: HolidayFormState ->
                listOf(
                    form.once.toString(),
                    form.name,
                    form.note,
                    form.onceDay?.toString().orEmpty(),
                    form.yearlyDay?.toString().orEmpty(),
                )
            },
            restore = { (once, name, note, onceDay, yearlyDay) ->
                HolidayFormState(once.toBoolean(), name, note, onceDay.toLongOrNull(), yearlyDay.toLongOrNull())
            },
        )
    }
}

@Composable
internal fun HolidayAddPanel(
    form: HolidayFormState,
    save: MiniWrite,
    onAdd: suspend (dateKey: String, name: String, note: String, year: Int) -> Unit,
) {
    var pickerStart by rememberSaveable { mutableStateOf<Long?>(null) }
    val once = form.once
    val date = form.selectedDay?.let(LocalDate::ofEpochDay)
    val dateKey = date?.let { holidayDateKey(it, once) }
    val year = dateKey?.let { MpHolidayStore.yearForDate(it, once) }
    val canSave = !save.busy && form.name.isNotBlank() && year != null
    val focusManager = LocalFocusManager.current
    val dateFocus = remember { FocusRequester() }
    var restoreFocus by remember { mutableStateOf(false) }

    LaunchedEffect(restoreFocus) {
        if (restoreFocus) {
            dateFocus.requestFocus()
            restoreFocus = false
        }
    }

    fun commit() {
        val key = dateKey ?: return
        val yearValue = year ?: return
        if (!canSave) return
        val submittedDay = date.toEpochDay()
        val submittedName = form.name
        val submittedNote = form.note
        save {
            onAdd(key, submittedName, submittedNote, yearValue)
            if (form.once == once && form.selectedDay == submittedDay && form.name == submittedName && form.note == submittedNote) {
                form.name = ""
                form.note = ""
                form.setSelectedDay(null)
            }
        }
    }

    val colors = MiniPhoneTheme.colors
    val dimens = MiniPhoneTheme.dimens
    val gap = dimens.pageMargin / 2
    val cardShape = RoundedCornerShape(dimens.settingsCardRadius)
    val locale = LocalResources.current.configuration.locales[0]
    val dateFormatter = remember(locale, once) { holidayDateFormatter(locale, once) }

    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = dimens.pageMargin),
        verticalArrangement = Arrangement.spacedBy(gap),
    ) {
        FlowRow(
            modifier = Modifier.fillMaxWidth().selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(gap),
        ) {
            HolidayMode(stringResource(R.string.mp_holiday_recurring), !once, Holiday.MODE_RECURRING) { form.once = false }
            HolidayMode(stringResource(R.string.mp_holiday_once), once, Holiday.MODE_ONCE) { form.once = true }
        }
        Column(
            modifier = Modifier.fillMaxWidth().clip(cardShape).background(colors.surface)
                .border(dimens.settingsHairline, colors.divider, cardShape),
        ) {
            HolidayTextRow(
                label = stringResource(R.string.mp_holiday_name_label),
                value = form.name,
                onValueChange = { form.name = it },
                tag = Holiday.NAME_INPUT,
                imeAction = ImeAction.Next,
            )
            HorizontalDivider(thickness = dimens.settingsHairline, color = colors.divider)
            HolidayDateRow(
                value = date?.format(dateFormatter),
                onClick = {
                    focusManager.clearFocus()
                    pickerStart = holidayPickerStart(date, once).toEpochDay()
                },
                modifier = Modifier.focusRequester(dateFocus),
            )
            HorizontalDivider(thickness = dimens.settingsHairline, color = colors.divider)
            HolidayTextRow(
                label = stringResource(R.string.mp_holiday_note_hint),
                value = form.note,
                onValueChange = { form.note = it },
                tag = Holiday.NOTE_INPUT,
                imeAction = ImeAction.Done,
                onDone = { commit() },
            )
        }
        Button(
            onClick = { commit() },
            enabled = canSave,
            modifier = Modifier.fillMaxWidth().heightIn(min = dimens.pageHeaderHeight).testTag(Holiday.ADD),
        ) {
            Text(stringResource(R.string.mp_save), textAlign = TextAlign.Center)
        }
    }

    pickerStart?.let { start ->
        fun close() {
            pickerStart = null
            restoreFocus = true
        }
        HolidayDatePicker(
            once = once,
            initial = LocalDate.ofEpochDay(start),
            onDismiss = { close() },
            onConfirm = {
                form.setSelectedDay(it.toEpochDay())
                close()
            },
        )
    }
}

@Composable
private fun HolidayMode(label: String, selected: Boolean, tag: String, onClick: () -> Unit) {
    val colors = MiniPhoneTheme.colors
    val dimens = MiniPhoneTheme.dimens
    Column(
        modifier = Modifier.clip(RoundedCornerShape(dimens.bubbleRadius))
            .selectable(selected, role = Role.Tab, onClick = onClick)
            .heightIn(min = dimens.pageHeaderHeight)
            .padding(horizontal = dimens.pageMargin / 2)
            .testTag(tag),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            label,
            color = if (selected) colors.textPrimary else colors.textSecondary,
            style = MiniPhoneTheme.typography.body,
        )
        Box(
            Modifier.size(dimens.tabIcon, dimens.hairline * 2)
                .then(if (selected) Modifier.background(colors.accent, RoundedCornerShape(dimens.hairline)) else Modifier),
        )
    }
}

@Composable
private fun HolidayTextRow(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    tag: String,
    imeAction: ImeAction,
    onDone: (() -> Unit)? = null,
) {
    val colors = MiniPhoneTheme.colors
    val dimens = MiniPhoneTheme.dimens
    val typography = MiniPhoneTheme.typography.body
    var focused by remember { mutableStateOf(false) }
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = Modifier.fillMaxWidth().onFocusChanged { focused = it.isFocused }
            .semantics { contentDescription = label }.testTag(tag),
        textStyle = typography.copy(color = colors.textPrimary, textAlign = TextAlign.End),
        cursorBrush = SolidColor(colors.accent),
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = imeAction),
        keyboardActions = if (onDone == null) KeyboardActions.Default else KeyboardActions(onDone = { onDone() }),
        decorationBox = { input ->
            val shape = RoundedCornerShape(dimens.bubbleRadius)
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = dimens.settingsRowHeight)
                    .then(if (focused) Modifier.border(dimens.hairline, colors.accent, shape) else Modifier)
                    .padding(horizontal = dimens.settingsRowInset, vertical = dimens.pageMargin / 2),
                horizontalArrangement = Arrangement.spacedBy(dimens.pageMargin / 2),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(label, style = typography, color = colors.textPrimary, modifier = Modifier.weight(1f).clearAndSetSemantics {})
                Box(Modifier.weight(2f), contentAlignment = Alignment.CenterEnd) { input() }
            }
        },
    )
}

@Composable
private fun HolidayDateRow(value: String?, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val colors = MiniPhoneTheme.colors
    val dimens = MiniPhoneTheme.dimens
    val label = stringResource(R.string.mp_holiday_date_label)
    val displayedValue = value ?: stringResource(R.string.mp_holiday_select_date)
    val shape = RoundedCornerShape(dimens.bubbleRadius)
    var focused by remember { mutableStateOf(false) }
    Row(
        modifier = modifier.fillMaxWidth().heightIn(min = dimens.settingsRowHeight).clip(shape)
            .onFocusChanged { focused = it.isFocused }
            .then(if (focused) Modifier.border(dimens.hairline, colors.accent, shape) else Modifier)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics {
                contentDescription = label
                stateDescription = displayedValue
            }
            .testTag(Holiday.DATE_INPUT)
            .padding(horizontal = dimens.settingsRowInset, vertical = dimens.pageMargin / 2),
        horizontalArrangement = Arrangement.spacedBy(dimens.pageMargin / 2),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            color = colors.textPrimary,
            style = MiniPhoneTheme.typography.body,
            modifier = Modifier.weight(1f).clearAndSetSemantics {},
        )
        Text(
            displayedValue,
            color = if (value == null) colors.textSecondary else colors.textPrimary,
            style = MiniPhoneTheme.typography.body,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(2f).clearAndSetSemantics {},
        )
        Icon(MiniPhoneIcons.Chevron, contentDescription = null, tint = colors.textSecondary, modifier = Modifier.size(dimens.statusIcon))
    }
}
