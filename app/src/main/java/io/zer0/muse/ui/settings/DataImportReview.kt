package io.zer0.muse.ui.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import io.zer0.common.FileSizeFormatter
import io.zer0.muse.R
import io.zer0.muse.data.`import`.ConversationImportConflict
import io.zer0.muse.data.`import`.ConversationImportPlan
import io.zer0.muse.data.`import`.ConversationImportPolicy
import io.zer0.muse.data.`import`.ConversationImportPreview
import io.zer0.muse.data.`import`.ConversationImportRow
import io.zer0.muse.data.`import`.ImportConfigurationKind
import io.zer0.muse.data.`import`.planConversationImport
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseCheckbox
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.navigationItem
import io.zer0.muse.ui.common.surface.switchItem
import io.zer0.muse.ui.theme.MuseButtonSize
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSettingsSizes
import io.zer0.muse.ui.theme.MuseSpacing

private enum class ImportReviewScope(@StringRes val action: Int, @StringRes val question: Int) {
    Sessions(R.string.import_review_sessions, R.string.import_review_confirm_sessions),
    Configuration(R.string.import_review_configuration, R.string.import_review_confirm_configuration),
    Both(R.string.import_review_both, R.string.import_review_confirm_both),
}

@Composable
internal fun ImportPreview(
    preview: ConversationImportPreview,
    source: ImportSource,
    changed: Boolean,
    onBack: () -> Unit,
    onChooseAnotherFile: () -> Unit,
    onConfirm: (Set<String>, ConversationImportPolicy, Boolean, (String, Int) -> String) -> Unit,
) {
    var selected by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    var policy by rememberSaveable { mutableStateOf(ConversationImportPolicy.KeepCopy) }
    var configuration by rememberSaveable { mutableStateOf(false) }
    var showDetails by rememberSaveable { mutableStateOf(false) }
    var confirm by rememberSaveable { mutableStateOf(false) }
    val resources = LocalResources.current
    val mismatch = preview.formats.any { !source.accepts(it) }
    val canReview = !mismatch && preview.digest.isNotEmpty()
    val selectable = remember(preview.rows) { preview.rows.filter { it.conflict != ConversationImportConflict.AlreadyImported } }
    val selectedIds = remember(selected) { selected.toHashSet() }
    val chosen = remember(selectable, selectedIds) { selectable.filter { it.conversation.id in selectedIds } }
    val plan = remember(chosen, policy) { planConversationImport(chosen, policy) }
    val includeConfiguration = configuration && preview.hasConfiguration
    val scope = if (!canReview) {
        null
    } else if (plan.rows.isNotEmpty()) {
        if (includeConfiguration) ImportReviewScope.Both else ImportReviewScope.Sessions
    } else {
        ImportReviewScope.Configuration.takeIf { includeConfiguration }
    }
    val skipped = chosen.size - plan.rows.size
    val configurationLabel = stringResource(
        when {
            preview.configurationKinds.size > 1 -> R.string.import_review_provider_and_assistant_settings
            ImportConfigurationKind.Assistant in preview.configurationKinds -> R.string.import_review_assistant_settings
            else -> R.string.import_review_provider_settings
        },
    )
    SettingsSubPageScaffold(title = stringResource(R.string.import_review_title), onBack = onBack) {
        item { ImportFileSummary(preview, mismatch, changed) }
        if (canReview && (selectable.isNotEmpty() || preview.hasConfiguration)) {
            item {
                CardGroup(title = { Text(stringResource(R.string.import_review_content)) }) {
                    if (selectable.isNotEmpty()) {
                        switchItem(
                            title = stringResource(R.string.settings_import_conversations_count, selectable.size),
                            checked = chosen.isNotEmpty(),
                            titleMaxLines = Int.MAX_VALUE,
                            onCheckedChange = { checked ->
                                selected = if (checked) ArrayList(selectable.map { it.conversation.id }) else arrayListOf()
                            },
                        )
                    }
                    if (preview.hasConfiguration) {
                        switchItem(
                            title = configurationLabel,
                            checked = includeConfiguration,
                            onCheckedChange = { configuration = it },
                            titleMaxLines = Int.MAX_VALUE,
                        )
                    }
                }
            }
        }
        if (preview.rows.isNotEmpty()) {
            item {
                ImportSessionDetails(
                    showDetails = showDetails,
                    allImported = selectable.isEmpty(),
                    onToggleDetails = { showDetails = !showDetails },
                )
            }
            if (showDetails && canReview && selectable.isNotEmpty()) {
                item {
                    val allSelected = chosen.size == selectable.size
                    CardGroup {
                        navigationItem(
                            title = stringResource(if (allSelected) R.string.ui107_importdata_clear else R.string.ui107_importdata_all),
                            titleMaxLines = Int.MAX_VALUE,
                            onClick = {
                                selected = if (allSelected) arrayListOf() else ArrayList(selectable.map { it.conversation.id })
                            },
                        )
                    }
                }
            }
            if (showDetails) {
                items(preview.rows, key = { it.conversation.id }) { row ->
                    CardGroup {
                        content {
                            ImportConversationChoice(
                                row = row,
                                checked = row.conversation.id in selectedIds,
                                repeated = row.conversation.id in plan.repeated,
                                enabled = canReview,
                                onToggle = { checked ->
                                    selected = if (checked) ArrayList(selectedIds + row.conversation.id)
                                    else ArrayList(selectedIds - row.conversation.id)
                                },
                            )
                        }
                    }
                }
            }
        }
        if (canReview && plan.conflictCount > 0) {
            item { ImportTitlePolicy(plan, policy, onSelect = { policy = it }) }
        }
        if (canReview && skipped > 0 && plan.rows.isEmpty()) {
            item {
                Text(
                    stringResource(R.string.import_review_titles_skipped, skipped),
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                if (canReview && (selectable.isNotEmpty() || preview.hasConfiguration)) {
                    MuseCapsuleButton(
                        text = stringResource(scope?.action ?: R.string.import_review_import),
                        enabled = scope != null,
                        onClick = { confirm = true },
                        size = MuseButtonSize.Large,
                        labelMaxLines = Int.MAX_VALUE,
                    )
                }
                MuseCapsuleButton(
                    text = stringResource(R.string.import_review_choose_another),
                    onClick = onChooseAnotherFile,
                    variant = IosCapsuleButtonVariant.Secondary,
                    size = MuseButtonSize.Large,
                    labelMaxLines = Int.MAX_VALUE,
                )
            }
        }
    }
    if (confirm && scope != null) {
        ImportConfirmation(scope, plan, skipped, configurationLabel, onDismiss = { confirm = false }) {
            confirm = false
            onConfirm(selectedIds, policy, includeConfiguration) { title, number ->
                resources.getString(R.string.ui107_importdata_copy_title, title, number)
            }
        }
    }
}

@Composable
private fun ImportFileSummary(preview: ConversationImportPreview, mismatch: Boolean, changed: Boolean) {
    CardGroup {
        content {
            Column(
                Modifier.fillMaxWidth().padding(MusePaddings.cardInner).semantics { liveRegion = LiveRegionMode.Polite },
                verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
            ) {
                Text(preview.name ?: stringResource(R.string.ui107_importdata_document), style = MaterialTheme.typography.titleMedium)
                preview.formats.forEach { Text(it.label(), style = MaterialTheme.typography.bodySmall) }
                if (preview.digest.isNotEmpty()) Text(FileSizeFormatter.format(preview.size), style = MaterialTheme.typography.bodySmall)
                if (changed) Text(stringResource(R.string.ui107_importdata_changed))
                if (mismatch) {
                    Text(stringResource(R.string.ui107_importdata_wrong_source))
                } else if (preview.rows.isEmpty() && !preview.hasConfiguration && !preview.diagnostics.rikkaHubConfigurationMalformed) {
                    Text(stringResource(R.string.import_review_no_content))
                }
                ImportIssues(preview.diagnostics, preview.duplicatesInFile)
            }
        }
    }
}

@Composable
private fun ImportSessionDetails(showDetails: Boolean, allImported: Boolean, onToggleDetails: () -> Unit) {
    CardGroup {
        if (allImported) {
            content {
                Text(
                    stringResource(R.string.import_review_all_imported),
                    modifier = Modifier.padding(MusePaddings.cardInner).semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        }
        navigationItem(
            title = stringResource(R.string.import_review_session_details),
            expanded = showDetails,
            titleMaxLines = Int.MAX_VALUE,
            onClick = onToggleDetails,
        )
    }
}

@Composable
private fun ImportTitlePolicy(plan: ConversationImportPlan, policy: ConversationImportPolicy, onSelect: (ConversationImportPolicy) -> Unit) {
    CardGroup(
        title = { Text(stringResource(R.string.ui107_importdata_conflicts, plan.conflictCount)) },
        modifier = Modifier.selectableGroup(),
    ) {
        content {
            ImportRadioRow(stringResource(R.string.ui107_importdata_copy), policy == ConversationImportPolicy.KeepCopy) {
                onSelect(ConversationImportPolicy.KeepCopy)
            }
        }
        content {
            ImportRadioRow(stringResource(R.string.ui107_importdata_skip), policy == ConversationImportPolicy.Skip) {
                onSelect(ConversationImportPolicy.Skip)
            }
        }
    }
}

@Composable
private fun ImportConfirmation(
    scope: ImportReviewScope,
    plan: ConversationImportPlan,
    skipped: Int,
    configurationLabel: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    MuseDialog(
        title = stringResource(scope.question),
        onDismissRequest = onDismiss,
        content = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                if (plan.rows.isNotEmpty()) {
                    Text(stringResource(R.string.ui107_importdata_preserved, plan.rows.size))
                    when {
                        skipped > 0 -> Text(stringResource(R.string.import_review_titles_skipped, skipped))
                        plan.conflictCount > 0 -> Text(stringResource(R.string.import_review_title_copies))
                    }
                }
                if (scope != ImportReviewScope.Sessions) {
                    Text(configurationLabel)
                    Text(stringResource(R.string.import_review_config_conflicts))
                }
            }
        },
        confirmText = stringResource(scope.action),
        onConfirm = onConfirm,
    )
}

@Composable
private fun ImportConversationChoice(
    row: ConversationImportRow,
    checked: Boolean,
    repeated: Boolean,
    enabled: Boolean,
    onToggle: (Boolean) -> Unit,
) {
    val conflict = when (row.conflict) {
        ConversationImportConflict.AlreadyImported -> stringResource(R.string.ui107_importdata_already)
        ConversationImportConflict.SameTitle -> stringResource(R.string.ui107_importdata_same_title)
        ConversationImportConflict.New -> if (repeated) stringResource(R.string.ui107_importdata_same_title) else null
    }
    val count = stringResource(R.string.settings_import_messages_count, row.conversation.messageCount)
    val alreadyImported = row.conflict == ConversationImportConflict.AlreadyImported
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = MuseSettingsSizes.rowMinHeight)
            .toggleable(
                value = checked || alreadyImported,
                enabled = enabled && !alreadyImported,
                role = Role.Checkbox,
                onValueChange = onToggle,
            )
            .padding(MusePaddings.cardInner),
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
            Text(row.conversation.title, style = MaterialTheme.typography.titleSmall)
            listOfNotNull(row.assistantName.takeIf(String::isNotBlank), count, conflict).forEach {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        MuseCheckbox(checked = checked || alreadyImported, onCheckedChange = null, enabled = enabled && !alreadyImported)
    }
}
