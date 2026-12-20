package io.zer0.muse.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import io.zer0.muse.R
import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.data.ChatTextColorMode
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.navigationItem
import io.zer0.muse.ui.common.surface.switchItem
import io.zer0.muse.ui.theme.BubbleRole
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSettingsSizes
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.MuseTypography
import io.zer0.muse.ui.theme.accentColors
import io.zer0.muse.ui.theme.bubbleColorArgb
import io.zer0.muse.ui.theme.withBubbleColor

internal class ChatTextColorSaveState : ViewModel() {
    var busy by mutableStateOf(false)
        private set

    fun save(settings: SettingsRepository, role: BubbleRole, mode: ChatTextColorMode, argb: Int?, failure: String) {
        if (busy) return
        busy = true
        persistAppearanceChoice(viewModelScope, failure, onSettled = { busy = false }) {
            settings.updateChatPreferences { current -> current.withTextColor(role, mode, argb) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BubbleStyleSection(settings: SettingsRepository, savedPrefs: ChatPreferences?) {
    val prefs = savedPrefs ?: ChatPreferences()
    val scope = rememberCoroutineScope()
    val saveFailure = stringResource(R.string.settings_appearance_save_failed)
    var editingColor by rememberSaveable { mutableStateOf<BubbleRole?>(null) }
    var editingTextColor by rememberSaveable { mutableStateOf<BubbleRole?>(null) }
    val textColorSave = viewModel<ChatTextColorSaveState>()

    fun update(block: (ChatPreferences) -> ChatPreferences) {
        persistAppearanceChoice(scope, saveFailure) { settings.updateChatPreferences(block) }
    }

    val radiusOptions = listOf(
        stringResource(R.string.settings_bubble_radius_none),
        stringResource(R.string.settings_bubble_radius_small),
        stringResource(R.string.settings_bubble_radius_large),
        stringResource(R.string.settings_bubble_radius_pill),
        stringResource(R.string.settings_bubble_radius_bubbleless),
    )
    val radiusValues = listOf(0, 8, 20, 28)
    val bubbleless = radiusValues.size
    val selectedRadiusIndex = if (prefs.assistantBubbleless) {
        bubbleless
    } else {
        radiusValues.indices.minBy { kotlin.math.abs(radiusValues[it] - prefs.bubbleRadius.coerceIn(0, 28)) }
    }

    CardGroup(title = { Text(stringResource(R.string.settings_screen_group_bubble)) }) {
        content(key = "bubble_shape_preview") { BubblePreviewPanel(prefs, animateGeometry = true) }
        content(key = "bubble_radius") {
            val colors = MaterialTheme.colorScheme
            val fontScale = (
                LocalDensity.current.fontScale *
                    (MaterialTheme.typography.labelMedium.fontSize.value / MuseTypography.labelMedium.fontSize.value)
                )
                .coerceAtLeast(1f)
            Column(
                modifier = Modifier.fillMaxWidth().padding(MusePaddings.cardInner),
                verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
            ) {
                Text(stringResource(R.string.settings_bubble_radius_title), style = MaterialTheme.typography.titleSmall)
                if (prefs.assistantBubbleless) {
                    Text(
                        text = stringResource(R.string.settings141_chat_radius_restore),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                }
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    val minWidth = MuseSettingsSizes.paletteOptionMinWidth * fontScale
                    val columns = when {
                        maxWidth >= minWidth * 3 + MuseSpacing.xs * 2 -> 3
                        maxWidth >= minWidth * 2 + MuseSpacing.xs -> 2
                        else -> 1
                    }
                    FlowRow(
                        modifier = Modifier.fillMaxWidth().selectableGroup(),
                        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                        verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                        maxItemsInEachRow = columns,
                    ) {
                        radiusOptions.forEachIndexed { index, label ->
                            val selected = index == selectedRadiusIndex
                            var focused by remember { mutableStateOf(false) }
                            Surface(
                                modifier = Modifier.weight(1f).heightIn(min = MusePaddings.touchTarget)
                                    .clip(MuseShapes.small)
                                    .onFocusChanged { focused = it.isFocused }
                                    .selectable(selected, role = Role.RadioButton) {
                                        update { current ->
                                            if (index == bubbleless) {
                                                current.copy(assistantBubbleless = true)
                                            } else {
                                                current.copy(assistantBubbleless = false, bubbleRadius = radiusValues[index])
                                            }
                                        }
                                    },
                                shape = MuseShapes.small,
                                color = if (selected) colors.surfaceContainer else colors.surface,
                                contentColor = colors.onSurface,
                                border = BorderStroke(
                                    if (selected || focused) MuseBorderWidth.thin else MuseBorderWidth.hairline,
                                    when {
                                        focused -> colors.onSurface
                                        selected -> MaterialTheme.accentColors.accent
                                        else -> colors.outlineVariant
                                    },
                                ),
                            ) {
                                Column(
                                    modifier = Modifier.padding(horizontal = MuseSpacing.xs, vertical = MuseSpacing.sm),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                                ) {
                                    val radius = radiusValues.getOrNull(index) ?: prefs.bubbleRadius.coerceIn(0, 28)
                                    Ui106BubbleShapeSample(radius.toFloat(), index == bubbleless)
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs, Alignment.CenterHorizontally),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            label,
                                            modifier = Modifier.weight(1f, fill = false),
                                            style = MaterialTheme.typography.labelMedium,
                                            textAlign = TextAlign.Center,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        if (selected) {
                                            Icon(
                                                MuseIcons.check,
                                                contentDescription = null,
                                                modifier = Modifier.size(MuseIconSizes.iconTiny),
                                                tint = MaterialTheme.accentColors.accent,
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
        if (prefs.assistantBubbleless) {
            continuation(key = "full_width_state") {
                Ui106SearchModelNote(stringResource(R.string.settings141_chat_width_hint), Modifier.padding(MusePaddings.cardInner))
            }
        }
        switchItem(
            key = "bubble_full_width",
            titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
            title = stringResource(R.string.settings_chat_bubble_full_width),
            checked = prefs.bubbleFullWidth,
            onCheckedChange = { v -> update { it.copy(bubbleFullWidth = v) } },
            leadingContent = {
                Icon(
                    MuseIcons.layoutColumns,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(MuseIconSizes.iconMedium),
                )
            },
        )
        switchItem(
            key = "bubble_user_avatar",
            title = stringResource(R.string.settings_chat_show_user_avatar),
            checked = prefs.showUserAvatar,
            onCheckedChange = { v -> update { it.copy(showUserAvatar = v) } },
            leadingContent = {
                Icon(
                    MuseIcons.user,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(MuseIconSizes.iconMedium),
                )
            },
        )
        listOf(BubbleRole.USER, BubbleRole.ASSISTANT).forEach { role ->
            val selected = prefs.bubbleColorArgb(role)
            navigationItem(
                key = role,
                title = bubbleColorTitle(role),
                value = if (selected == null) stringResource(R.string.settings_bubble_color_theme) else formatBubbleColor(selected),
                titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
                onClick = { editingColor = role },
            )
        }
        listOf(BubbleRole.USER, BubbleRole.ASSISTANT).forEach { role ->
            val own = role == BubbleRole.USER
            navigationItem(
                key = chatTextColorTitle(role),
                title = stringResource(chatTextColorTitle(role)),
                value = stringResource(prefs.textColorDraft(role).mode.labelRes()),
                titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
                enabled = savedPrefs != null && !textColorSave.busy,
                modifier = Modifier
                    .settingsSearchTarget(
                        if (own) SettingsSearchFocus.UserTextColor else SettingsSearchFocus.AssistantTextColor,
                        ready = savedPrefs != null && !textColorSave.busy,
                    )
                    .testTag(if (own) "chat_text_color_user" else "chat_text_color_assistant"),
                onClick = { if (!textColorSave.busy) editingTextColor = role },
            )
        }
    }
    editingColor?.let { role ->
        BubbleColorDialog(
            role = role,
            selected = prefs.bubbleColorArgb(role),
            onDismiss = { editingColor = null },
            onConfirm = { argb ->
                update { it.withBubbleColor(role, argb) }
                editingColor = null
            },
        )
    }
    val textColorRole = editingTextColor
    if (textColorRole != null && savedPrefs != null) {
        ChatTextColorEditorDialog(
            preferences = savedPrefs,
            role = textColorRole,
            onDismiss = { editingTextColor = null },
            onConfirm = { mode, argb ->
                if (editingTextColor == textColorRole && !textColorSave.busy) {
                    editingTextColor = null
                    textColorSave.save(settings, textColorRole, mode, argb, saveFailure)
                }
            },
        )
    }
}

@Composable
private fun bubbleColorTitle(role: BubbleRole): String = stringResource(
    when (role) {
        BubbleRole.USER -> R.string.settings_bubble_color_own
        BubbleRole.ASSISTANT, BubbleRole.GROUP_ASSISTANT -> R.string.settings_bubble_color_assistant
        BubbleRole.SYSTEM, BubbleRole.TOOL -> error("Only conversational messages have a color setting")
    },
)

private fun formatBubbleColor(argb: Int): String = "#" + (argb and 0xFFFFFF).toString(16).padStart(6, '0').uppercase(java.util.Locale.ROOT)

@Composable
private fun BubbleColorDialog(role: BubbleRole, selected: Int?, onDismiss: () -> Unit, onConfirm: (Int?) -> Unit) {
    var draft by rememberSaveable(role) { mutableStateOf(selected) }
    var input by rememberSaveable(role) { mutableStateOf<String?>(null) }
    val themeColor = if (role == BubbleRole.USER) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface
    MuseDialog(
        title = bubbleColorTitle(role),
        onDismissRequest = onDismiss,
        confirmText = stringResource(R.string.common_save),
        confirmEnabled = input?.let { parseHslCode(it) != null } ?: true,
        onConfirm = { onConfirm(draft) },
        onDismiss = onDismiss,
        content = {
            ThemeColorEditor(
                label = null,
                color = draft?.let { Color(it) } ?: themeColor,
                input = input,
                onInputChange = { input = it },
                onColorChange = { draft = it.toArgb() },
                automatic = draft == null,
                useAutomatic = {
                    draft = null
                    input = null
                },
                automaticLabel = stringResource(R.string.settings_bubble_color_theme),
                resetLabel = stringResource(R.string.settings_bubble_color_reset),
            )
        },
    )
}
