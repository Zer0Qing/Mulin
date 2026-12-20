package io.zer0.muse.ui.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.muse.R
import io.zer0.muse.ui.common.form.MuseBottomSheet
import io.zer0.muse.ui.common.form.MuseSwitch
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.settings.ChevronRight
import io.zer0.muse.ui.common.surface.MuseDivider
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.common.surface.MuseSurface
import io.zer0.muse.ui.screen.DrawerFloatingCircleButton
import io.zer0.muse.ui.theme.GlassIsland
import io.zer0.muse.ui.theme.GlassRole
import io.zer0.muse.ui.theme.LocalLiquidGlass
import io.zer0.muse.ui.theme.MuseAlpha
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseBotHeaderSizes
import io.zer0.muse.ui.theme.MuseElevation
import io.zer0.muse.ui.theme.MuseFloatingIslandSizes
import io.zer0.muse.ui.theme.MuseFloatingMenuSizes
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseQuickActionSizes
import io.zer0.muse.ui.theme.MuseSettingsSizes
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.MuseTypography
import io.zer0.muse.ui.theme.accentColors
import io.zer0.muse.ui.theme.pill

@Stable
class ChatConversationMenuState {
    internal val visible = mutableStateOf(false)
}

internal fun chatQuickActionColumns(widthDp: Float, fontScale: Float): Int =
    if (widthDp < MuseQuickActionSizes.singleRowMinWidth.value || fontScale >= 1.3f) 2 else 4

internal data class ChatQuickAction(
    val key: String,
    val icon: ImageVector,
    val label: String,
    val enabled: Boolean = true,
    val onClick: () -> Unit,
)

internal sealed interface ChatMoreRow {
    val key: String
    val icon: ImageVector
    val label: String
    val enabled: Boolean

    data class Action(
        override val key: String,
        override val icon: ImageVector,
        override val label: String,
        override val enabled: Boolean = true,
        val destructive: Boolean = false,
        val description: String = label,
        val iconTint: androidx.compose.ui.graphics.Color? = null,
        val onClick: () -> Unit,
    ) : ChatMoreRow

    data class Editor(
        override val key: String,
        override val icon: ImageVector,
        override val label: String,
        override val enabled: Boolean = true,
        val content: @Composable (close: () -> Unit) -> Unit,
    ) : ChatMoreRow

    data class Toggle(
        override val key: String,
        override val icon: ImageVector,
        override val label: String,
        val checked: Boolean,
        override val enabled: Boolean = true,
        val onToggle: (Boolean) -> Unit,
    ) : ChatMoreRow
}

@Composable
internal fun ChatMoreMenuButton(
    quickActions: List<ChatQuickAction>,
    sessionRows: List<ChatMoreRow>,
    toolRows: List<ChatMoreRow>,
    hasActivity: Boolean = false,
    contentDescription: String = stringResource(R.string.action_more),
    onSearch: (() -> Unit)? = null,
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    Box(contentAlignment = Alignment.Center) {
        if (onSearch != null) {
            val glass = LocalLiquidGlass.current
            val colors = MaterialTheme.colorScheme
            val shape = MuseShapes.pill
            val pill = Modifier.width(MuseIconSizes.touchTarget * 2)
                .height(MuseFloatingIslandSizes.pillHeight)
            if (glass.enabled) {
                GlassIsland(
                    glass,
                    shape,
                    colors.surface,
                    role = GlassRole.NAVIGATION,
                    modifier = pill,
                    contentPadding = PaddingValues(),
                ) {}
            } else {
                Surface(
                    modifier = pill,
                    shape = shape,
                    color = colors.surface,
                    shadowElevation = MuseElevation.low,
                    border = BorderStroke(MuseBorderWidth.hairline, colors.outlineVariant),
                ) {}
            }
        }
        Row {
            if (onSearch != null) {
                MuseTactileButton(
                    icon = MuseIcons.search,
                    iconSize = MuseIconSizes.iconMedium,
                    contentDescription = stringResource(R.string.home_drawer_global_search),
                    onClick = onSearch,
                )
            }
            Box {
                if (onSearch == null) {
                    DrawerFloatingCircleButton(MuseIcons.moreHorizontal, contentDescription, { expanded = true })
                } else {
                    MuseTactileButton(
                        icon = MuseIcons.moreHorizontal,
                        iconSize = MuseIconSizes.iconMedium,
                        contentDescription = contentDescription,
                        onClick = { expanded = true },
                    )
                }
                if (hasActivity) {
                    Box(
                        Modifier.align(Alignment.TopEnd)
                            .padding(top = MuseSpacing.xs + MuseSpacing.xxs, end = MuseSpacing.xs + MuseSpacing.xxs)
                            .size(MuseBotHeaderSizes.statusDot)
                            .background(MaterialTheme.accentColors.accent, CircleShape),
                    )
                }
            }
        }
    }
    if (expanded) {
        val dismiss = { expanded = false }
        ChatMoreActionSheet(
            quickActions = quickActions.map { action ->
                action.copy(onClick = {
                    dismiss()
                    action.onClick()
                })
            },
            sessionRows = sessionRows.map { row ->
                when (row) {
                    is ChatMoreRow.Action -> row.copy(onClick = {
                        dismiss()
                        row.onClick()
                    })
                    is ChatMoreRow.Editor, is ChatMoreRow.Toggle -> row
                }
            },
            toolRows = toolRows.map { row ->
                when (row) {
                    is ChatMoreRow.Action -> row.copy(onClick = {
                        dismiss()
                        row.onClick()
                    })
                    is ChatMoreRow.Editor, is ChatMoreRow.Toggle -> row
                }
            },
            onDismiss = dismiss,
            paneTitle = contentDescription,
        )
    }
}

@Composable
internal fun ChatMoreActionSheet(
    quickActions: List<ChatQuickAction>,
    sessionRows: List<ChatMoreRow>,
    toolRows: List<ChatMoreRow>,
    onDismiss: () -> Unit,
    sessionTitle: String? = null,
    toolTitle: String? = null,
    dangerTitle: String? = null,
    paneTitle: String = stringResource(R.string.action_more),
) {
    val (sessionDanger, sessionActions) = sessionRows.partition { it is ChatMoreRow.Action && it.destructive }
    val (toolDanger, toolActions) = toolRows.partition { it is ChatMoreRow.Action && it.destructive }
    val dangerRows = sessionDanger + toolDanger
    val appFontScale = MaterialTheme.typography.labelSmall.fontSize.value / MuseTypography.labelSmall.fontSize.value
    val hostFontScale = LocalDensity.current.fontScale * appFontScale
    var editorKey by rememberSaveable { mutableStateOf<String?>(null) }
    val editor = (sessionRows + toolRows).filterIsInstance<ChatMoreRow.Editor>()
        .firstOrNull { it.key == editorKey && it.enabled }
    val openEditor: (String) -> Unit = { editorKey = it }
    MuseBottomSheet(
        onDismissRequest = onDismiss,
        paneTitle = editor?.label ?: paneTitle,
        maxHeightFraction = 0.78f,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = MuseSpacing.sm),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.mdTight),
        ) {
            if (editor != null) {
                key(editor.key) { editor.content(onDismiss) }
            } else {
                if (quickActions.isNotEmpty()) {
                    BoxWithConstraints(Modifier.fillMaxWidth()) {
                        val columns = chatQuickActionColumns(maxWidth.value, hostFontScale)
                        Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                            quickActions.chunked(columns).forEach { actions ->
                                Row(
                                    modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                                    horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                                ) {
                                    actions.forEach { action ->
                                        ChatMoreQuickTile(action, Modifier.weight(1f).fillMaxHeight())
                                    }
                                    repeat(columns - actions.size) { Spacer(Modifier.weight(1f)) }
                                }
                            }
                        }
                    }
                }
                ChatMoreRowGroup(rows = sessionActions, title = sessionTitle, openEditor = openEditor)
                ChatMoreRowGroup(rows = toolActions, title = toolTitle, openEditor = openEditor)
                ChatMoreRowGroup(rows = dangerRows, title = dangerTitle, openEditor = openEditor)
            }
        }
    }
}

@Composable
private fun ChatMoreQuickTile(action: ChatQuickAction, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    MuseSurface(
        onClick = if (action.enabled) action.onClick else null,
        shape = MuseShapes.large,
        color = colors.surfaceContainer,
        modifier = modifier.then(if (action.enabled) Modifier else disabledActionModifier()),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = MuseIconSizes.touchTarget)
                .fillMaxHeight()
                .padding(horizontal = MuseSpacing.xs, vertical = MuseSpacing.md),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs, Alignment.CenterVertically),
        ) {
            Box(
                modifier = Modifier
                    .size(MuseIconSizes.topBarSolid)
                    .clip(CircleShape)
                    .background(colors.surface),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = action.icon,
                    contentDescription = null,
                    tint = colors.onSurface,
                    modifier = Modifier.size(MuseFloatingMenuSizes.iconSize),
                )
            }
            Text(
                text = action.label,
                style = MaterialTheme.typography.labelSmall,
                color = colors.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun ChatMoreRowGroup(rows: List<ChatMoreRow>, title: String?, openEditor: (String) -> Unit) {
    if (rows.isEmpty()) return
    if (title != null) {
        Text(
            title,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = MuseSpacing.sm),
        )
    }
    val colors = MaterialTheme.colorScheme
    MuseSurface(
        modifier = Modifier.fillMaxWidth(),
        shape = MuseShapes.extraLarge,
        color = colors.surfaceContainer,
    ) {
        Column {
            rows.forEachIndexed { index, row ->
                key(row.key) {
                    if (index != 0) {
                        MuseDivider(startIndent = MuseSettingsSizes.dividerIndentWithIcon)
                    }
                    ChatMoreRowItem(row, openEditor)
                }
            }
        }
    }
}

@Composable
private fun ChatMoreRowItem(row: ChatMoreRow, openEditor: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val action = row as? ChatMoreRow.Action
    val destructive = action?.destructive == true
    val foreground = if (destructive) colors.error else colors.onSurface
    val modifier = if (row.enabled) Modifier else Modifier.alpha(MuseAlpha.disabled)
    MuseListItem(
        modifier = modifier,
        onClick = when {
            !row.enabled -> null
            row is ChatMoreRow.Editor -> ({ openEditor(row.key) })
            else -> action?.onClick
        },
        leadingContent = {
            Icon(row.icon, null, Modifier.size(MuseFloatingMenuSizes.iconSize), tint = action?.iconTint ?: foreground)
        },
        headlineContent = {
            Text(
                row.label,
                style = MaterialTheme.typography.labelLarge,
                color = foreground,
                modifier = if (action != null && action.description != row.label) {
                    Modifier.semantics { contentDescription = action.description }
                } else {
                    Modifier
                },
            )
        },
        trailingContent = when (row) {
            is ChatMoreRow.Editor, is ChatMoreRow.Action -> if (destructive) {
                null
            } else {
                { ChevronRight() }
            }
            is ChatMoreRow.Toggle -> {
                {
                    MuseSwitch(
                        checked = row.checked,
                        onCheckedChange = row.onToggle.takeIf { row.enabled },
                        contentDescription = row.label,
                    )
                }
            }
        },
    )
}

private fun disabledActionModifier(): Modifier = Modifier
    .alpha(MuseAlpha.disabled)
    .semantics(mergeDescendants = true) {
        role = Role.Button
        disabled()
    }
