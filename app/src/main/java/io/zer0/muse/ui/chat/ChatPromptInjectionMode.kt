package io.zer0.muse.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.promptinjection.DEFAULT_PROMPT_INJECTION_MODE
import io.zer0.muse.data.promptinjection.PromptInjectionRepository
import io.zer0.muse.data.promptinjection.presetPromptInjectionModes
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.ui.common.form.MuseSelectionSheet
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

class PromptInjectionModeAction(currentLabel: String, onOpen: () -> Unit) {
    val currentLabel = currentLabel
    val onOpen = onOpen
}

@Composable
internal fun rememberPromptInjectionModeAction(
    sessionId: String,
    assistant: AssistantEntity?,
    enabled: Boolean,
    sessions: SessionRepository = koinInject(),
    rules: PromptInjectionRepository = koinInject(),
    assistants: AssistantRepository = koinInject(),
): PromptInjectionModeAction? = key(sessionId, assistant?.id) {
    promptInjectionModeAction(sessionId, assistant, enabled, sessions, rules, assistants)
}

@Composable
private fun promptInjectionModeAction(
    sessionId: String,
    assistant: AssistantEntity?,
    enabled: Boolean,
    sessions: SessionRepository,
    rules: PromptInjectionRepository,
    assistants: AssistantRepository,
): PromptInjectionModeAction? {
    val idsJson = assistant?.modeInjectionIdsJson
    val ids = remember(idsJson, assistants) { assistant?.let(assistants::parseModeInjectionIds).orEmpty() }
    val rulesFlow = remember(ids, rules) {
        rules.observeEnabledForAssistant(ids).catch { cause ->
            Logger.w("PromptMode", "Could not load applicable prompt rules", cause)
            emit(emptyList())
        }
    }
    val modeFlow = remember(sessionId, sessions) {
        sessions.observePromptInjectionMode(sessionId).catch { cause ->
            Logger.w("PromptMode", "Could not read the conversation mode", cause)
            emit(null)
        }
    }
    val entries by rulesFlow.collectAsStateWithLifecycle(initialValue = null)
    val currentMode by modeFlow.collectAsStateWithLifecycle(initialValue = null)
    val ruleList = entries ?: return null
    val selected = currentMode ?: return null
    val rulesByMode = remember(ruleList) { ruleList.groupBy { it.mode } }
    val modes = remember(rulesByMode) {
        listOf(DEFAULT_PROMPT_INJECTION_MODE) +
            presetPromptInjectionModes.keys.filter { it != DEFAULT_PROMPT_INJECTION_MODE && it in rulesByMode } +
            rulesByMode.keys.filter { it !in presetPromptInjectionModes }
    }
    if (modes.size == 1 && selected == DEFAULT_PROMPT_INJECTION_MODE) return null

    val scope = rememberCoroutineScope()
    var open by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var generation by remember { mutableStateOf(0L) }
    LaunchedEffect(enabled) { if (!enabled && !saving) open = false }
    val selectedLabel = promptInjectionModeLabel(selected, rulesByMode[selected]?.firstNotNullOfOrNull { it.displayName.ifBlank { null } })
    val save: (String) -> Unit = { mode ->
        if (!saving && enabled) {
            saving = true
            failed = false
            scope.launch {
                try {
                    val changed = resultOf { sessions.setPromptInjectionMode(sessionId, mode, generation) }
                        .onError { _, cause -> Logger.w("PromptMode", "Could not save the conversation mode", cause) }
                        .getOrNull() == true
                    if (changed) open = false else failed = true
                } finally {
                    saving = false
                }
            }
        }
    }

    if (open && enabled) {
        MuseSelectionSheet(
            title = stringResource(R.string.chat_prompt_mode_title),
            subtitle = stringResource(R.string.chat_prompt_mode_scope),
            onDismissRequest = { if (!saving) open = false },
        ) {
            if (selected !in modes) {
                Text(
                    stringResource(R.string.chat_prompt_mode_unavailable, selectedLabel),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (failed) {
                Text(
                    stringResource(R.string.chat_prompt_mode_save_failed),
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            if (saving) MuseSpinner()
            Column(
                modifier = Modifier.heightIn(max = MusePaddings.dialogContentMaxHeight)
                    .verticalScroll(rememberScrollState()),
            ) {
                modes.forEach { mode ->
                    val customLabel = rulesByMode[mode]?.firstNotNullOfOrNull { it.displayName.ifBlank { null } }
                    val label = promptInjectionModeLabel(mode, customLabel)
                    Row(
                        modifier = Modifier.fillMaxWidth().heightIn(min = MuseIconSizes.touchTarget)
                            .selectable(selected = selected == mode, enabled = !saving, role = Role.RadioButton) { save(mode) }
                            .padding(horizontal = MuseSpacing.sm, vertical = MuseSpacing.xs),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                    ) {
                        Text(
                            label,
                            style = MaterialTheme.typography.bodyLarge,
                            modifier = Modifier.weight(1f),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (mode == selected) {
                            Icon(MuseIcons.check, contentDescription = null, Modifier.size(MuseIconSizes.iconMedium))
                        }
                    }
                }
            }
        }
    }
    if (!enabled) return null
    return PromptInjectionModeAction(selectedLabel) {
        generation = ProcessWriteGate.generation
        failed = false
        open = true
    }
}

@Composable
private fun promptInjectionModeLabel(mode: String, customLabel: String?): String =
    customLabel ?: presetPromptInjectionModes[mode]?.let { stringResource(it) } ?: mode
