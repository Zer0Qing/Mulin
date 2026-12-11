package io.zer0.muse.ui.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Surface
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.R
import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.theme.BubbleRole
import io.zer0.muse.ui.theme.bubbleColorArgb
import io.zer0.muse.ui.theme.withBubbleColor
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSettingsSizes
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.MuseTypography
import io.zer0.muse.ui.theme.pill
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.navigationItem
import io.zer0.muse.ui.common.surface.switchItem
import io.zer0.muse.ui.theme.MuseIconSizes
import org.koin.compose.koinInject

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BubbleStyleSection() {
    val settings: SettingsRepository = koinInject()
    val prefs by settings.chatPreferencesFlow.collectAsStateWithLifecycle(initialValue = ChatPreferences())
    val scope = rememberCoroutineScope()
    val saveFailure = stringResource(R.string.settings_appearance_save_failed)
    var editingColor by rememberSaveable { mutableStateOf<BubbleRole?>(null) }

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
    val selectedRadiusIndex = if (prefs.assistantBubbleless) bubbleless else
        radiusValues.indices.minBy { kotlin.math.abs(radiusValues[it] - prefs.bubbleRadius.coerceIn(0, 28)) }

    CardGroup(title = { Text(stringResource(R.string.settings_screen_group_bubble)) }) {
        switchItem(
            key = "bubble_full_width",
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
        content(key = "bubble_radius") {
            val colors = MaterialTheme.colorScheme
            val fontScale = (LocalDensity.current.fontScale *
                (MaterialTheme.typography.labelMedium.fontSize.value / MuseTypography.labelMedium.fontSize.value))
                .coerceAtLeast(1f)
            Column(
                modifier = Modifier.fillMaxWidth().padding(MusePaddings.cardInner),
                verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
            ) {
                Text(stringResource(R.string.settings_bubble_radius_title), style = MaterialTheme.typography.titleSmall)
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    val minWidth = MuseSettingsSizes.paletteOptionMinWidth * fontScale
                    val columns = when {
                        maxWidth >= minWidth * radiusOptions.size + MuseSpacing.xs * radiusValues.size -> radiusOptions.size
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
                            Surface(
                                modifier = Modifier.weight(1f).heightIn(min = MusePaddings.touchTarget)
                                    .selectable(selected, role = Role.RadioButton) {
                                        update { current ->
                                            if (index == bubbleless) current.copy(assistantBubbleless = true)
                                            else current.copy(assistantBubbleless = false, bubbleRadius = radiusValues[index])
                                        }
                                    },
                                shape = MuseShapes.pill,
                                color = if (selected) colors.primary else colors.surfaceContainer,
                                contentColor = if (selected) colors.onPrimary else colors.onSurface,
                            ) {
                                Box(
                                    modifier = Modifier.padding(MuseSpacing.xs),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(label, style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center)
                                }
                            }
                        }
                    }
                }
            }
        }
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
        content(key = "bubble_shape_preview") { BubblePreviewPanel(prefs, animateGeometry = true) }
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
}

@Composable
private fun bubbleColorTitle(role: BubbleRole): String = stringResource(
    when (role) {
        BubbleRole.USER -> R.string.settings_bubble_color_own
        BubbleRole.ASSISTANT, BubbleRole.GROUP_ASSISTANT -> R.string.settings_bubble_color_assistant
        BubbleRole.SYSTEM, BubbleRole.TOOL -> error("Only conversational messages have a color setting")
    },
)

private fun formatBubbleColor(argb: Int): String =
    "#" + (argb and 0xFFFFFF).toString(16).padStart(6, '0').uppercase(java.util.Locale.ROOT)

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
