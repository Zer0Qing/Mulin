package io.zer0.muse.ui.runtime

import android.content.Context
import android.text.format.Formatter
import android.widget.Toast
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.currentBackStackEntryAsState
import io.zer0.muse.R
import io.zer0.muse.runtime.RuntimeInstallStatus
import io.zer0.muse.runtime.RuntimeInstaller
import io.zer0.muse.runtime.RuntimeManager
import io.zer0.muse.runtime.RuntimeStore
import io.zer0.muse.runtime.RuntimeUpdate
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.navigation.HomeRoute
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun RuntimeStartupUpdate(enabled: Boolean, navController: NavHostController, allowPrompt: Boolean) {
    val context = LocalContext.current.applicationContext
    val manager = remember(context) {
        val store = RuntimeStore(context)
        RuntimeManager(context, store, RuntimeInstaller(context, store))
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val lifecycleState by lifecycle.currentStateFlow.collectAsStateWithLifecycle()
    val resumed = lifecycleState == Lifecycle.State.RESUMED
    val currentEntry by navController.currentBackStackEntryAsState()
    val atHome = allowPrompt && currentEntry?.destination?.hasRoute<HomeRoute>() == true
    val busy by RuntimeInstallStatus.serviceActive.collectAsStateWithLifecycle()
    val prefs = remember(context) { context.getSharedPreferences("muse_runtime_updates", Context.MODE_PRIVATE) }
    var checked by remember { mutableStateOf(false) }
    var offer by remember { mutableStateOf<RuntimeUpdate?>(null) }

    LaunchedEffect(enabled, resumed) {
        if (enabled && resumed) manager.resumeInterruptedUpdate()
    }
    LaunchedEffect(enabled, atHome, resumed, busy) {
        if (!enabled || !atHome || busy) {
            offer = null
            return@LaunchedEffect
        }
        if (!resumed || busy || checked) return@LaunchedEffect
        delay(HOME_SETTLING_MILLIS)
        val update = manager.checkForUpdate()
        if (update == null) checked = !RuntimeInstallStatus.serviceActive.value
        if (update != null && !RuntimeInstallStatus.serviceActive.value && lifecycle.currentState == Lifecycle.State.RESUMED) {
            val key = "${update.manifest.abi}/${update.manifest.revision}"
            val firstOffer = withContext(Dispatchers.IO) {
                !prefs.getBoolean(key, false)
            }
            if (!firstOffer) checked = true
            if (firstOffer && !RuntimeInstallStatus.serviceActive.value && lifecycle.currentState == Lifecycle.State.RESUMED) {
                offer = update
            }
        }
    }
    if (enabled && atHome && resumed && !busy) {
        offer?.let { update ->
            RuntimeUpdateDialog(manager, update, onClose = { offer = null }, onShown = {
                if (!checked && lifecycle.currentState == Lifecycle.State.RESUMED &&
                    navController.currentDestination?.hasRoute<HomeRoute>() == true && !RuntimeInstallStatus.serviceActive.value
                ) {
                    checked = true
                    prefs.edit().putBoolean(update.manifest.abi + "/" + update.manifest.revision, true).apply()
                }
            })
        }
    }
}

@Composable
internal fun RuntimeUpdateDialog(manager: RuntimeManager, update: RuntimeUpdate, onClose: () -> Unit, onShown: () -> Unit = {}) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val failed = stringResource(R.string.runtime_update_start_failed)
    MuseDialog(
        onDismissRequest = onClose,
        title = stringResource(R.string.runtime_update_title),
        content = {
            Text(
                modifier = Modifier.onGloballyPositioned { if (it.isAttached && it.size.height > 0) onShown() },
                text = update.manifest.revision + " · " + stringResource(
                    if (update.manifest.upstream["python"].isNullOrBlank()) {
                        R.string.runtime_package_node
                    } else {
                        R.string.runtime_package_python
                    },
                ) + "\n" + stringResource(
                    R.string.runtime_version_download_size,
                    Formatter.formatFileSize(context, update.manifest.archive.sizeBytes),
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        confirmText = stringResource(R.string.runtime_update_confirm),
        onConfirm = {
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                onClose()
                if (!manager.confirmUpdate(update)) Toast.makeText(context.applicationContext, failed, Toast.LENGTH_SHORT).show()
            }
        },
        dismissText = stringResource(R.string.runtime_update_later),
        onDismiss = onClose,
    )
}

private const val HOME_SETTLING_MILLIS = 1_500L
