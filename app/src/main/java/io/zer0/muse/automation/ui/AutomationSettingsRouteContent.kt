package io.zer0.muse.automation.ui

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.automation.AutomationInitializationState
import io.zer0.muse.automation.AutomationInitializer
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.tools.ToolRegistry
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.actionItem
import io.zer0.muse.ui.settings.SettingsSubPageScaffold
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun AutomationSettingsRouteContent(
    registry: ToolRegistry,
    settings: SettingsRepository,
    onBack: () -> Unit,
    onOpenScheduledTasks: () -> Unit,
    onOpenPermissionWizard: () -> Unit,
) {
    AutomationReadyContent(registry, onBack) { current ->
        AutomationSettingsPage(
            manager = current.manager,
            settings = settings,
            onBack = onBack,
            onOpenScheduledTasks = onOpenScheduledTasks,
            onOpenPermissionWizard = onOpenPermissionWizard,
        )
    }
}

@Composable
internal fun AutomationReadyContent(
    registry: ToolRegistry,
    onBack: () -> Unit,
    content: @Composable (AutomationInitializationState.Ready) -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val state by AutomationInitializer.state.collectAsStateWithLifecycle()
    suspend fun connect() {
        try {
            withContext(Dispatchers.IO) { AutomationInitializer.initialize(context, registry) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Logger.w("AutomationSettings", "Unable to initialize device automation", error)
        } catch (error: LinkageError) {
            Logger.w("AutomationSettings", "Unable to load device automation", error)
        }
    }
    LaunchedEffect(Unit) {
        if (state == AutomationInitializationState.NotStarted) connect()
    }
    when (val current = state) {
        is AutomationInitializationState.Ready -> content(current)
        AutomationInitializationState.NotStarted, AutomationInitializationState.Connecting, AutomationInitializationState.Failed ->
            AutomationInitializationFeedback(current, onBack) { scope.launch { connect() } }
    }
}

@Composable
internal fun AutomationInitializationFeedback(state: AutomationInitializationState, onBack: () -> Unit, onRetry: () -> Unit) {
    val failed = state == AutomationInitializationState.Failed
    SettingsSubPageScaffold(title = stringResource(R.string.automation_settings_title), onBack = onBack) {
        item(key = "automation-initialization") {
            CardGroup(
                title = {
                    Text(
                        stringResource(if (failed) R.string.automation_setup_failed else R.string.automation_setup_connecting),
                        Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                },
            ) {
                if (failed) actionItem(key = "automation-retry", title = stringResource(R.string.common_retry), onClick = onRetry)
            }
        }
    }
}
