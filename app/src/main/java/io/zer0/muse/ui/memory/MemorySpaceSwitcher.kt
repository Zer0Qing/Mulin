package io.zer0.muse.ui.memory

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.Logger
import io.zer0.memory.space.MemorySpaceEntity
import io.zer0.memory.space.MemorySpaceWithCount
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseAnchoredMenu
import io.zer0.muse.ui.common.form.MuseBottomSheet
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseFormDialog
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.state.MuseLoadingState
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.common.surface.MuseSurface
import io.zer0.muse.ui.settings.SettingsSubPageScaffold
import io.zer0.muse.ui.theme.MuseActionColors
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.semiLarge
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.koin.androidx.compose.koinViewModel
import org.koin.compose.koinInject

/**
 * 以选中空间作入口，让长名称在单选列表中完整换行。
 */
@Composable
fun SpaceSwitcherRow(spaces: List<MemorySpaceEntity>, selectedSpaceId: String, onSelect: (String) -> Unit, modifier: Modifier = Modifier) {
    if (spaces.isEmpty()) return
    var showSpaces by rememberSaveable { mutableStateOf(false) }
    val defaultLabel = stringResource(R.string.memory_space_default_name)
    val selectedSpace = spaces.firstOrNull { it.id == selectedSpaceId }
    MuseListItem(
        modifier = modifier,
        minHeight = MuseIconSizes.touchTarget,
        onClick = { showSpaces = true },
        leadingContent = { Icon(MuseIcons.folder, contentDescription = null) },
        headlineContent = {
            Text(
                selectedSpace?.let { memorySpaceDisplayName(it.name, defaultLabel) }
                    ?: stringResource(R.string.memory_space_entry),
            )
        },
        trailingContent = { Icon(MuseIcons.chevronDown, contentDescription = null) },
    )
    if (showSpaces) {
        MuseBottomSheet(
            onDismissRequest = { showSpaces = false },
            headerContent = { Text(stringResource(R.string.memory_space_entry), style = MaterialTheme.typography.titleMedium) },
        ) {
            Column(Modifier.selectableGroup()) {
                spaces.forEach { space ->
                    Ui106GraphChoiceRow(
                        text = memorySpaceDisplayName(space.name, defaultLabel),
                        selected = space.id == selectedSpaceId,
                        onClick = {
                            onSelect(space.id)
                            showSpaces = false
                        },
                    )
                }
            }
        }
    }
}

/**
 * 空间管理与记忆内容管理分开，便于在合并前后查看记忆。
 */
@Composable
fun MemorySpaceManageScreen(onBack: () -> Unit, onOpenMemory: () -> Unit, viewModel: MemorySpaceViewModel = koinViewModel()) {
    val spaces by viewModel.spacesWithCount.collectAsStateWithLifecycle()
    val operationMessage by viewModel.operationMessage.collectAsStateWithLifecycle()
    val assistants = koinInject<io.zer0.muse.data.assistant.AssistantRepository>()
    val memoryAccessAssistants by assistants.observeAll.collectAsStateWithLifecycle(initialValue = null)
    val settings: SettingsRepository = koinInject()
    val memoryAccessEnabled by settings.memoryEnabledFlow.collectAsStateWithLifecycle(initialValue = null)
    val scope = rememberCoroutineScope()
    val openFailed = stringResource(R.string.ui106_graph_space_open_failed)
    var openingSpace by remember { mutableStateOf(false) }
    var showCreateDialog by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<MemorySpaceWithCount?>(null) }
    var detailsId by rememberSaveable { mutableStateOf<String?>(null) }
    var mergeTarget by remember { mutableStateOf<MemorySpaceWithCount?>(null) }
    val defaultSpaceLabel = stringResource(R.string.memory_space_default_name)

    SettingsSubPageScaffold(
        title = stringResource(R.string.memory_space_manage_title),
        onBack = onBack,
        headerActions = {
            MuseTactileButton(
                icon = MuseIcons.plus,
                onClick = { showCreateDialog = true },
                contentDescription = stringResource(R.string.memory_space_create),
                tint = MaterialTheme.colorScheme.primary,
            )
        },
    ) {
        operationMessage?.let { msg ->
            item(key = "space_operation_message") {
                MuseSurface(
                    shape = MuseShapes.semiLarge,
                    color = MuseActionColors.neutralContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(MusePaddings.itemGap),
                        modifier = Modifier.padding(
                            start = MusePaddings.itemGap,
                            end = MusePaddings.tightGap,
                            top = MusePaddings.tightGap,
                            bottom = MusePaddings.tightGap,
                        ),
                    ) {
                        Text(
                            text = msg,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MuseActionColors.neutralContent,
                            modifier = Modifier.weight(1f),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        MuseCapsuleButton(
                            text = stringResource(R.string.common_confirm),
                            onClick = viewModel::clearOperationMessage,
                            variant = IosCapsuleButtonVariant.Text,
                            fillWidth = false,
                        )
                    }
                }
            }
        }

        if (spaces.isEmpty()) {
            item(key = "ui106_graph_no_spaces") {
                Text(
                    text = stringResource(R.string.ui106_graph_no_spaces),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(MuseSpacing.md),
                )
            }
        } else {
            item(key = "space_list_card") {
                CardGroup(title = { Text(stringResource(R.string.memory_space_entry)) }) {
                    spaces.forEachIndexed { index, space ->
                        val displayName = memorySpaceDisplayName(space.name, defaultSpaceLabel)
                        val countSub = stringResource(R.string.memory_space_fact_count, space.factCount)
                        item(
                            key = space.id,
                            onClick = { detailsId = space.id },
                            leadingContent = {
                                Icon(
                                    imageVector = MuseIcons.folder,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(MuseIconSizes.iconMedium),
                                )
                            },
                            headlineContent = { Text(displayName) },
                            supportingContent = { Text(countSub) },
                            trailingContent = {
                                var menuExpanded by remember { mutableStateOf(false) }
                                Box {
                                    MuseTactileButton(
                                        icon = MuseIcons.moreHorizontal,
                                        onClick = { menuExpanded = true },
                                        contentDescription = stringResource(R.string.settings_mcp_more),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    MuseAnchoredMenu(
                                        expanded = menuExpanded,
                                        onDismissRequest = { menuExpanded = false },
                                        alignEnd = true,
                                    ) {
                                        MuseListItem(
                                            onClick = {
                                                menuExpanded = false
                                                renameTarget = space
                                            },
                                            leadingContent = {
                                                Icon(
                                                    imageVector = MuseIcons.edit,
                                                    contentDescription = null,
                                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    modifier = Modifier.size(MuseIconSizes.iconSmall),
                                                )
                                            },
                                            headlineContent = { Text(stringResource(R.string.memory_space_rename)) },
                                        )
                                        if (index > 0) {
                                            MuseListItem(
                                                onClick = {
                                                    menuExpanded = false
                                                    viewModel.reorderSpaces(
                                                        spaces.toMutableList().apply {
                                                            add(index - 1, removeAt(index))
                                                        }.map { it.id },
                                                    )
                                                },
                                                leadingContent = {
                                                    Icon(
                                                        imageVector = MuseIcons.arrowUp,
                                                        contentDescription = null,
                                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        modifier = Modifier.size(MuseIconSizes.iconSmall),
                                                    )
                                                },
                                                headlineContent = {
                                                    Text(stringResource(R.string.prompt_template_manager_move_up))
                                                },
                                            )
                                        }
                                        if (index < spaces.lastIndex) {
                                            MuseListItem(
                                                onClick = {
                                                    menuExpanded = false
                                                    viewModel.reorderSpaces(
                                                        spaces.toMutableList().apply {
                                                            add(index + 1, removeAt(index))
                                                        }.map { it.id },
                                                    )
                                                },
                                                leadingContent = {
                                                    Icon(
                                                        imageVector = MuseIcons.arrowDown,
                                                        contentDescription = null,
                                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        modifier = Modifier.size(MuseIconSizes.iconSmall),
                                                    )
                                                },
                                                headlineContent = {
                                                    Text(stringResource(R.string.prompt_template_manager_move_down))
                                                },
                                            )
                                        }
                                        if (space.id != MemorySpaceEntity.DEFAULT_SPACE_ID) {
                                            MuseListItem(
                                                onClick = {
                                                    menuExpanded = false
                                                    mergeTarget = space
                                                },
                                                leadingContent = {
                                                    Icon(
                                                        imageVector = MuseIcons.gitMerge,
                                                        contentDescription = null,
                                                        tint = MaterialTheme.colorScheme.error,
                                                        modifier = Modifier.size(MuseIconSizes.iconSmall),
                                                    )
                                                },
                                                headlineContent = {
                                                    Text(
                                                        text = stringResource(R.string.ux89_memory_space_merge_action),
                                                        color = MaterialTheme.colorScheme.error,
                                                    )
                                                },
                                            )
                                        }
                                    }
                                }
                            },
                        )
                    }
                }
            }
        }
        item(key = "space_open_memory") {
            CardGroup {
                item(
                    onClick = onOpenMemory,
                    headlineContent = { Text(stringResource(R.string.ux89_memory_open_manager)) },
                    trailingContent = {
                        Icon(
                            imageVector = MuseIcons.chevronRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(MuseIconSizes.iconSmall),
                        )
                    },
                )
            }
        }
    }

    val detail = spaces.firstOrNull { it.id == detailsId }
    if (detail != null) {
        MuseBottomSheet(
            onDismissRequest = { if (!openingSpace) detailsId = null },
            canDismiss = { !openingSpace },
            headerContent = {
                Text(
                    text = stringResource(R.string.memory_space_entry),
                    style = MaterialTheme.typography.titleMedium,
                )
            },
        ) {
            Text(
                text = memorySpaceDisplayName(detail.name, defaultSpaceLabel),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(bottom = MuseSpacing.xs),
            )
            Text(
                text = stringResource(R.string.memory_space_fact_count, detail.factCount),
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.padding(bottom = MuseSpacing.md),
            )
            val accessAssistants = memoryAccessAssistants
            val accessEnabled = memoryAccessEnabled
            if (accessAssistants != null && accessEnabled != null) {
                Ui106MemoryHeading(R.string.ui107_memory_space_access)
                val enabledAssistants = accessAssistants.filter { assistant ->
                    accessEnabled && assistant.enabled && assistant.memoryEnabled &&
                        io.zer0.muse.data.assistant.AssistantMemoryAccessPolicy.canReadAssistantFacts(
                            assistant.id, assistant.useGlobalMemory,
                        )
                }
                if (enabledAssistants.isEmpty()) {
                    Text(stringResource(R.string.ui107_memory_space_access_empty), style = MaterialTheme.typography.bodyMedium)
                } else {
                    enabledAssistants.forEach { assistant ->
                        Text(
                            text = assistant.name.ifBlank { stringResource(R.string.ui107_memory_personal) },
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }
            if (openingSpace) {
                MuseLoadingState()
            } else {
                MuseListItem(
                    onClick = {
                        openingSpace = true
                        scope.launch {
                            try {
                                settings.saveCurrentSpaceId(detail.id)
                                detailsId = null
                                onOpenMemory()
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (failure: Exception) {
                                Logger.w("MemorySpaceManageScreen", "打开记忆空间失败", failure)
                                MuseToast.show(openFailed)
                            } finally {
                                openingSpace = false
                            }
                        }
                    },
                    leadingContent = { Icon(MuseIcons.book, contentDescription = null) },
                    headlineContent = { Text(stringResource(R.string.ui106_graph_space_open)) },
                    trailingContent = { Icon(MuseIcons.chevronRight, contentDescription = null) },
                )
            }
        }
    }

    if (showCreateDialog) {
        SpaceCreateDialog(
            onConfirm = { name ->
                viewModel.createSpace(name)
                showCreateDialog = false
            },
            onDismiss = { showCreateDialog = false },
        )
    }
    renameTarget?.let { target ->
        SpaceRenameDialog(
            initialName = target.name,
            onConfirm = { newName ->
                viewModel.renameSpace(target.id, newName)
                renameTarget = null
            },
            onDismiss = { renameTarget = null },
        )
    }
    mergeTarget?.let { target ->
        val defaultSpaceName = spaces.firstOrNull { it.id == MemorySpaceEntity.DEFAULT_SPACE_ID }?.name
        Ux89MemorySpaceMergeDialog(
            sourceName = memorySpaceDisplayName(target.name, defaultSpaceLabel),
            destinationName = memorySpaceDisplayName(defaultSpaceName ?: MemorySpaceEntity.DEFAULT_SPACE_NAME, defaultSpaceLabel),
            consequence = stringResource(R.string.audit_memory_space_delete_consequence),
            onConfirm = {
                viewModel.deleteSpace(target.id)
                mergeTarget = null
            },
            onDismiss = { mergeTarget = null },
            onOpenMemory = onOpenMemory,
        )
    }
}

@Composable
internal fun Ux89MemorySpaceMergeDialog(
    sourceName: String,
    destinationName: String,
    consequence: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    onOpenMemory: () -> Unit,
) {
    MuseFormDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.ux89_memory_space_merge_title),
        subtitle = stringResource(
            R.string.ux89_memory_space_merge_destination,
            sourceName,
            destinationName,
        ), // essential: Names the source and destination before the irreversible merge.
        confirmText = stringResource(R.string.ux89_memory_space_merge_action),
        onConfirm = onConfirm,
        onDismiss = onDismiss,
        destructive = true,
        dismissOnClickOutside = true,
    ) {
        Text(
            text = consequence,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Start,
        )
        MuseCapsuleButton(
            text = stringResource(R.string.ux89_memory_open_manager),
            onClick = {
                onDismiss()
                onOpenMemory()
            },
            variant = IosCapsuleButtonVariant.Text,
            labelMaxLines = 2,
        )
    }
}

@Composable
private fun SpaceCreateDialog(onConfirm: (String) -> Unit, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf("") }
    MuseFormDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.memory_space_create_title),
        confirmEnabled = name.isNotBlank(),
        onConfirm = { onConfirm(name.trim()) },
        onDismiss = onDismiss,
        content = {
            MuseTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text(stringResource(R.string.memory_space_name_label)) },
                singleLine = true,
            )
        },
    )
}

@Composable
private fun SpaceRenameDialog(initialName: String, onConfirm: (String) -> Unit, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf(initialName) }
    MuseFormDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.memory_space_rename_title),
        confirmEnabled = name.isNotBlank(),
        onConfirm = { onConfirm(name.trim()) },
        onDismiss = onDismiss,
        content = {
            MuseTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text(stringResource(R.string.memory_space_name_label)) },
                singleLine = true,
            )
        },
    )
}
