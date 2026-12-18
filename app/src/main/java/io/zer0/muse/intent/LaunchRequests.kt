package io.zer0.muse.intent

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.zer0.common.ProcessWriteGate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async

internal class LaunchRequests : ViewModel() {
    private val pending = mutableStateListOf<LaunchRequest>()
    val head get() = pending.firstOrNull()

    // An unsolicited dialog can cover a shared draft or take focus from an incoming voice result.
    // Keep the notice unacknowledged until the user opens the app normally.
    var deferStartupPrompts by mutableStateOf(false)
        private set

    fun onExternalLaunch() {
        deferStartupPrompts = true
    }

    fun enqueue(parse: suspend () -> ShareIntentHandler.ShareResult) {
        pending.add(LaunchRequest(viewModelScope, parse))
    }

    fun consume(request: LaunchRequest) {
        if (head === request) pending.removeAt(0)
    }
}

internal data class DraftDelivery(val recipient: String?, val failures: Int, val unavailableAssistant: String? = null)

internal class LaunchRequest(
    private val scope: CoroutineScope,
    parse: suspend () -> ShareIntentHandler.ShareResult,
) {
    val proactiveGeneration = synchronized(ProcessWriteGate) {
        if (ProcessWriteGate.restoring) null else ProcessWriteGate.generation
    }
    val parsed = scope.async { parse() }
    private var draft: Deferred<DraftDelivery>? = null

    // 配置变化后新宿主只等待同一次导入，导航仍由当前宿主执行。
    suspend fun deliver(create: suspend () -> DraftDelivery): DraftDelivery {
        val work = draft ?: scope.async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { create() }.also { draft = it }
        return work.await()
    }
}
