@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package io.zer0.muse.quicktask

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.theme.MuseButtonSize
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.launch

internal val QuickTaskMaterial.labelResource: Int
    get() = when (this) {
        QuickTaskMaterial.ANY -> R.string.quick_task_material_any
        QuickTaskMaterial.TEXT -> R.string.quick_task_material_text
        QuickTaskMaterial.FILE -> R.string.quick_task_material_file
    }

@Composable
internal fun QuickTaskTemplateDialog(
    titleResource: Int,
    action: QuickTaskAction,
    initialName: String,
    initialOptions: QuickTaskTemplateOptions,
    onDismiss: () -> Unit,
    onSave: suspend (String, QuickTaskTemplateOptions) -> Unit,
    confirmResource: Int = R.string.quick_task_save,
) {
    val scope = rememberCoroutineScope()
    var name by rememberSaveable { mutableStateOf(initialName) }
    var material by rememberSaveable { mutableStateOf(initialOptions.material) }
    var includeSource by rememberSaveable { mutableStateOf(initialOptions.showSource) }
    var saving by remember { mutableStateOf(false) }
    var error by rememberSaveable { mutableStateOf<Int?>(null) }
    MuseDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = stringResource(titleResource),
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
                Text(stringResource(action.titleResource), style = MaterialTheme.typography.bodyMedium)
                MuseTextField(
                    name,
                    onValueChange = {
                        name = it.take(QuickTaskStore.MAX_NAME)
                        error = null
                    },
                    singleLine = true,
                    enabled = !saving,
                    label = { Text(stringResource(R.string.quick_task_template_name)) },
                )
                QuickTaskMaterial.entries.forEach { choice ->
                    val checked = choice == material
                    MuseCapsuleButton(
                        text = stringResource(choice.labelResource),
                        onClick = { material = choice },
                        enabled = !saving,
                        modifier = Modifier.semantics { selected = checked },
                        variant = if (checked) IosCapsuleButtonVariant.Primary else IosCapsuleButtonVariant.Secondary,
                    )
                }
                TaskTextButton(
                    if (includeSource) R.string.quick_task_template_hide_source else R.string.quick_task_template_show_source,
                    enabled = !saving,
                ) { includeSource = !includeSource }
                Text(stringResource(R.string.quick_task_template_scope), style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmText = stringResource(confirmResource),
        confirmEnabled = name.isNotBlank() && !saving,
        onConfirm = {
            if (!saving && name.isNotBlank()) {
                saving = true
                error = null
                scope.launch {
                    try {
                        resultOf { onSave(name, QuickTaskTemplateOptions(material, includeSource)) }
                            .onSuccess { onDismiss() }
                            .onError { _, failure ->
                                Logger.w("QuickTask", "Could not save task template", failure)
                                error = when (failure) {
                                    is QuickTaskTemplateFull -> R.string.quick_task_template_full
                                    is QuickTaskTemplateExists -> R.string.quick_task_template_exists
                                    else -> R.string.quick_task_operation_failed
                                }
                            }
                    } finally {
                        saving = false
                    }
                }
            }
        },
    )
}

@Composable
internal fun QuickTaskTemplatesContent(
    library: QuickTaskLibrary,
    busy: Boolean,
    widgetAdded: Boolean,
    widgetNotice: Int?,
    onImport: () -> Unit,
    onUse: (QuickTaskTemplate) -> Unit,
    onEdit: (QuickTaskTemplate) -> Unit,
    onShare: (QuickTaskTemplate) -> Unit,
    onRemove: (QuickTaskTemplate) -> Unit,
    onWidgetTemplate: (String?) -> Unit,
    onAddWidget: () -> Unit,
) {
    var removeId by rememberSaveable { mutableStateOf<String?>(null) }
    val widgetTemplate = library.templates.firstOrNull { it.id == library.widgetTemplateId }

    CardGroup(
        title = { Text(stringResource(R.string.quick_task_templates)) },
    ) {
        content(key = "templates-actions") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = MusePaddings.screen, vertical = MuseSpacing.sm),
                verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
            ) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                ) {
                    MuseCapsuleButton(
                        text = stringResource(R.string.quick_task_import),
                        onClick = onImport,
                        enabled = !busy,
                        variant = IosCapsuleButtonVariant.Secondary,
                        size = MuseButtonSize.Compact,
                        leadingIcon = MuseIcons.download,
                        fillWidth = false,
                    )
                    if (!widgetAdded) {
                        MuseCapsuleButton(
                            text = stringResource(R.string.quick_task_widget_add),
                            onClick = onAddWidget,
                            enabled = !busy,
                            variant = IosCapsuleButtonVariant.Secondary,
                            size = MuseButtonSize.Compact,
                            leadingIcon = MuseIcons.plus,
                            fillWidth = false,
                        )
                    }
                }
                if (widgetTemplate != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = stringResource(R.string.quick_task_widget_template, widgetTemplate.name),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        TaskTextButton(R.string.quick_task_widget_clear, !busy) { onWidgetTemplate(null) }
                    }
                }
                if (!widgetAdded) {
                    widgetNotice?.let {
                        Text(
                            text = stringResource(it),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
        library.templates.forEach { template ->
            content(key = template.id) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("quick-task-template:${template.id}")
                        .padding(horizontal = MusePaddings.screen, vertical = MuseSpacing.sm),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                    ) {
                        Icon(
                            imageVector = when (template.action) {
                                QuickTaskAction.CALENDAR -> MuseIcons.calendar
                                QuickTaskAction.TODO -> MuseIcons.check
                                QuickTaskAction.CHECKLIST -> MuseIcons.fileText
                            },
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(MuseIconSizes.iconSmall),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = template.name,
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (template.name != stringResource(template.action.titleResource)) {
                                Text(
                                    text = stringResource(template.action.titleResource),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        MuseCapsuleButton(
                            text = template.name,
                            onClick = { onUse(template) },
                            enabled = !busy,
                            variant = IosCapsuleButtonVariant.Secondary,
                            size = MuseButtonSize.Compact,
                            fillWidth = false,
                        )
                    }
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                    ) {
                        TaskTextButton(R.string.quick_task_edit_template, !busy) { onEdit(template) }
                        if (template.id != library.widgetTemplateId) {
                            TaskTextButton(R.string.quick_task_widget_use_template, !busy) { onWidgetTemplate(template.id) }
                        }
                        TaskTextButton(R.string.quick_task_share, !busy) { onShare(template) }
                        TaskTextButton(R.string.quick_task_remove, !busy) { removeId = template.id }
                    }
                }
            }
        }
    }
    val remove = library.templates.firstOrNull { it.id == removeId }
    if (remove != null) {
        MuseDialog(
            onDismissRequest = { removeId = null },
            title = stringResource(R.string.quick_task_remove_template),
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                    Text(remove.name)
                    if (remove.id == library.widgetTemplateId) Text(stringResource(R.string.quick_task_remove_widget_template_body))
                }
            },
            confirmText = stringResource(R.string.quick_task_remove),
            confirmEnabled = !busy,
            onConfirm = {
                onRemove(remove)
                removeId = null
            },
            destructive = true,
        )
    }
}
