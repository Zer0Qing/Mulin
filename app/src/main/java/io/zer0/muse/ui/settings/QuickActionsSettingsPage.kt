package io.zer0.muse.ui.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.ui.chat.QuickAction
import io.zer0.muse.ui.chat.addQuickAction
import io.zer0.muse.ui.chat.hasDefaultQuickActions
import io.zer0.muse.ui.chat.moveQuickAction
import io.zer0.muse.ui.chat.quickActionsInSettings
import io.zer0.muse.ui.chat.removeQuickAction
import io.zer0.muse.ui.chat.restoreDefaultQuickActions
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseAnchoredMenu
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.state.MuseLoadingState
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.theme.MuseButtonSize
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

@Composable
fun QuickActionsSettingsPage(onBack: () -> Unit) {
    val localizedResources = LocalResources.current
    val settings: SettingsRepository = koinInject()
    val prefs: ChatPreferences? by settings.chatPreferencesFlow.collectAsStateWithLifecycle(initialValue = null)
    val scope = rememberCoroutineScope()

    fun update(block: (ChatPreferences) -> ChatPreferences) {
        scope.launch {
            resultOf { settings.updateChatPreferences(block) }.onError { _, failure ->
                Logger.w("QuickActionsSettings", "Could not save message shortcuts", failure)
                MuseToast.show(localizedResources.getString(R.string.common_save_failed))
            }
        }
    }

    SettingsSubPageScaffold(
        title = stringResource(R.string.settings_chat_quick_actions),
        onBack = onBack,
        headerActions = {
            MuseCapsuleButton(
                text = stringResource(R.string.settings_chat_quick_reset),
                onClick = { update(ChatPreferences::restoreDefaultQuickActions) },
                enabled = prefs?.hasDefaultQuickActions() == false,
                variant = IosCapsuleButtonVariant.Secondary,
                size = MuseButtonSize.Compact,
                fillWidth = false,
            )
        },
    ) {
        val current = prefs
        if (current == null) {
            item(key = "quick_actions_loading") { MuseLoadingState() }
            return@SettingsSubPageScaffold
        }

        val actions = current.quickActionsInSettings()
        val availableActions = QuickAction.entries.filterNot { it in actions }
        item(key = "quick_actions_scope") {
            Text(
                text = stringResource(R.string.settings_chat_quick_scope),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth().padding(horizontal = MuseSpacing.md),
            )
        }
        item(key = "quick_enabled_group") {
            CardGroup(title = { Text(stringResource(R.string.settings_chat_quick_enabled)) }) {
                if (actions.isEmpty()) {
                    content(key = "quick_enabled_empty") { QuickActionsHint(R.string.settings_chat_quick_empty_hint) }
                }
                actions.forEachIndexed { index, action ->
                    item(
                        key = "enabled_${action.id}",
                        leadingContent = { QuickActionIcon(action) },
                        headlineContent = { QuickActionLabel(action) },
                        supportingContent = checklistShortcutHint(action),
                        trailingContent = {
                            QuickActionOptions(
                                action = action,
                                    onMoveUp = { update { it.moveQuickAction(action, -1) } }.takeIf { index > 0 },
                                    onMoveDown = { update { it.moveQuickAction(action, 1) } }.takeIf { index < actions.lastIndex },
                                onRemove = { update { it.removeQuickAction(action) } },
                            )
                        },
                    )
                }
            }
        }

        item(key = "quick_pool_group") {
            CardGroup(title = { Text(stringResource(R.string.settings_chat_quick_pool)) }) {
                if (availableActions.isEmpty()) {
                    content(key = "quick_pool_empty") { QuickActionsHint(R.string.settings_chat_quick_pool_empty) }
                }
                availableActions.forEach { action ->
                    item(
                        key = "pool_${action.id}",
                        onClick = { update { it.addQuickAction(action) } },
                        leadingContent = { QuickActionIcon(action) },
                        headlineContent = { QuickActionLabel(action) },
                        supportingContent = checklistShortcutHint(action),
                        trailingContent = {
                            Icon(
                                imageVector = MuseIcons.plus,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(MuseIconSizes.iconMedium),
                            )
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun QuickActionOptions(action: QuickAction, onMoveUp: (() -> Unit)?, onMoveDown: (() -> Unit)?, onRemove: () -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        MuseTactileButton(
            icon = MuseIcons.moreHorizontal,
            onClick = { expanded = true },
            contentDescription = stringResource(R.string.settings_chat_quick_options, stringResource(action.labelRes)),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            iconSize = MuseIconSizes.iconSmall,
        )
        MuseAnchoredMenu(expanded = expanded, onDismissRequest = { expanded = false }, alignEnd = true) {
            if (onMoveUp != null) {
                MuseListItem(
                    onClick = {
                        expanded = false
                        onMoveUp()
                    },
                    headlineContent = { Text(stringResource(R.string.agent_directives_move_up)) },
                )
            }
            if (onMoveDown != null) {
                MuseListItem(
                    onClick = {
                        expanded = false
                        onMoveDown()
                    },
                    headlineContent = { Text(stringResource(R.string.agent_directives_move_down)) },
                )
            }
            MuseListItem(
                onClick = {
                    expanded = false
                    onRemove()
                },
                headlineContent = { Text(stringResource(R.string.settings_chat_quick_remove)) },
            )
        }
    }
}

@Composable
private fun QuickActionsHint(message: Int) {
    Text(
        text = stringResource(message),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().padding(MusePaddings.cardInner),
    )
}

@Composable
private fun QuickActionLabel(action: QuickAction) {
    Text(text = stringResource(action.labelRes), maxLines = 2, overflow = TextOverflow.Ellipsis)
}

private fun checklistShortcutHint(action: QuickAction): (@Composable () -> Unit)? =
    if (action == QuickAction.CHECKLIST) {
        { Text(stringResource(R.string.artifact_checklist_shortcut_hint)) }
    } else {
        null
    }

@Composable
private fun QuickActionIcon(action: QuickAction) {
    Icon(
        imageVector = action.icon,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.size(MuseIconSizes.iconMedium),
    )
}
