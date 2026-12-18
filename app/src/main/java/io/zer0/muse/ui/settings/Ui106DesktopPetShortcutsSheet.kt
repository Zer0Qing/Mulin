package io.zer0.muse.ui.settings

import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.desktoppet.PET_MAX_SHORTCUTS
import io.zer0.muse.desktoppet.PetAction
import io.zer0.muse.desktoppet.label
import io.zer0.muse.desktoppet.petChatName
import io.zer0.muse.ui.common.form.MuseBottomSheet
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseCheckbox
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.common.surface.navigationItem
import io.zer0.muse.ui.theme.MusePaddings
import kotlinx.coroutines.flow.flowOf
import org.koin.core.context.GlobalContext

@Composable
internal fun Ui106DesktopPetShortcutsSheet(
    title: String,
    selected: Set<PetAction>,
    appSummary: String?,
    canSave: Boolean,
    onDismiss: () -> Unit,
    onChooseApp: () -> Unit,
    onToggle: (PetAction, Boolean) -> Unit,
    onSave: () -> Unit,
) {
    val context = LocalContext.current
    val assistant by remember {
        GlobalContext.getOrNull()?.getOrNull<AssistantRepository>()?.observeById(AssistantRepository.BUILT_IN_ASSISTANT_ID)
            ?: flowOf(null)
    }.collectAsStateWithLifecycle(initialValue = null)
    MuseBottomSheet(
        onDismissRequest = onDismiss,
        scrollContent = false,
        headerContent = {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(
                stringResource(R.string.desktop_pet_shortcut_limit, PET_MAX_SHORTCUTS),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        footerContent = {
            MuseCapsuleButton(
                text = stringResource(R.string.ui106_looks_pet_save_shortcuts),
                fillWidth = false,
                enabled = canSave,
                onClick = onSave,
            )
        },
    ) {
        LazyColumn {
            items(PetAction.entries, key = { it.key }) { action ->
                val checked = action in selected
                val enabled = if (checked) selected.size > 1 else selected.size < PET_MAX_SHORTCUTS
                MuseListItem(
                    modifier = Modifier.toggleable(value = checked, enabled = enabled, role = Role.Checkbox) { include ->
                        onToggle(action, include)
                    },
                    minHeight = MusePaddings.touchTarget,
                    headlineContent = {
                        Text(
                            text = action.label(context, assistant?.petChatName()),
                            color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    },
                    trailingContent = { MuseCheckbox(checked, onCheckedChange = null, enabled = enabled) },
                )
            }
            if (PetAction.APP in selected) {
                item(key = "app_target") {
                    CardGroup {
                        navigationItem(
                            title = stringResource(R.string.desktop_pet_choose_app),
                            subtitle = appSummary,
                            icon = MuseIcons.square,
                            titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
                            onClick = onChooseApp,
                        )
                    }
                }
            }
        }
    }
}
