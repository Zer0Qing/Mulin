package io.zer0.muse.ui.onboarding

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.ai.ChatService
import io.zer0.ai.ProviderConfigStore
import io.zer0.ai.core.ChatRequestMode
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.Model
import io.zer0.ai.core.UIMessage
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.localmodel.LocalTextBackend
import io.zer0.muse.localmodel.LocalTextInference
import io.zer0.muse.localmodel.LocalTextInferenceEvent
import io.zer0.muse.localmodel.LocalTextModelStatus
import io.zer0.muse.localmodel.LocalTextModelStore
import io.zer0.muse.localmodel.LocalTextPromptTooLong
import io.zer0.muse.privacy.PiiGuard
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.single
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

private const val UI106_ONBOARD_TRIAL_TIMEOUT_MS = 45_000L
private const val UI106_ONBOARD_TRIAL_MAX_TOKENS = 512

internal enum class Ui106OnboardTrialMode { ONLINE, LOCAL }

@Composable
internal fun Ui106OnboardTrial(
    mode: Ui106OnboardTrialMode,
    purpose: Ui106OnboardPurpose?,
    selectedModel: Model?,
    settings: SettingsRepository,
    active: Boolean,
    saving: Boolean,
    saveError: Int?,
    onBack: () -> Unit,
    onComplete: () -> Unit,
) {
    val localStatus by LocalTextModelStore.status.collectAsStateWithLifecycle()
    val modelName = when (mode) {
        Ui106OnboardTrialMode.ONLINE -> selectedModel?.name
        Ui106OnboardTrialMode.LOCAL -> LocalTextModelStore.DISPLAY_NAME.takeIf { localStatus is LocalTextModelStatus.Ready }
    }
    val initialPrompt = when (mode) {
        Ui106OnboardTrialMode.ONLINE -> stringResource(purpose?.prompt ?: Ui106OnboardPurpose.ASK.prompt)
        Ui106OnboardTrialMode.LOCAL -> stringResource(
            when (purpose) {
                Ui106OnboardPurpose.LEARN -> R.string.ui106_onboard_local_prompt_learn
                Ui106OnboardPurpose.WRITE -> R.string.ui106_onboard_local_prompt_write
                Ui106OnboardPurpose.ASK, null -> R.string.ui106_onboard_local_prompt_ask
            },
        )
    }
    val context = LocalContext.current.applicationContext
    val focusManager = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val replyFocus = remember { BringIntoViewRequester() }
    var prompt by rememberSaveable(initialPrompt) { mutableStateOf(initialPrompt) }
    var requestJob by remember { mutableStateOf<Job?>(null) }
    var reply by remember { mutableStateOf("") }
    var sentPrompt by remember { mutableStateOf("") }
    var failure by remember { mutableStateOf<Int?>(null) }
    var stopped by remember { mutableStateOf(false) }
    val working = requestJob != null

    LaunchedEffect(active) {
        if (!active) requestJob?.cancel()
    }
    LaunchedEffect(reply) {
        if (reply.isNotBlank()) {
            withFrameNanos { }
            replyFocus.bringIntoView()
        }
    }

    fun send() {
        val text = prompt.trim()
        if (requestJob != null || !active || saving || modelName == null || text.isEmpty()) return
        focusManager.clearFocus()
        sentPrompt = text
        failure = null
        stopped = false
        reply = ""
        val launched = scope.launch(start = CoroutineStart.LAZY) {
            try {
                resultOf {
                    when (mode) {
                        Ui106OnboardTrialMode.ONLINE -> {
                            val model = checkNotNull(selectedModel)
                            ui106OnboardOnlineReply(settings, model, text)
                        }
                        Ui106OnboardTrialMode.LOCAL -> LocalTextModelStore.withInstalledModel(context) { files ->
                            LocalTextInference.generate(files, text, LocalTextBackend.CPU)
                                .filterIsInstance<LocalTextInferenceEvent.Finished>().single().text
                        }
                    }
                }.onSuccess { response ->
                    if (response.isBlank()) failure = R.string.local_text_no_reply else reply = response
                }.onError { _, cause ->
                    Logger.w("Onboarding", "Could not generate a trial reply (${cause?.javaClass?.simpleName})")
                    failure = if (cause is LocalTextPromptTooLong) {
                        R.string.local_text_prompt_long
                    } else {
                        R.string.ui106_onboard_try_failed
                    }
                }
            } finally {
                requestJob = null
            }
        }
        requestJob = launched
        launched.start()
    }

    OnboardingPaperPage(
        page = 4,
        enabled = active && !saving,
        error = saveError,
        onBack = onBack,
        primaryLabel = if (reply.isBlank()) R.string.onboarding_button_open_home else R.string.ui106_onboard_finish,
        onPrimary = {
            requestJob?.cancel()
            onComplete()
        },
        primaryLoading = saving,
    ) {
        PaperTitle(R.string.ui106_onboard_try_title)
        if (modelName == null) {
            PaperDescription(R.string.ui106_onboard_try_unavailable)
        } else {
            Ui106OnboardModelName(modelName)
            PaperDescription(
                if (mode == Ui106OnboardTrialMode.ONLINE) R.string.ui106_onboard_online_privacy
                else R.string.ui106_onboard_local_english,
            )
            MuseTextField(
                value = prompt,
                onValueChange = { prompt = it.take(LocalTextInference.MAX_PROMPT_CHARS) },
                modifier = Modifier.fillMaxWidth().padding(top = MuseSpacing.lg),
                enabled = active && !saving && !working,
                label = { Text(stringResource(R.string.local_text_prompt)) },
                minLines = 2,
                maxLines = 5,
            )
            MuseCapsuleButton(
                text = stringResource(if (working) R.string.local_text_stop else R.string.action_send),
                onClick = {
                    val pending = requestJob
                    if (pending == null) send() else {
                        pending.cancel()
                        stopped = true
                    }
                },
                modifier = Modifier.align(Alignment.End).padding(top = MuseSpacing.xs),
                enabled = active && !saving && (working || prompt.isNotBlank()),
                variant = IosCapsuleButtonVariant.Secondary,
                fillWidth = false,
                trailingIcon = if (working) MuseIcons.stop else MuseIcons.send,
                labelMaxLines = 3,
            )
        }
        if (working || stopped) {
            Text(
                text = stringResource(if (working) R.string.local_text_generating else R.string.local_text_stopped),
                modifier = Modifier.padding(top = MuseSpacing.sm).semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        failure?.let { OnboardingError(it, Modifier.padding(top = MuseSpacing.sm)) }
        if (reply.isNotBlank()) {
            PaperSection(R.string.ui106_onboard_reply)
            Surface(
                modifier = Modifier.fillMaxWidth().bringIntoViewRequester(replyFocus),
                color = MaterialTheme.colorScheme.surface,
                shape = MuseShapes.medium,
            ) {
                Column(
                    modifier = Modifier.padding(MuseSpacing.lg),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                ) {
                    Text(
                        text = sentPrompt,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    SelectionContainer {
                        Text(
                            text = reply,
                            style = MaterialTheme.typography.bodyLarge,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun Ui106OnboardModelName(name: String) {
    Text(
        text = name,
        modifier = Modifier.padding(top = MuseSpacing.sm),
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.onSurface,
    )
}

private suspend fun ui106OnboardOnlineReply(settings: SettingsRepository, model: Model, prompt: String): String {
    val mask = PiiGuard.HistoryMask().takeIf { settings.piiGuardEnabledCache }
    val messages = listOf(UIMessage(role = MessageRole.USER, content = prompt))
    val submittedMessages = mask?.protect(messages) ?: messages

    // The trial uses the chat route without including saved guidance or conversations.
    val service = ChatService(object : ProviderConfigStore by settings {
        override suspend fun getOutputGuidance(): String = ""
    })
    val completion = withTimeoutOrNull(UI106_ONBOARD_TRIAL_TIMEOUT_MS) {
        service.completeText(
            messages = submittedMessages,
            model = model,
            mode = ChatRequestMode.CHAT,
            maxTokens = UI106_ONBOARD_TRIAL_MAX_TOKENS,
            requireCurrentBinding = true,
            singleAttempt = true,
        )
    } ?: error("The trial reply timed out")
    check(completion.toolCalls.isNullOrEmpty() && completion.finishReason != "content_filter") {
        "The model returned no usable trial reply"
    }
    val reply = completion.text.trim()
    return mask?.restore(reply) ?: reply
}
