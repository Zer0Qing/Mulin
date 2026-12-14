package io.zer0.muse.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import io.zer0.muse.R
import io.zer0.muse.data.prompttemplate.PromptTemplate
import io.zer0.muse.data.prompttemplate.PromptTemplateDraft
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.theme.MuseSpacing

@Composable
internal fun PromptTemplateDraftDialog(
    template: PromptTemplate,
    currentInput: String,
    onApply: (content: String, replaceInput: String?) -> Unit,
    onDismiss: () -> Unit,
) {
    val templateDraft = remember(template) { PromptTemplateDraft(template) }
    var values by rememberSaveable(template.id, template.content) { mutableStateOf(hashMapOf<String, String>()) }
    var inputToReplace by rememberSaveable(template.id, template.content) { mutableStateOf<String?>(null) }
    val rendered = templateDraft.render(values)
    val replacement = inputToReplace
    if (replacement != null) {
        MuseDialog(
            onDismissRequest = { inputToReplace = null },
            title = stringResource(R.string.prompt_template_draft_replace),
            content = {
                val explanation = if (currentInput == replacement) {
                    R.string.prompt_template_draft_replace_confirm
                } else {
                    R.string.prompt_template_draft_changed
                }
                Text(stringResource(explanation))
            },
            confirmText = stringResource(R.string.prompt_template_draft_replace),
            onConfirm = { onApply(rendered, replacement) },
            confirmEnabled = currentInput == replacement,
            destructive = true,
        )
        return
    }

    val ready = rendered.isNotBlank() && templateDraft.fields.all { !values[it].isNullOrBlank() }
    MuseDialog(
        onDismissRequest = onDismiss,
        title = template.name,
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                templateDraft.fields.forEach { field ->
                    MuseTextField(
                        value = values[field].orEmpty(),
                        onValueChange = { values = HashMap(values).apply { put(field, it) } },
                        label = { Text(field) },
                        modifier = Modifier.fillMaxWidth(),
                        maxLines = 4,
                    )
                }
                if (templateDraft.fields.isNotEmpty()) {
                    Text(
                        stringResource(R.string.prompt_template_draft_preview),
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
                Text(rendered, style = MaterialTheme.typography.bodyMedium)
                if (currentInput.isNotBlank()) {
                    MuseCapsuleButton(
                        text = stringResource(R.string.prompt_template_draft_replace),
                        onClick = { inputToReplace = currentInput },
                        enabled = ready,
                        variant = IosCapsuleButtonVariant.Text,
                    )
                }
            }
        },
        confirmText = stringResource(
            if (currentInput.isBlank()) R.string.prompt_template_draft_insert else R.string.prompt_template_draft_append,
        ),
        onConfirm = { onApply(rendered, null) },
        confirmEnabled = ready,
    )
}
