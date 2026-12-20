package io.zer0.muse.ui.assistant

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.Logger
import io.zer0.common.Result
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.assistant.AssistantTextField
import io.zer0.muse.data.assistant.hasKnowledgeSelection
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseSelectionSheet
import io.zer0.muse.ui.common.settings.ChevronRight
import io.zer0.muse.ui.common.state.MuseLoadingState
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.flow.first
import org.koin.compose.koinInject

@Composable
internal fun AssistantPromptTemplateResult(
    draft: AssistantTextDraft,
    selectedTemplateId: String?,
    onConsumed: (applied: Boolean) -> Unit,
) {
    if (selectedTemplateId == null || draft.saving) return
    val settings: SettingsRepository = koinInject()
    val latestOnConsumed by rememberUpdatedState(onConsumed)
    val unavailable = stringResource(R.string.ui107_assistant_template_unavailable)
    val loadFailed = stringResource(R.string.prompt_template_manager_load_failed)
    LaunchedEffect(draft, settings, selectedTemplateId) {
        when (val result = resultOf {
            settings.promptTemplateLibraryFlow.first().firstOrNull { it.id == selectedTemplateId }
        }) {
            is Result.Success -> {
                val template = result.data
                if (template == null) {
                    MuseToast.show(unavailable)
                } else {
                    draft.edit(AssistantTextField.SYSTEM_PROMPT, template.content)
                }
                latestOnConsumed(template != null)
            }
            is Result.Error -> {
                Logger.w("AssistantPrompt", "Could not reopen selected prompt template", result.throwable)
                MuseToast.show(loadFailed)
                latestOnConsumed(false)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AssistantPromptFields(draft: AssistantTextDraft, onOpenTemplates: (() -> Unit)?) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(MuseSpacing.lg),
        verticalArrangement = Arrangement.spacedBy(MuseSpacing.xl),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.md)) {
            AssistantDraftTextField(
                draft,
                AssistantTextField.SYSTEM_PROMPT,
                label = R.string.assistant_detail_system_prompt_label,
                minLines = 4,
                maxLines = 6,
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
            ) {
                Ui106AssistantPromptTemplates(draft, onOpenTemplates)
                AssistantBuiltinPromptAction(draft)
            }
        }
        AssistantDraftTextField(
            draft,
            AssistantTextField.PERSONA,
            label = R.string.assistant_detail_persona_definition_label,
            help = R.string.assistant_detail_persona_definition_hint,
            minLines = 2,
        )
        AssistantDraftTextField(
            draft,
            AssistantTextField.THINKING,
            label = R.string.assistant_detail_thinking_chain_label,
            help = R.string.assistant_detail_thinking_chain_hint,
            minLines = 2,
        )
        AssistantDraftTextField(
            draft,
            AssistantTextField.MESSAGE_TEMPLATE,
            label = R.string.assistant_detail_message_template_label,
            minLines = 2,
        )
        AssistantDraftTextField(
            draft,
            AssistantTextField.PRESET_MESSAGES,
            label = R.string.assistant_detail_preset_messages_label,
            help = R.string.assistant_edit_preset_hint,
            minLines = 2,
        )
    }
}

@Composable
internal fun Ui106AssistantPromptTemplates(draft: AssistantTextDraft, onOpenTemplates: (() -> Unit)? = null) {
    var open by rememberSaveable { mutableStateOf(false) }
    var templateId by rememberSaveable { mutableStateOf<String?>(null) }
    val title = stringResource(R.string.ui106_assistant_choose_template)
    MuseCapsuleButton(
        text = title,
        onClick = onOpenTemplates ?: { open = true },
        enabled = !draft.saving,
        modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget),
        variant = IosCapsuleButtonVariant.Secondary,
        fillWidth = false,
        labelMaxLines = Int.MAX_VALUE,
    )
    if (onOpenTemplates == null && open) {
        val settings: SettingsRepository = koinInject()
        val templates by settings.promptTemplatesFlow.collectAsStateWithLifecycle(initialValue = null)
        val library = templates
        val selected = library?.firstOrNull { it.id == templateId }
        key(selected?.id) {
            MuseSelectionSheet(
                title = selected?.name ?: title,
                onDismissRequest = {
                    if (templateId != null) templateId = null else open = false
                },
                footerContent = selected?.let { template ->
                    {
                        MuseCapsuleButton(
                            text = stringResource(R.string.ui106_assistant_use_template),
                            enabled = !draft.saving,
                            onClick = {
                                draft.edit(AssistantTextField.SYSTEM_PROMPT, template.content)
                                templateId = null
                                open = false
                            },
                        )
                    }
                },
            ) {
                if (selected != null) {
                    SelectionContainer {
                        Text(selected.content, style = MaterialTheme.typography.bodyMedium)
                    }
                } else if (library == null) {
                    MuseLoadingState()
                } else if (library.isEmpty()) {
                    Text(stringResource(R.string.assistant_detail_no_options))
                } else {
                    CardGroup {
                        library.forEach { template ->
                            item(
                                key = template.id,
                                onClick = { templateId = template.id },
                                headlineContent = { Text(template.name) },
                                supportingContent = {
                                    if (template.category.isNotBlank()) Text(template.category)
                                },
                                trailingContent = { ChevronRight() },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun Ui106AssistantPromptPreview(draft: AssistantTextDraft, assistant: AssistantEntity) {
    val fields = listOf(
        AssistantTextField.SYSTEM_PROMPT to R.string.assistant_detail_system_prompt_label,
        AssistantTextField.PERSONA to R.string.assistant_detail_persona_definition_label,
        AssistantTextField.THINKING to R.string.assistant_detail_thinking_chain_label,
        AssistantTextField.MESSAGE_TEMPLATE to R.string.assistant_detail_message_template_label,
    )
    CardGroup {
        content {
            SelectionContainer {
                Column(
                    Modifier.fillMaxWidth().padding(MuseSpacing.lg),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.xl),
                ) {
                    val sections = fields.filter { (field, _) -> draft.text(field).isNotBlank() }
                    if (sections.isEmpty()) Text(stringResource(R.string.ui106_assistant_empty_prompt))
                    sections.forEach { (field, label) ->
                        Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                            Text(stringResource(label), style = MaterialTheme.typography.titleSmall)
                            Text(draft.text(field), style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    if (assistant.hasKnowledgeSelection) {
                        val repository: AssistantRepository = koinInject()
                        Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                            Text(
                                stringResource(R.string.assistant_detail_ext_knowledge_base),
                                style = MaterialTheme.typography.titleSmall,
                            )
                            Ui106AssistantKnowledgeScope(assistant, repository)
                        }
                    }
                }
            }
        }
    }
}
