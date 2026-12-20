package io.zer0.muse.update

import android.content.Context
import io.zer0.common.Logger
import io.zer0.muse.runtime.RuntimeId
import io.zer0.muse.runtime.RuntimeInstallKind
import io.zer0.muse.runtime.RuntimeInstallStatus
import io.zer0.muse.runtime.RuntimeInstaller
import io.zer0.muse.runtime.RuntimeManager
import io.zer0.muse.runtime.RuntimeStore
import io.zer0.muse.runtime.RuntimeUpdate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal sealed interface RuntimeCheck {
    data class Available(val update: RuntimeUpdate) : RuntimeCheck
    data class InProgress(val update: RuntimeUpdate, val requestId: String) : RuntimeCheck
    data object NoOffer : RuntimeCheck
    data object Busy : RuntimeCheck
    data object Failed : RuntimeCheck
}

internal data class CheckedUpdates(
    val app: UpdateCheckResult,
    val runtime: RuntimeCheck,
)

internal fun Context.runtimeUpdateManager(): RuntimeManager {
    val app = applicationContext
    val store = RuntimeStore(app)
    return RuntimeManager(app, store, RuntimeInstaller(app, store))
}

internal suspend fun RuntimeManager.checkInstalledRuntime(): RuntimeCheck {
    fun busy() = RuntimeInstallStatus.serviceActive.value || RuntimeInstallStatus.progress.value != null
    if (busy()) return runningUpdate()
    // The manager checks the installed generation and origin before requesting a manifest.
    val update = checkForUpdate()
    return when {
        busy() -> runningUpdate()
        update != null -> RuntimeCheck.Available(update)
        else -> RuntimeCheck.NoOffer
    }
}

// A manual check can reopen progress after "Continue in background". Never turn a repair,
// an import or a first installation into an update offer.
private suspend fun RuntimeManager.runningUpdate(): RuntimeCheck = withContext(Dispatchers.IO) {
    val current = store.currentRevision(RuntimeId.UBUNTU_NODE) ?: return@withContext RuntimeCheck.NoOffer
    val operation = operation()?.takeIf { it.kind == RuntimeInstallKind.UPDATE && it.phase.interruptedUpdate }
        ?: return@withContext RuntimeCheck.Busy
    val installed = operation.updateFrom ?: return@withContext RuntimeCheck.Busy
    val manifest = operation.manifest ?: return@withContext RuntimeCheck.Busy
    val requestId = operation.serviceRequestId ?: return@withContext RuntimeCheck.Busy
    if (current != installed.revision || !RuntimeInstallStatus.serviceActive.value ||
        RuntimeInstallStatus.revision.value != manifest.revision
    ) return@withContext RuntimeCheck.Busy
    RuntimeCheck.InProgress(RuntimeUpdate(installed, manifest), requestId)
}

internal class UpdateChecks {
    private val mutex = Mutex()
    private val pending = MutableStateFlow<RuntimeUpdate?>(null)
    val automaticOffer = pending.asStateFlow()

    fun dismissAutomatic(update: RuntimeUpdate) {
        pending.compareAndSet(update, null)
    }

    // Only callers already waiting for this round share its result. A later manual check always runs.
    private class Round(var result: CheckedUpdates? = null)

    @Volatile
    private var round = Round()

    suspend fun check(
        manual: Boolean,
        due: suspend () -> Boolean,
        app: suspend () -> UpdateCheckResult,
        runtime: suspend () -> RuntimeCheck,
    ): CheckedUpdates {
        val joined = round
        return mutex.withLock {
            joined.result?.let { result ->
                if (manual) pending.value = null
                return@withLock result
            }
            if (!manual && !due()) return@withLock CheckedUpdates(UpdateCheckResult.Skipped, RuntimeCheck.NoOffer)
            val checked = coroutineScope {
                val environment = async { isolated(RuntimeCheck.Failed, runtime) }
                val application = isolated(UpdateCheckResult.Failed("network error"), app)
                CheckedUpdates(application, environment.await())
            }
            currentCoroutineContext().ensureActive()
            pending.value = if (manual) null else (checked.runtime as? RuntimeCheck.Available)?.update
            joined.result = checked
            round = Round()
            checked
        }
    }

    private suspend fun <T> isolated(failure: T, check: suspend () -> T): T = try {
        check()
    } catch (timeout: TimeoutCancellationException) {
        // A local lookup timeout is recoverable. A cancelled caller still owns both requests.
        currentCoroutineContext().ensureActive()
        Logger.w("UpdateChecks", "Update lookup timed out")
        failure
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Logger.w("UpdateChecks", "Update check unavailable: ${error.javaClass.simpleName}")
        failure
    }
}
