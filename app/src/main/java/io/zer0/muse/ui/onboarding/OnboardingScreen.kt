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
import io.zer0.muse.ui.settings.ProviderEditorSelectionState
import io.zer0.ai.core.ProviderConfig
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.ui.settings.PresetProviderPickerDialog
import io.zer0.muse.ui.settings.ProviderEditPage
import io.zer0.muse.ui.settings.instantiateProviderPreset
import io.zer0.muse.ui.settings.createCustomProviderDraft
import io.zer0.muse.data.HomeLayoutMode
import io.zer0.muse.data.OnboardingProgress
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.NonCancellable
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
    val providers by settings.providersFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    var page by remember { mutableStateOf(initial.page) }
    var homeLayout by remember { mutableStateOf(initial.homeLayout) }
    var showPresets by rememberSaveable { mutableStateOf(false) }
    val providerSelection: ProviderEditorSelectionState = viewModel(key = "onboarding-provider-selection")
    var presetDraft by providerSelection::config
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<Int?>(null) }
    var welcomeTap by remember { mutableStateOf<WelcomeTap?>(null) }

    fun edit(action: () -> Unit) {
        if (busy) return
        error = null
        action()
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

    val destination = presetDraft?.let { OnboardingDestination.ProviderEditor(it) }
        ?: if (showPresets) OnboardingDestination.ProviderPicker else OnboardingDestination.Step(page)
    val stepState = rememberSaveableStateHolder()
    OnboardingTransition(destination, label = "onboarding-step", order = OnboardingDestination::position) { displayed, active ->
        when (displayed) {
            is OnboardingDestination.ProviderEditor -> {
                val selected = displayed.config
                key(selected.id) {
                    ProviderEditPage(
                        config = selected,
                        isNew = true,
                        isFromPreset = selected.specId != null,
                        settings = settings,
                        returnAfterDefaultChoice = true,
                        onDismiss = { presetDraft = null },
                    )
                }
            }
            OnboardingDestination.ProviderPicker -> PresetProviderPickerDialog(
                onDismiss = { showPresets = false },
                onPickPreset = {
                    presetDraft = instantiateProviderPreset(it)
                    showPresets = false
                },
                onPickCustom = {
                    presetDraft = createCustomProviderDraft()
                    showPresets = false
                },
            )
            is OnboardingDestination.Step -> stepState.SaveableStateProvider(displayed.page) {
                BackHandler(enabled = active && displayed.page != OnboardingProgress.WELCOME) { goBack() }
                when (displayed.page) {
                    OnboardingProgress.WELCOME -> StepWelcome(
                        modifier = Modifier.recordWelcomeTap { welcomeTap = it },
                        onContinue = { runAction { openStep(OnboardingProgress.PREFERENCES) } },
                        saveFailed = error != null,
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
                        )
                    }
                    OnboardingProgress.PROVIDER -> {
                        val configured = providers.any { !it.hiddenFromSettings }
                        val advance = { runAction { openStep(OnboardingProgress.LOCAL_DOWNLOADS) } }
                        val addProvider = { edit { showPresets = true } }
                        OnboardingPaperPage(
                            page = 3,
                            enabled = !busy,
                            error = error,
                            onBack = ::goBack,
                            primaryLabel = if (configured) R.string.onboarding_first_run_continue else R.string.settings_provider_add,
                            onPrimary = if (configured) advance else addProvider,
                            secondaryLabel = if (configured) R.string.settings_provider_add else R.string.onboarding_paper_defer,
                            onSecondary = if (configured) addProvider else advance,
                        ) {
                            PaperTitle(R.string.onboarding_model_provider_title)
                            PaperDescription(
                                if (configured) R.string.onboarding_provider_added else R.string.onboarding_provider_description,
                            )
                        }
                    }
                    OnboardingProgress.LOCAL_DOWNLOADS -> OnboardingPaperPage(
                        page = 4,
                        enabled = !busy,
                        error = error,
                        onBack = ::goBack,
                        primaryLabel = R.string.onboarding_button_open_home,
                        onPrimary = ::finish,
                    ) {
                        OnboardingLocalDownloads()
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
