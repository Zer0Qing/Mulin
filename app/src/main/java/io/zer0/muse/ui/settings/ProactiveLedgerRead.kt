package io.zer0.muse.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import io.zer0.common.Logger
import io.zer0.common.Result
import io.zer0.common.resultOf
import io.zer0.muse.data.proactive.PendingThoughtEntity
import io.zer0.muse.data.proactive.ProactiveRelationEntity
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal data class ProactiveLedgerSnapshot(
    val relation: ProactiveRelationEntity? = null,
    val thoughts: List<PendingThoughtEntity> = emptyList(),
    val history: List<PendingThoughtEntity> = emptyList(),
    val deliveries: List<LedgerDeliveryRecord> = emptyList(),
    val notificationBlocker: String? = null,
)

internal class ProactiveLedgerRead(
    val snapshot: ProactiveLedgerSnapshot,
    val loading: Boolean,
    val failed: Boolean,
    val reload: () -> Unit,
)

private enum class LedgerReadPhase { Loading, Failed, Ready }

@Composable
internal fun rememberProactiveLedgerRead(
    selectedAssistantId: String,
    showLedger: Boolean,
    proactiveEnabled: Boolean,
    read: suspend (assistantId: String, includeDeliveries: Boolean) -> ProactiveLedgerSnapshot,
): ProactiveLedgerRead {
    // 助手切换时丢弃旧快照。读取失败仍可查阅同一助手的上一份记录。
    var snapshot by remember(selectedAssistantId) { mutableStateOf(ProactiveLedgerSnapshot()) }
    var attempt by remember(selectedAssistantId) { mutableIntStateOf(0) }
    var phase by remember(selectedAssistantId, showLedger, proactiveEnabled, attempt) {
        mutableStateOf(LedgerReadPhase.Loading)
    }
    LaunchedEffect(selectedAssistantId, showLedger, proactiveEnabled, attempt) {
        val assistantId = selectedAssistantId.ifBlank { "default" }
        val result = resultOf { read(assistantId, showLedger) }
        currentCoroutineContext().ensureActive()
        when (result) {
            is Result.Success -> {
                snapshot = if (showLedger) result.data else result.data.copy(deliveries = snapshot.deliveries)
                phase = LedgerReadPhase.Ready
            }
            is Result.Error -> {
                Logger.w("AgentSettings", "Could not load the proactive ledger", result.throwable)
                phase = LedgerReadPhase.Failed
            }
        }
    }
    return ProactiveLedgerRead(
        snapshot = snapshot,
        loading = phase == LedgerReadPhase.Loading,
        failed = phase == LedgerReadPhase.Failed,
        reload = { attempt++ },
    )
}
