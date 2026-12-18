package io.zer0.muse.ui.assistant

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.ai.core.ReasoningLevel
import io.zer0.muse.R
import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantTextField
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseDropdown
import io.zer0.muse.ui.common.form.MuseSlider
import io.zer0.muse.ui.common.form.MuseSwitch
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.settings.ChevronRight
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseSpacing
import kotlin.math.roundToInt
import org.koin.compose.koinInject

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun Ui106AssistantModelSection(
    a: AssistantEntity,
    editor: AssistantTextDraft,
    update: ((AssistantEntity) -> AssistantEntity) -> Unit,
    onOpenModelManagement: (() -> Unit)? = null,
) {
    val settings: SettingsRepository = koinInject()
    val providers by settings.providersFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val globalModel = assistantGlobalModelName(settings, providers)
    val chatPrefs by settings.chatPreferencesFlow.collectAsStateWithLifecycle(initialValue = ChatPreferences())
    var showModelPicker by rememberSaveable(a.id) { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.lg)) {
        CardGroup {
            item(
                onClick = { showModelPicker = true },
                leadingContent = { Icon(MuseIcons.sparkle, null, Modifier.size(MuseIconSizes.iconMedium)) },
                headlineContent = { Text(stringResource(R.string.assistant_detail_exclusive_model)) },
                supportingContent = {
                    Text(ui106AssistantModelLabel(a, providers, globalModel), maxLines = 2, overflow = TextOverflow.Ellipsis)
                },
                trailingContent = { ChevronRight() },
            )
        }
        CardGroup(title = { Text(stringResource(R.string.ui106_assistant_reply_settings)) }) {
            item(
                headlineContent = {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = stringResource(
                                R.string.assistant_detail_temperature,
                                a.temperature?.let { "%.2f".format(it) }
                                    ?: stringResource(
                                        R.string.assistant_detail_default_value,
                                        "%.2f".format(chatPrefs.globalTemperature),
                                    ),
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        MuseSlider(
                            accessibilityLabel = stringResource(R.string.settings_agent_temperature),
                            value = a.temperature ?: chatPrefs.globalTemperature,
                            onValueChange = { v -> update { it.copy(temperature = v) } },
                            valueRange = 0f..2f,
                            steps = 39,
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                            MuseCapsuleButton(
                                text = stringResource(R.string.assistant_detail_use_default),
                                onClick = { update { it.copy(temperature = null) } },
                                variant = IosCapsuleButtonVariant.Text,
                                fillWidth = false,
                            )
                            MuseCapsuleButton(
                                text = "0.7",
                                onClick = { update { it.copy(temperature = 0.7f) } },
                                variant = IosCapsuleButtonVariant.Text,
                                fillWidth = false,
                            )
                            MuseCapsuleButton(
                                text = "1.0",
                                onClick = { update { it.copy(temperature = 1.0f) } },
                                variant = IosCapsuleButtonVariant.Text,
                                fillWidth = false,
                            )
                        }
                    }
                },
            )
            item(
                headlineContent = {
                    AssistantDraftTextField(
                        editor,
                        AssistantTextField.TOP_P,
                        label = R.string.assistant_detail_top_p_label,
                        singleLine = true,
                    )
                },
            )
            item(
                headlineContent = {
                    AssistantDraftTextField(
                        editor,
                        AssistantTextField.MAX_TOKENS,
                        label = R.string.assistant_detail_max_tokens_label,
                        singleLine = true,
                    )
                },
            )
            item(
                headlineContent = {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = stringResource(R.string.assistant_detail_context_message_count, a.contextMessageSize),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        MuseSlider(
                            accessibilityLabel = stringResource(R.string.assistant_detail_context_message_count, a.contextMessageSize),
                            value = a.contextMessageSize.toFloat(),
                            onValueChange = { v ->
                                update { it.copy(contextMessageSize = v.roundToInt()) }
                            },
                            valueRange = 1f..50f,
                            steps = 48,
                            valueFormatter = { "${it.toInt()}" },
                        )
                    }
                },
            )
            item(
                headlineContent = {
                    val levelOptions = ReasoningLevel.entries.map { it.name to stringResource(reasoningLevelLabelRes(it)) }
                    MuseDropdown(
                        value = a.reasoningLevel,
                        onValueChange = { selected -> update { it.copy(reasoningLevel = selected) } },
                        label = stringResource(R.string.assistant_detail_reasoning_level),
                        options = levelOptions,
                    )
                },
            )
            item(
                headlineContent = { Text(stringResource(R.string.assistant_detail_stream_output)) },
                trailingContent = {
                    MuseSwitch(
                        contentDescription = stringResource(R.string.assistant_detail_stream_output),
                        checked = a.streamOutput,
                        onCheckedChange = { v -> update { it.copy(streamOutput = v) } },
                    )
                },
            )
        }
    }
    if (showModelPicker) {
        AssistantModelPickerDialog(
            assistant = a,
            providers = providers,
            globalModelName = globalModel,
            update = update,
            onDismiss = { showModelPicker = false },
            onOpenModelManagement = onOpenModelManagement,
        )
    }
}
