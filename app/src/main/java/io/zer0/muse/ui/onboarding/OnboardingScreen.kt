package io.zer0.muse.ui.onboarding

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.zer0.ai.core.ProviderConfig
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.HomeLayoutMode
import io.zer0.muse.data.OnboardingProgress
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.settings.ProviderEditorSelectionState
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject

private sealed interface OnboardingDestination {
    val position: Int

    data class Step(val page: Int) : OnboardingDestination {
        override val position get() = page
    }

    data object ProviderPicker : OnboardingDestination {
        override val position = OnboardingProgress.PROVIDER + 1
    }

    data class Trial(val mode: Ui106OnboardTrialMode) : OnboardingDestination {
        override val position = OnboardingProgress.LOCAL_DOWNLOADS + 1
    }

    data class ProviderEditor(val config: ProviderConfig) : OnboardingDestination {
        override val position = OnboardingProgress.PROVIDER + 2
    }
}

private data class InitialOnboardingSettings(
    val page: Int,
    val homeLayout: HomeLayoutMode,
)

@Composable
fun OnboardingScreen(onComplete: () -> Unit, onRestoreBackup: () -> Unit) {
    LoadOnboarding(onComplete, onRestoreBackup)
}

@Composable
private fun LoadOnboarding(onComplete: () -> Unit, onRestoreBackup: () -> Unit) {
    val settings: SettingsRepository = koinInject()
    var initial by remember { mutableStateOf<InitialOnboardingSettings?>(null) }
    var failed by remember { mutableStateOf(false) }
    var attempt by remember { mutableStateOf(0) }
    LaunchedEffect(settings, attempt) {
        resultOf {
            InitialOnboardingSettings(
                page = settings.readOnboardingPage(),
                homeLayout = settings.homeLayoutModeFlow.first(),
            )
        }.onSuccess { initial = it }.onError { _, _ ->
            Logger.w("Onboarding", "Could not read setup progress")
            failed = true
        }
    }
    val ready = initial
    if (ready != null) {
        OnboardingFlow(ready, settings, onComplete, onRestoreBackup)
    } else {
        Box(
            Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background),
            contentAlignment = Alignment.Center,
        ) {
            if (failed) {
                Column(
                    modifier = Modifier.padding(MuseSpacing.xxl),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                ) {
                    OnboardingError(R.string.onboarding_progress_load_failed)
                    OnboardingPrimaryAction(stringResource(R.string.common_retry)) {
                        failed = false
                        attempt++
                    }
                }
            } else {
                MuseSpinner()
            }
        }
    }
}

@Composable
private fun OnboardingFlow(
    initial: InitialOnboardingSettings,
    settings: SettingsRepository,
    onComplete: () -> Unit,
    onRestoreBackup: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val language by settings.languageFlow.collectAsStateWithLifecycle(initialValue = settings.getLanguageSync())
    val modelSetupFlow = remember(settings) {
        combine(
            settings.providerManagementFlow,
            settings.defaultChatBindingFlow,
            settings.activeProviderIdFlow,
            settings.selectedModelIdFlow,
        ) { (providers, unreadable), binding, activeProviderId, selectedModelId ->
            resolveOnboardingFirstChatModelSetup(
                providers = providers,
                unreadable = unreadable,
                providerId = binding?.providerId ?: activeProviderId,
                modelId = binding?.modelId ?: selectedModelId,
            )
        }
    }
    val modelSetup by modelSetupFlow.collectAsStateWithLifecycle(initialValue = null)
    var page by remember { mutableStateOf(initial.page) }
    var homeLayout by remember { mutableStateOf(initial.homeLayout) }
    var showPresets by rememberSaveable { mutableStateOf(false) }
    val purposeState: Ui106OnboardPurposeState = viewModel(key = "ui106-onboard-purpose")
    var purpose by purposeState::purpose
    var preferLocal by rememberSaveable { mutableStateOf(false) }
    var trialMode by rememberSaveable { mutableStateOf<Ui106OnboardTrialMode?>(null) }
    val providerSelection: ProviderEditorSelectionState = viewModel(key = "onboarding-provider-selection")
    var presetDraft by providerSelection::config
    var beginDefaultSelection by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<Int?>(null) }
    var welcomeTap by remember { mutableStateOf<WelcomeTap?>(null) }

    fun edit(action: () -> Unit) {
        if (busy) return
        error = null
        action()
    }

    fun openProvider(config: ProviderConfig, isNew: Boolean, chooseDefault: Boolean = false) {
        providerSelection.isNew = isNew
        beginDefaultSelection = chooseDefault
        presetDraft = config
        showPresets = false
    }

    fun runAction(action: suspend () -> Unit) {
        if (busy) return
        error = null
        busy = true
        scope.launch {
            try {
                resultOf { action() }.onError { _, _ ->
                    Logger.w("Onboarding", "Could not complete setup action")
                    error = R.string.onboarding_progress_save_failed
                }
            } finally {
                busy = false
            }
        }
    }

    suspend fun openStep(destination: Int) {
        settings.saveOnboardingPage(destination)
        page = destination
    }

    suspend fun saveLayout() {
        if (settings.homeLayoutModeFlow.first() != homeLayout) settings.saveHomeLayoutMode(homeLayout)
    }

    fun goBack() = runAction {
        openStep(OnboardingProgress.pages[OnboardingProgress.pages.indexOf(page) - 1])
    }

    fun finish() = runAction {
        withContext(NonCancellable) {
            if (page == OnboardingProgress.PREFERENCES) saveLayout()
            settings.saveOnboardingShown()
            onComplete()
        }
    }

    val trial = trialMode
    val destination = presetDraft?.let { OnboardingDestination.ProviderEditor(it) }
        ?: when {
            showPresets -> OnboardingDestination.ProviderPicker
            page == OnboardingProgress.LOCAL_DOWNLOADS && trial != null -> OnboardingDestination.Trial(trial)
            else -> OnboardingDestination.Step(page)
        }
    val stepState = rememberSaveableStateHolder()
    OnboardingTransition(destination, label = "onboarding-step", order = OnboardingDestination::position) { displayed, active ->
        when (displayed) {
            is OnboardingDestination.ProviderEditor -> {
                val selected = displayed.config
                key(selected.id) {
                    FirstChatProviderEditor(
                        config = selected,
                        settings = settings,
                        isNew = providerSelection.isNew,
                        chooseDefault = beginDefaultSelection,
                        onBack = { presetDraft = null },
                    )
                }
            }
            OnboardingDestination.ProviderPicker -> FirstChatProviderPicker(
                onDismiss = { showPresets = false },
                onAdd = { openProvider(it, isNew = true) },
            )
            is OnboardingDestination.Trial -> {
                val closeTrial = { edit { trialMode = null } }
                BackHandler(enabled = active) { closeTrial() }
                Ui106OnboardTrial(
                    mode = displayed.mode,
                    purpose = purpose,
                    selectedModel = modelSetup?.selectedModel,
                    settings = settings,
                    active = active,
                    saving = busy,
                    saveError = error,
                    onBack = closeTrial,
                    onComplete = ::finish,
                )
            }
            is OnboardingDestination.Step -> stepState.SaveableStateProvider(displayed.page) {
                BackHandler(enabled = active && displayed.page != OnboardingProgress.WELCOME) { goBack() }
                when (displayed.page) {
                    OnboardingProgress.WELCOME -> StepWelcome(
                        modifier = Modifier.recordWelcomeTap { welcomeTap = it },
                        onContinue = { runAction { openStep(OnboardingProgress.PREFERENCES) } },
                        saveFailed = error != null,
                        saving = busy,
                        active = active,
                    )
                    OnboardingProgress.PREFERENCES -> OnboardingPaperPage(
                        page = 2,
                        enabled = !busy,
                        error = error,
                        onBack = ::goBack,
                        modifier = welcomeTap?.let { Modifier.ignoreWelcomeDoubleTap(it) } ?: Modifier,
                        primaryLabel = R.string.onboarding_first_run_continue,
                        onPrimary = {
                            runAction {
                                saveLayout()
                                openStep(OnboardingProgress.PROVIDER)
                            }
                        },
                        secondaryLabel = R.string.onboarding_skip_setup,
                        onSecondary = ::finish,
                        secondaryHint = R.string.ux89_first_resume_in_settings,
                    ) {
                        PaperPreferences(
                            language = language,
                            onLanguage = { selection ->
                                runAction {
                                    saveLayout()
                                    settings.saveLanguage(selection)
                                }
                            },
                            layout = homeLayout,
                            onLayout = { choice -> edit { homeLayout = choice } },
                            onRestore = {
                                runAction {
                                    saveLayout()
                                    onRestoreBackup()
                                }
                            },
                            enabled = !busy,
                            purpose = purpose,
                            onPurpose = { choice -> edit { purpose = choice } },
                        )
                    }
                    OnboardingProgress.PROVIDER -> Ui106OnboardModelPage(
                        setup = modelSetup,
                        enabled = !busy,
                        error = error,
                        onBack = ::goBack,
                        onAdvance = { local ->
                            runAction {
                                openStep(OnboardingProgress.LOCAL_DOWNLOADS)
                                preferLocal = local
                            }
                        },
                        onOpenProvider = { provider, chooseDefault ->
                            edit { openProvider(provider, isNew = false, chooseDefault = chooseDefault) }
                        },
                        onAdd = { edit { showPresets = true } },
                    )
                    OnboardingProgress.LOCAL_DOWNLOADS -> OnboardingPaperPage(
                        page = 4,
                        enabled = !busy,
                        error = error,
                        onBack = ::goBack,
                        primaryLabel = R.string.onboarding_button_open_home,
                        onPrimary = ::finish,
                    ) {
                        OnboardingLocalDownloads(
                            preferLocal = preferLocal,
                            onlineModel = modelSetup?.selectedModel,
                            enabled = !busy,
                            onTry = { mode -> edit { trialMode = mode } },
                        )
                    }
                }
            }
        }
    }
}

private data class WelcomeTap(val position: Offset, val uptimeMillis: Long)

private fun Modifier.recordWelcomeTap(onTap: (WelcomeTap) -> Unit): Modifier = pointerInput(Unit) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        val up = waitForUpOrCancellation(pass = PointerEventPass.Initial)
        if (up != null) onTap(WelcomeTap(up.position, up.uptimeMillis))
    }
}

private fun Modifier.ignoreWelcomeDoubleTap(welcomeTap: WelcomeTap): Modifier = pointerInput(welcomeTap) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        // The first tap opens preferences immediately. A second tap at the same spot belongs to the welcome gesture.
        val closeInTime = down.uptimeMillis - welcomeTap.uptimeMillis in 0L until viewConfiguration.doubleTapTimeoutMillis
        val closeInSpace = (down.position - welcomeTap.position).getDistance() <= viewConfiguration.touchSlop
        if (closeInTime && closeInSpace) {
            down.consume()
            do {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                event.changes.forEach { it.consume() }
            } while (event.changes.any { it.pressed })
        }
    }
}
