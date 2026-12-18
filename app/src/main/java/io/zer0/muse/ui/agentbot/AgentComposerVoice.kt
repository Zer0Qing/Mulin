package io.zer0.muse.ui.agentbot

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.key
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.zer0.muse.R
import io.zer0.muse.asr.AsrConfig
import io.zer0.muse.ui.chat.ComposerVoiceInput
import io.zer0.muse.ui.chat.rememberComposerVoiceInput

@Composable
internal fun rememberAgentComposerVoice(
    viewModel: AgentBotViewModel,
    sessionId: String,
    botId: String,
    profileOpen: Boolean,
    asrConfig: AsrConfig,
): ComposerVoiceInput {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, viewModel) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) viewModel.disposeAsr()
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            viewModel.disposeAsr()
        }
    }

    return key(sessionId, botId, profileOpen) {
        rememberComposerVoiceInput(
            config = asrConfig,
            currentRecipient = { if (profileOpen) null else viewModel.composerRecipient() },
            submit = viewModel::sendComposerSpeech,
            systemPrompt = stringResource(R.string.agent_hub_voice_recording),
        )
    }
}
