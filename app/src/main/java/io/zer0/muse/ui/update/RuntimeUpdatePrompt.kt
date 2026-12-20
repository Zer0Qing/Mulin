package io.zer0.muse.ui.update

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.runtime.RuntimeId
import io.zer0.muse.runtime.RuntimeInstallKind
import io.zer0.muse.runtime.RuntimeInstallPhase
import io.zer0.muse.runtime.RuntimeInstallService
import io.zer0.muse.runtime.RuntimeInstallStatus
import io.zer0.muse.runtime.RuntimeInstaller
import io.zer0.muse.runtime.RuntimeManager
import io.zer0.muse.runtime.RuntimeState
import io.zer0.muse.runtime.RuntimeUpdate
import io.zer0.muse.ui.common.feedback.MuseToast
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal enum class RuntimeUpdatePhase { Offer, Starting, Installing, Failed, Done }

@Composable
internal fun RuntimeUpdatePrompt(
    manager: RuntimeManager,
    update: RuntimeUpdate,
    visible: Boolean,
    automatic: Boolean,
    runningRequest: String? = null,
    appCheckFailed: Boolean = false,
    onClose: () -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val prefs = remember(context) { context.getSharedPreferences("muse_runtime_updates", Context.MODE_PRIVATE) }
    val key = "${update.manifest.abi}/${update.manifest.revision}"
    val active by RuntimeInstallStatus.serviceActive.collectAsStateWithLifecycle()
    val progress by RuntimeInstallStatus.progress.collectAsStateWithLifecycle()
    val busy = active || progress != null
    var phase by remember(update, runningRequest) {
        mutableStateOf(if (runningRequest == null) RuntimeUpdatePhase.Offer else RuntimeUpdatePhase.Installing)
    }
    var requestId by remember(update, runningRequest) { mutableStateOf(runningRequest) }
    var shown by remember(update) { mutableStateOf(false) }
    var eligible by remember(update, visible, busy) { mutableStateOf(false) }

    // The offer may have waited behind the app sheet or in the background. Never show a stale baseline.
    LaunchedEffect(update, visible, busy, phase) {
        if (!visible) return@LaunchedEffect
        when (phase) {
            RuntimeUpdatePhase.Offer, RuntimeUpdatePhase.Failed -> {
                if (busy) {
                    onClose()
                    return@LaunchedEffect
                }
                val valid = withContext(Dispatchers.IO) {
                    (!automatic || shown || !prefs.getBoolean(key, false)) &&
                        manager.store.isCurrentGeneration(
                            RuntimeId.UBUNTU_NODE, update.installed.revision, update.installed.directoryRevision,
                        ) && manager.store.state(RuntimeId.UBUNTU_NODE) is RuntimeState.Ready
                }
                if (valid) eligible = true else onClose()
            }
            RuntimeUpdatePhase.Installing -> {
                if (busy || RuntimeInstallStatus.serviceActive.value) {
                    if (requestId == null || manager.requestFor(update) != requestId) onClose()
                    return@LaunchedEffect
                }
                val result = withContext(Dispatchers.IO) {
                    val installed = manager.store.state(RuntimeId.UBUNTU_NODE) as? RuntimeState.Ready
                    when {
                        installed?.revision == update.manifest.revision -> RuntimeUpdatePhase.Done
                        manager.operation()?.phase == RuntimeInstallPhase.CANCELLED -> null
                        else -> RuntimeUpdatePhase.Failed
                    }
                }
                if (result == null) onClose() else phase = result
            }
            RuntimeUpdatePhase.Starting, RuntimeUpdatePhase.Done -> Unit
        }
    }

    if (!visible) return
    val actionable = phase == RuntimeUpdatePhase.Offer || phase == RuntimeUpdatePhase.Failed
    if (actionable && (!eligible || busy)) return
    RuntimeUpdateSheet(
        update = update,
        phase = phase,
        progress = progress,
        appCheckFailed = appCheckFailed,
        onShown = {
            if (!shown) {
                shown = true
                prefs.edit().putBoolean(key, true).apply()
            }
        },
        onConfirm = {
            if ((phase == RuntimeUpdatePhase.Offer || phase == RuntimeUpdatePhase.Failed) &&
                !RuntimeInstallStatus.serviceActive.value && RuntimeInstallStatus.progress.value == null
            ) {
                phase = RuntimeUpdatePhase.Starting
                scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    if (manager.confirmUpdate(update)) {
                        requestId = manager.requestFor(update)
                        phase = RuntimeUpdatePhase.Installing
                    } else {
                        phase = RuntimeUpdatePhase.Failed
                    }
                }
            }
        },
        onCancel = {
            scope.launch {
                // The service also handles imports and repairs. Never cancel a replacement request.
                val expected = requestId ?: return@launch
                if (manager.requestFor(update) != expected || !RuntimeInstallStatus.serviceActive.value ||
                    RuntimeInstallStatus.progress.value !is RuntimeInstaller.Progress.Downloading
                ) return@launch
                try {
                    RuntimeInstallService.cancel(context)
                    onClose()
                } catch (error: RuntimeException) {
                    Logger.w("RuntimeUpdate", "Cancel unavailable: ${error.javaClass.simpleName}")
                    MuseToast.show(resources.getString(R.string.runtime_update_cancel_error))
                }
            }
        },
        onClose = onClose,
    )
}

private suspend fun RuntimeManager.requestFor(update: RuntimeUpdate): String? = withContext(Dispatchers.IO) {
    operation()?.takeIf {
        it.kind == RuntimeInstallKind.UPDATE && it.updateFrom == update.installed && it.manifest == update.manifest
    }?.serviceRequestId
}
