package io.zer0.muse.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.ResolvedSpeechEndpoint
import io.zer0.muse.data.SpeechProviderResolver
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.speech.CloudTtsProvider
import io.zer0.muse.ui.speech.VoiceInfo
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.launch

private enum class VoiceListStatus(val message: Int?) {
    IDLE(null),
    LOADING(R.string.settings_media_tts_voice_list_loading),
    MISSING_KEY(R.string.settings_provider_fill_api_key_first),
    MISSING_PROVIDER_KEY(R.string.settings_media_tts_voice_list_provider_key_missing),
    NO_RESULTS(R.string.settings_media_tts_voice_list_no_results),
}

@Composable
internal fun CloudTtsVoiceField(
    engine: String,
    connection: ResolvedSpeechEndpoint,
    voice: String,
    onVoiceChange: (String) -> Unit,
    loadVoices: suspend () -> List<VoiceInfo>,
    onPickVoice: (String) -> Unit,
): Unit = key(engine, connection) {
    val scope = rememberCoroutineScope()
    val pickLabel = stringResource(R.string.settings_media_tts_voice_pick)
    val needsApiKey = CloudTtsProvider.fromEngine(engine)?.voiceListNeedsApiKey == true
    val credentialStatus = when {
        !needsApiKey -> VoiceListStatus.IDLE
        connection.requiresReplacement && connection.fallbackReason == SpeechProviderResolver.REASON_CREDENTIALS_MISSING ->
            VoiceListStatus.MISSING_PROVIDER_KEY
        !connection.requiresReplacement && connection.apiKey.isBlank() -> VoiceListStatus.MISSING_KEY
        else -> VoiceListStatus.IDLE
    }
    var status by remember { mutableStateOf(VoiceListStatus.IDLE) }
    var fetchedVoices by remember { mutableStateOf<List<VoiceInfo>>(emptyList()) }
    var pickerOpen by remember { mutableStateOf(false) }

    fun fetchVoices() {
        if (status == VoiceListStatus.LOADING) return
        if (credentialStatus != VoiceListStatus.IDLE) {
            status = credentialStatus
            return
        }
        status = VoiceListStatus.LOADING
        scope.launch {
            try {
                val voices = resultOf { loadVoices() }
                    .onError { _, cause -> Logger.w("MediaSettings", "Could not get cloud voices", cause) }
                    .getOrNull().orEmpty()
                if (voices.isEmpty()) {
                    status = VoiceListStatus.NO_RESULTS
                } else {
                    fetchedVoices = voices
                }
            } finally {
                if (status == VoiceListStatus.LOADING) status = VoiceListStatus.IDLE
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.md)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
        ) {
            MuseTextField(
                value = voice,
                onValueChange = onVoiceChange,
                label = { Text(stringResource(R.string.settings_media_tts_voice)) },
                placeholder = { Text(stringResource(R.string.settings_media_tts_voice_placeholder)) },
                modifier = Modifier.weight(1f),
                singleLine = true,
            )
            MuseTactileButton(
                icon = MuseIcons.refresh,
                onClick = ::fetchVoices,
                contentDescription = stringResource(
                    if (status == VoiceListStatus.NO_RESULTS) R.string.settings_media_tts_voice_list_retry
                    else R.string.settings_media_tts_voice_list_fetch,
                ),
                enabled = status != VoiceListStatus.LOADING,
                iconSize = MuseIconSizes.iconSmall,
            )
        }
        status.message?.let { message ->
            Text(
                text = stringResource(message),
                style = MaterialTheme.typography.bodySmall,
                color = if (status == VoiceListStatus.LOADING) MaterialTheme.colorScheme.onSurfaceVariant
                else MaterialTheme.colorScheme.error,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        if (fetchedVoices.isNotEmpty()) {
            MuseCapsuleButton(
                text = pickLabel,
                onClick = { pickerOpen = true },
                variant = IosCapsuleButtonVariant.Text,
                fillWidth = false,
                labelMaxLines = 2,
            )
        }
    }

    if (pickerOpen) {
        CloudVoiceSelectionSheet(
            title = pickLabel,
            voices = fetchedVoices,
            onPick = { id ->
                pickerOpen = false
                onPickVoice(id)
            },
            onDismiss = { pickerOpen = false },
        )
    }
}
