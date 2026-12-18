package io.zer0.muse.ui.media

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.ui.chat.PromptTemplateDraftDialog
import io.zer0.muse.ui.common.form.MuseSelectionSheet
import io.zer0.muse.ui.common.form.MuseTextAction
import io.zer0.muse.ui.common.state.MuseLoadingState
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.navigationItem
import org.koin.compose.koinInject

@Composable
internal fun StudioPromptTemplates(prompt: String, enabled: Boolean, onPromptChanged: (String) -> Unit) {
    var showingLibrary by rememberSaveable { mutableStateOf(false) }
    var templateId by rememberSaveable { mutableStateOf<String?>(null) }
    val title = stringResource(R.string.prompt_template_manager_title)
    MuseTextAction(text = title, enabled = enabled, onClick = { showingLibrary = true })
    if (!showingLibrary && templateId == null) return

    val settings: SettingsRepository = koinInject()
    val templates by settings.promptTemplatesFlow.collectAsStateWithLifecycle(initialValue = null)
    val selected = templates?.firstOrNull { it.id == templateId }
    LaunchedEffect(templates, templateId) {
        if (templates != null && templateId != null && selected == null) templateId = null
    }
    if (showingLibrary) {
        MuseSelectionSheet(title = title, onDismissRequest = { showingLibrary = false }) {
            when (val library = templates) {
                null -> MuseLoadingState()
                else -> if (library.isEmpty()) {
                    Text(stringResource(R.string.assistant_detail_no_options))
                } else {
                    CardGroup {
                        library.forEach { template ->
                            navigationItem(key = template.id, title = template.name, onClick = {
                                showingLibrary = false
                                templateId = template.id
                            })
                        }
                    }
                }
            }
        }
    }
    selected?.let { template ->
        PromptTemplateDraftDialog(
            template = template,
            currentInput = prompt,
            onApply = { content, replaceInput ->
                if (enabled && (replaceInput == null || replaceInput == prompt)) {
                    onPromptChanged(
                        if (replaceInput != null || prompt.isBlank()) content else listOf(prompt, content).joinToString("\n\n"),
                    )
                    templateId = null
                }
            },
            onDismiss = { templateId = null },
        )
    }
}
