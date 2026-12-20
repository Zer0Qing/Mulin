package io.zer0.muse.ui.settings

import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.ui.common.findActivity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import java.io.Closeable

internal enum class BackupAction(val progress: Int) {
    EXPORT(R.string.settings_backup_exporting_data),
    IMPORT(R.string.settings_backup_importing_data),
    SNAPSHOT(R.string.motion_backup_snapshot),
    RESTORE(R.string.settings_backup_restoring),
    CLOUD_BACKUP(R.string.motion_cloud_processing),
    CLOUD_RESTORE(R.string.settings_backup_restoring_cloud),
}

internal class BackupRun(val id: Long, val action: BackupAction, val destination: String?) {
    val importPercent = kotlinx.coroutines.flow.MutableStateFlow<Int?>(null)
    var checking by mutableStateOf(destination != null)
        private set
    var receipt by mutableStateOf<String?>(null)
    var terminalLabel by mutableStateOf(R.string.settings_backup_log_failed)
    val phase: Int get() = if (checking) R.string.motion_backup_check else action.progress

    suspend fun beginTransfer() {
        currentCoroutineContext().ensureActive()
        checking = false
    }
}

/** Main-thread single flight across the local and cloud entry points. Only preflight can be stopped. */
internal class BackupOperations(private val scope: CoroutineScope) {
    private val verifiedUploads = mutableStateMapOf<String, Long>()

    fun uploadVersion(destination: String): Long? = verifiedUploads[destination]

    fun uploadVerified(id: Long) {
        val run = active ?: return
        val destination = run.destination ?: return
        if (run.id == id && run.action == BackupAction.CLOUD_BACKUP && !run.checking) {
            verifiedUploads[destination] = id
        }
    }

    private var nextId = 0L
    private var job: Job? = null
    private var held: Closeable? = null
    var active by mutableStateOf<BackupRun?>(null)
        private set
    var lastLocal by mutableStateOf<BackupRun?>(null)
        private set
    var lastCloud by mutableStateOf<BackupRun?>(null)
        private set

    fun start(
        action: BackupAction,
        destination: String? = null,
        prepared: Closeable? = null,
        operation: suspend BackupRun.() -> Unit,
    ): Long? {
        if (active != null) {
            if (prepared !== held) prepared?.close()
            return null
        }
        val run = BackupRun(++nextId, action, destination)
        active = run
        held = prepared
        job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                currentCoroutineContext().ensureActive()
                run.operation()
            } catch (cancelled: CancellationException) {
                run.terminalLabel = if (run.checking) R.string.task_plan_status_cancelled else R.string.motion_backup_unknown
                throw cancelled
            } catch (failure: Exception) {
                Logger.w("BackupOperations", "Backup failed: " + failure.javaClass.simpleName)
                run.terminalLabel = R.string.motion_backup_unknown
            } finally {
                try {
                    prepared?.close()
                } finally {
                    held = null
                    if (destination == null) lastLocal = run else lastCloud = run
                    active = null
                }
            }
        }
        return run.id
    }

    fun cancelCheck(id: Long) {
        val run = active ?: return
        if (run.id == id && run.checking) job?.cancel()
    }
}

internal class BackupOperationHost : ViewModel() {
    val operations = BackupOperations(viewModelScope)
}

@Composable
internal fun backupOperations(): BackupOperations {
    val owner = checkNotNull(LocalContext.current.findActivity() as? ComponentActivity)
    return viewModel<BackupOperationHost>(viewModelStoreOwner = owner).operations
}

@Composable
internal fun BackupRun.resultText(currentDestination: String? = null): String =
    scopedText(receipt ?: stringResource(terminalLabel), currentDestination)

@Composable
internal fun BackupRun.phaseText(currentDestination: String?): String =
    scopedText(stringResource(phase), currentDestination)

@Composable
private fun BackupRun.scopedText(text: String, currentDestination: String?): String {
    return if (destination != null && currentDestination != null && destination != currentDestination) {
        stringResource(R.string.motion_backup_previous, text)
    } else {
        val title = if (destination == null) R.string.settings_backup_local_title else R.string.settings_backup_cloud_title
        stringResource(title) + " · " + text
    }
}
