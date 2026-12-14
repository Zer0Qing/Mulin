package io.zer0.muse.ui.assistant

import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.R
import io.zer0.muse.data.MediaConfig
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRoleSpeechVoice
import io.zer0.muse.data.assistant.roleVoiceSettings
import io.zer0.muse.data.assistant.withRoleVoiceSettings
import io.zer0.muse.ui.common.form.MuseSelectionSheet
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.settings.ChevronRight
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.speech.keyForVoiceCloning
import io.zer0.muse.ui.theme.MuseIconSizes
import org.koin.compose.koinInject

@Composable
internal fun AssistantRoleVoiceCard(assistant: AssistantEntity, update: ((AssistantEntity) -> AssistantEntity) -> Unit) {
    val voices = remember(assistant.roleVoiceSettingsJson) { assistant.roleVoiceSettings() }
    var showSpeechPicker by remember(assistant.id) { mutableStateOf(false) }
    val speechTitle = stringResource(R.string.assistant_role_speech_voice)
    val global = stringResource(R.string.voice_reply_follow_global)

    CardGroup {
        item(
            onClick = { showSpeechPicker = true },
            leadingContent = { Icon(MuseIcons.volume, null, Modifier.size(MuseIconSizes.iconMedium)) },
            headlineContent = { Text(speechTitle) },
            supportingContent = { Text(voices.speech?.label() ?: global) },
            trailingContent = { ChevronRight() },
        )
    }

    if (showSpeechPicker) {
        RoleSpeechVoiceSheet(speechTitle, voices.speech, { showSpeechPicker = false }) { voice ->
            update { it.withRoleVoiceSettings(it.roleVoiceSettings().copy(speech = voice)) }
            showSpeechPicker = false
        }
    }
}

@Composable
private fun RoleSpeechVoiceSheet(
    title: String,
    current: AssistantRoleSpeechVoice?,
    dismiss: () -> Unit,
    select: (AssistantRoleSpeechVoice?) -> Unit,
) {
    val settings: SettingsRepository = koinInject()
    val media by settings.mediaConfigFlow.collectAsStateWithLifecycle(initialValue = MediaConfig())
    val providers by settings.providersFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val voice = AssistantRoleSpeechVoice(media.ttsEngine, media.ttsVoice)
        .takeIf { it.valid && media.keyForVoiceCloning(it.engine, providers).isNotBlank() }
    MuseSelectionSheet(title = title, onDismissRequest = dismiss) {
        MuseListItem(
            onClick = { select(null) },
            modifier = Modifier.semantics { selected = current == null },
            headlineContent = { Text(stringResource(R.string.voice_reply_follow_global)) },
            trailingContent = { if (current == null) Icon(MuseIcons.check, null) },
        )
        if (voice == null) {
            Text(stringResource(R.string.assistant_role_speech_voice_setup))
        } else {
            MuseListItem(
                onClick = { select(voice) },
                modifier = Modifier.semantics { selected = current == voice },
                headlineContent = { Text(stringResource(R.string.assistant_role_speech_voice_pin)) },
                supportingContent = { Text(voice.label()) },
                trailingContent = { if (current == voice) Icon(MuseIcons.check, null) },
            )
            Text(stringResource(R.string.assistant_role_speech_voice_hint))
        }
    }
}

private fun AssistantRoleSpeechVoice.label(): String = name.ifBlank {
    val provider = if (engine == "fish") "Fish Audio" else "ElevenLabs"
    "$provider · $voiceId"
}
