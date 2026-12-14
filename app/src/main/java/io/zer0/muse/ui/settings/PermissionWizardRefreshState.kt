package io.zer0.muse.ui.settings

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal sealed interface PermissionWizardCheck<out T> {
    data object Checking : PermissionWizardCheck<Nothing>
    data object Unavailable : PermissionWizardCheck<Nothing>
    data class Confirmed<T>(val value: T) : PermissionWizardCheck<T>
}

internal data class PermissionWizardRefreshState<P, T>(
    val primary: PermissionWizardCheck<P> = PermissionWizardCheck.Checking,
    val termux: PermissionWizardCheck<T> = PermissionWizardCheck.Checking,
)

/** All requests and publication run in the caller's UI scope. */
internal class PermissionWizardRefresh<P, T>(
    private val scope: CoroutineScope,
    private val onFailure: (stage: String, error: Exception) -> Unit,
) {
    private val mutableState = MutableStateFlow(PermissionWizardRefreshState<P, T>())
    val state = mutableState.asStateFlow()
    private var active: Job? = null

    fun request(checkPrimary: suspend () -> P, checkTermux: suspend () -> T) {
        cancel()
        mutableState.value = PermissionWizardRefreshState()
        active = scope.launch {
            val primary = check("primary", checkPrimary)
            mutableState.value = PermissionWizardRefreshState(primary = primary)
            val termux = check("termux", checkTermux)
            mutableState.value = PermissionWizardRefreshState(primary = primary, termux = termux)
        }
    }

    fun cancel() {
        active?.cancel()
        active = null
    }

    private suspend fun <V> check(stage: String, operation: suspend () -> V): PermissionWizardCheck<V> {
        val outcome = try {
            PermissionWizardCheck.Confirmed(operation())
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            currentCoroutineContext().ensureActive()
            onFailure(stage, error)
            PermissionWizardCheck.Unavailable
        }
        // A canceled probe can still deliver a value if its underlying call does not suspend.
        currentCoroutineContext().ensureActive()
        return outcome
    }
}
