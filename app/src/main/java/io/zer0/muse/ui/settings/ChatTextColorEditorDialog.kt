package io.zer0.muse.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.mapSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import io.zer0.muse.R
import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.data.ChatTextColorMode
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseRadioIndicator
import io.zer0.muse.ui.theme.BubbleRole
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.pill

internal fun chatTextColorTitle(role: BubbleRole): Int = when (role) {
    BubbleRole.USER -> R.string.settings_chat_text_color_own
    BubbleRole.ASSISTANT, BubbleRole.GROUP_ASSISTANT -> R.string.settings_chat_text_color_assistant
    BubbleRole.SYSTEM, BubbleRole.TOOL -> error("Only conversational messages have a text color setting")
}

internal fun ChatTextColorMode.labelRes(): Int = when (this) {
    ChatTextColorMode.THEME -> R.string.settings_bubble_color_theme
    ChatTextColorMode.AUTO -> R.string.settings_chat_text_color_auto
    ChatTextColorMode.CUSTOM -> R.string.settings_chat_text_color_custom
}

private fun ChatTextColorMode.testTag(): String = when (this) {
    ChatTextColorMode.THEME -> "chat_text_mode_theme"
    ChatTextColorMode.AUTO -> "chat_text_mode_auto"
    ChatTextColorMode.CUSTOM -> "chat_text_mode_custom"
}

@Composable
private fun ChatTextColorModes(selected: ChatTextColorMode, select: (ChatTextColorMode) -> Unit) {
    val modes = ChatTextColorMode.entries
    val labels = modes.map { stringResource(it.labelRes()) }
    val style = MaterialTheme.typography.labelLarge
    val measure = rememberTextMeasurer()
    val density = LocalDensity.current
    val widest = labels.maxOf { measure.measure(AnnotatedString(it), style, maxLines = 1).size.width }
    val segmentWidth = maxOf(MusePaddings.touchTarget, with(density) { widest.toDp() } + MuseSpacing.sm * 2)
    val gap = MuseSpacing.xs
    BoxWithConstraints(Modifier.fillMaxWidth().selectableGroup()) {
        if (maxWidth >= segmentWidth * modes.size + gap * (modes.size - 1)) {
            val colors = MaterialTheme.colorScheme
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                modes.forEachIndexed { index, mode ->
                    val active = mode == selected
                    Surface(
                        modifier = Modifier.weight(1f).heightIn(min = MusePaddings.touchTarget)
                            .clip(MuseShapes.pill)
                            .testTag(mode.testTag()).selectable(active, role = Role.RadioButton) { select(mode) },
                        shape = MuseShapes.pill,
                        color = if (active) colors.primary else colors.surfaceContainer,
                        contentColor = if (active) colors.onPrimary else colors.onSurface,
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(labels[index], style = style, textAlign = TextAlign.Center)
                        }
                    }
                }
            }
        } else {
            Column(Modifier.fillMaxWidth()) {
                modes.forEachIndexed { index, mode ->
                    val active = mode == selected
                    Row(
                        modifier = Modifier.fillMaxWidth().heightIn(min = MusePaddings.touchTarget)
                            .testTag(mode.testTag()).selectable(active, role = Role.RadioButton) { select(mode) }
                            .padding(vertical = MuseSpacing.xs),
                        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        MuseRadioIndicator(active)
                        Text(labels[index], style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
    }
}

private val draftSaver = mapSaver(
    save = { draft: ChatTextColorDraft -> mapOf("mode" to draft.mode.name, "argb" to draft.argb, "input" to draft.input) },
    restore = { values ->
        ChatTextColorDraft(
            mode = ChatTextColorMode.entries.firstOrNull { it.name == values["mode"] } ?: ChatTextColorMode.THEME,
            argb = values["argb"] as? Int,
            input = values["input"] as? String,
        )
    },
)

@Composable
internal fun ChatTextColorEditorDialog(
    preferences: ChatPreferences,
    role: BubbleRole,
    onDismiss: () -> Unit,
    onConfirm: (ChatTextColorMode, Int?) -> Unit,
) {
    var draft by rememberSaveable(role, stateSaver = draftSaver) { mutableStateOf(preferences.textColorDraft(role)) }
    val defaultColor = if (preferences.assistantBubbleless && role != BubbleRole.USER) {
        MaterialTheme.colorScheme.onSurface
    } else {
        previewBubbleColors(preferences, role).content
    }.copy(alpha = 1f)
    val pickedColor = draft.argb?.let { Color(it) } ?: defaultColor
    val draftArgb = draft.colorForSave(defaultColor.toArgb())
    val focus = LocalFocusManager.current

    MuseDialog(
        onDismissRequest = onDismiss,
        onDismiss = onDismiss,
        confirmText = stringResource(R.string.common_save),
        confirmEnabled = draft.canConfirm,
        confirmModifier = Modifier.testTag("chat_text_color_save"),
        dismissModifier = Modifier.testTag("chat_text_color_cancel"),
        onConfirm = {
            if (draft.canConfirm) onConfirm(draft.mode, draft.colorForSave(defaultColor.toArgb()))
        },
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                Text(
                    text = stringResource(chatTextColorTitle(role)),
                    style = MaterialTheme.typography.titleLarge,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().semantics { heading() },
                )
                BubblePreviewPanel(
                    prefs = preferences.withTextColor(role, draft.mode, draftArgb),
                    previewRole = role,
                )
                ChatTextColorModes(draft.mode) { mode ->
                    if (mode != draft.mode) focus.clearFocus()
                    draft = draft.selectMode(mode)
                }
                when (draft.mode) {
                    ChatTextColorMode.THEME -> Unit
                    ChatTextColorMode.AUTO -> Text(
                        stringResource(R.string.settings_chat_text_color_auto_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    ChatTextColorMode.CUSTOM -> ThemeColorEditor(
                        label = null,
                        color = pickedColor,
                        input = draft.input,
                        onInputChange = { draft = draft.copy(input = it) },
                        onColorChange = { draft = draft.copy(argb = it.copy(alpha = 1f).toArgb()) },
                        stackSliderLabels = true,
                    )
                }
                MuseCapsuleButton(
                    text = stringResource(R.string.settings_bubble_color_reset),
                    onClick = {
                        focus.clearFocus()
                        draft = ChatTextColorDraft()
                    },
                    modifier = Modifier.testTag("chat_text_color_reset"),
                    enabled = draft.mode != ChatTextColorMode.THEME || draft.argb != null,
                    variant = IosCapsuleButtonVariant.Text,
                    fillWidth = false,
                    labelMaxLines = 2,
                )
            }
        },
    )
}
