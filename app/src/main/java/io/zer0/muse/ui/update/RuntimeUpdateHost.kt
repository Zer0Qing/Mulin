package io.zer0.muse.ui.update

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.currentBackStackEntryAsState
import io.zer0.muse.R
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.navigation.HomeRoute
import io.zer0.muse.update.CheckedUpdates
import io.zer0.muse.update.RuntimeCheck
import io.zer0.muse.update.UpdateCheckResult
import io.zer0.muse.update.UpdateChecker
import io.zer0.muse.update.UpdateNotifier
import io.zer0.muse.update.runtimeUpdateManager
import kotlinx.coroutines.delay
import org.koin.compose.koinInject

// Both home layouts, the web fallback and the install permission guide can open over the host.
private var appDialogs by mutableIntStateOf(0)

@Composable
internal fun TrackAppUpdateDialog() {
    DisposableEffect(Unit) {
        appDialogs++
        onDispose { appDialogs-- }
    }
}

@Composable
internal fun RuntimeUpdateHost(enabled: Boolean, navController: NavHostController, allowPrompt: Boolean) {
    val context = LocalContext.current.applicationContext
    val manager = remember(context) { context.runtimeUpdateManager() }
    val notifier: UpdateNotifier = koinInject()
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val resumed = lifecycle == Lifecycle.State.RESUMED
    // Resuming a previously confirmed operation is independent of checking for new releases.
    LaunchedEffect(enabled, resumed) {
        if (enabled && resumed) manager.resumeInterruptedUpdate()
    }

    val offer by notifier.checks.automaticOffer.collectAsStateWithLifecycle()
    val update = offer ?: return
    val automatic by notifier.automaticUpdatesEnabled.collectAsStateWithLifecycle(initialValue = null)
    val entry by navController.currentBackStackEntryAsState()
    val home = entry?.destination?.hasRoute<HomeRoute>() == true
    val canShow = enabled && allowPrompt && home && resumed && automatic == true && appDialogs == 0
    var settled by remember(update, canShow) { mutableStateOf(false) }
    LaunchedEffect(update, canShow, automatic) {
        if (automatic == false) notifier.checks.dismissAutomatic(update)
        if (canShow) {
            delay(1_500L)
            settled = true
        }
    }
    RuntimeUpdatePrompt(
        manager = manager,
        update = update,
        visible = settled && canShow,
        automatic = true,
        onClose = { notifier.checks.dismissAutomatic(update) },
    )
}

@Composable
internal fun rememberManualUpdateCheck(
    appDialogVisible: Boolean,
    onRelease: (UpdateChecker.ReleaseInfo) -> Unit,
    onCurrent: () -> Unit,
): suspend () -> Unit {
    val notifier: UpdateNotifier = koinInject()
    val context = LocalContext.current
    val resources = LocalResources.current
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val visible = lifecycle == Lifecycle.State.RESUMED && !appDialogVisible && appDialogs == 0
    var pending by remember { mutableStateOf<CheckedUpdates?>(null) }
    val result = pending
    if (result != null) {
        val app = result.app
        val runtime = result.runtime
        val update = when (runtime) {
            is RuntimeCheck.Available -> runtime.update
            is RuntimeCheck.InProgress -> runtime.update
            RuntimeCheck.Busy, RuntimeCheck.Failed, RuntimeCheck.NoOffer -> null
        }
        LaunchedEffect(result, visible) {
            if (!visible) return@LaunchedEffect
            if (app is UpdateCheckResult.NewVersion) {
                onRelease(app.release)
                pending = result.copy(app = UpdateCheckResult.Skipped)
                return@LaunchedEffect
            }
            if (update != null) return@LaunchedEffect
            pending = null
            when {
                app is UpdateCheckResult.Failed -> MuseToast.show(
                    resources.getString(R.string.settings_about_update_check_failed, app.message),
                )
                runtime == RuntimeCheck.Failed -> MuseToast.show(resources.getString(R.string.runtime_update_check_error))
                runtime == RuntimeCheck.Busy -> MuseToast.show(resources.getString(R.string.runtime_update_busy))
                app == UpdateCheckResult.UpToDate -> onCurrent()
            }
        }
        if (update != null && app !is UpdateCheckResult.NewVersion) {
            RuntimeUpdatePrompt(
                manager = remember(context.applicationContext) { context.runtimeUpdateManager() },
                update = update,
                runningRequest = (runtime as? RuntimeCheck.InProgress)?.requestId,
                visible = visible,
                automatic = false,
                appCheckFailed = app is UpdateCheckResult.Failed,
                onClose = { pending = null },
            )
        }
    }
    return { pending = notifier.checkForSettings(context) }
}
