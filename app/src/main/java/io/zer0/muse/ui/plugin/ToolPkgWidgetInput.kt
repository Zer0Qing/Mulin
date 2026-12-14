@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package io.zer0.muse.ui.plugin

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DisplayMode
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import io.zer0.muse.R
import io.zer0.muse.data.plugin.bool
import io.zer0.muse.data.plugin.string
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.serialization.json.JsonPrimitive

@Composable
internal fun ToolPkgWidget.Field(modifier: Modifier) {
    val value = node.string("value").orEmpty()
    var draft by remember(node.string("onChange"), value) { mutableStateOf(value) }
    val password = node.bool("isPassword") || node.bool("password")
    val singleLine = node.bool("singleLine") || password
    val maxLines = if (singleLine) 1 else node.number("maxLines")?.toInt()?.coerceIn(1, 20) ?: 20
    val readOnly = node.bool("readOnly") || node.string("onChange") == null
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
        MuseTextField(
            value = draft,
            onValueChange = { if (it.length <= 16384) draft = it },
            enabled = active,
            readOnly = readOnly,
            singleLine = singleLine,
            minLines = node.number("minLines")?.toInt()?.coerceIn(1, maxLines) ?: 1,
            maxLines = maxLines,
            label = slot("label"),
            placeholder = slot("placeholder"),
            supportingText = slot("supportingText"),
            leadingIcon = fieldAdornment("leadingIcon", "prefix"),
            trailingIcon = fieldAdornment("suffix", "trailingIcon"),
            isError = node.bool("isError"),
            keyboardOptions = if (password) KeyboardOptions(keyboardType = KeyboardType.Password) else KeyboardOptions.Default,
            visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
        )
        if (!readOnly && draft != value) {
            MuseCapsuleButton(
                stringResource(R.string.common_save),
                { send("onChange", JsonPrimitive(draft)) },
                enabled = hasAction("onChange"),
                fillWidth = false,
            )
        }
    }
}

private fun ToolPkgWidget.fieldAdornment(first: String, second: String): (@Composable () -> Unit)? {
    val left = slot(first)
    val right = slot(second)
    if (left == null) return right
    if (right == null) return left
    return {
        Row(horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
            left()
            right()
        }
    }
}

@Composable
internal fun ToolPkgWidget.Confirmation(modifier: Modifier) {
    Surface(
        modifier = modifier,
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = MaterialTheme.shapes.medium,
    ) {
        Column(Modifier.fillMaxWidth().padding(MuseSpacing.md), verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
            slot("icon")?.invoke()
            val title = slot("title")
            if (title != null) androidx.compose.material3.ProvideTextStyle(MaterialTheme.typography.titleMedium, content = title)
            slot("text")?.invoke()
            content()
            val confirm = slot("confirmButton", interactive = true)
            val dismiss = slot("dismissButton", interactive = true)
            val mode = slot("modeToggleButton", interactive = true)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                mode?.invoke()
                if (dismiss != null) {
                    dismiss()
                } else if (node.string("onDismiss") != null || node.string("dismissText") != null) {
                    MuseCapsuleButton(
                        node.string("dismissText") ?: stringResource(R.string.common_close),
                        { send("onDismiss", close = node.bool("closeOnDismiss")) },
                        enabled = active && (hasAction("onDismiss") || node.bool("closeOnDismiss")),
                        fillWidth = false,
                        variant = IosCapsuleButtonVariant.Text,
                    )
                }
                if (confirm != null) {
                    confirm()
                } else if (node.string("onConfirm") != null || node.string("confirmText") != null) {
                    MuseCapsuleButton(
                        node.string("confirmText") ?: stringResource(R.string.common_confirm),
                        { send("onConfirm", close = node.bool("closeOnConfirm")) },
                        enabled = active && (hasAction("onConfirm") || node.bool("closeOnConfirm")),
                        fillWidth = false,
                    )
                }
            }
        }
    }
}

@Composable
internal fun ToolPkgWidget.Calendar(modifier: Modifier) {
    val initialDate = node.toolPkgInitialDate()
    key(initialDate) {
        val state = rememberDatePickerState(
            initialSelectedDateMillis = initialDate,
            initialDisplayMode = DisplayMode.Input,
            yearRange = ToolPkgDateYears,
        )
        Column(modifier, verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
            Box(Modifier.horizontalScroll(rememberScrollState())) {
                DatePicker(state, showModeToggle = true)
            }
            val date = toolPkgDateMillis(state.selectedDateMillis)
            ConfirmPicker(date?.let(::JsonPrimitive))
        }
    }
}

@Composable
internal fun ToolPkgWidget.Clock(modifier: Modifier) {
    val initial = node.toolPkgInitialTime()
    val clock24 = node.bool("is24Hour")
    key(initial, clock24) {
        val state = rememberTimePickerState(initial.hour, initial.minute, clock24)
        Column(modifier, verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
            Box(Modifier.horizontalScroll(rememberScrollState())) { TimePicker(state) }
            ConfirmPicker(ToolPkgTime(state.hour, state.minute).toJson())
        }
    }
}

@Composable
private fun ToolPkgWidget.ConfirmPicker(value: kotlinx.serialization.json.JsonElement?) {
    MuseCapsuleButton(
        text = node.string("confirmText") ?: stringResource(R.string.common_confirm),
        onClick = { if (value != null) send("onChange", value) },
        enabled = value != null && hasAction("onChange"),
        fillWidth = false,
    )
}
