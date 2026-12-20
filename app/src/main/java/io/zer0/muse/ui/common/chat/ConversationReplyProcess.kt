package io.zer0.muse.ui.common.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import io.zer0.muse.ui.theme.MuseSpacing

@Composable
internal fun ConversationReplyProcess(
    process: ReplyProcess,
    combineThinkingAndOperations: Boolean,
    expanded: Boolean,
    onToggle: () -> Unit,
    translucentBackground: Boolean,
    modifier: Modifier = Modifier,
    selfDescribingOperations: Set<String> = emptySet(),
    operationDetails: @Composable (ReplyOperation, ReplyOperationDisclosure) -> Boolean = { _, _ -> false },
    nativeDetails: @Composable () -> Unit = {},
    expansion: ReplyProcessExpansion? = null,
    onExpansionChange: ((ReplyProcessExpansion) -> Unit)? = null,
    stateKey: String? = null,
    defaultExpandedOperationIds: Set<String> = emptySet(),
) {
    if (process.entries.isEmpty()) return
    val internalExpansion = rememberReplyProcessExpansionState(if (expansion == null) stateKey else null)
    val currentExpansion = expansion ?: internalExpansion.expansion
    val updateExpansion: (ReplyProcessExpansion) -> Unit = onExpansionChange ?: internalExpansion::update
    if (combineThinkingAndOperations) {
        ReplyProcessPanel(
            process = process,
            expanded = expanded,
            onToggle = onToggle,
            translucentBackground = translucentBackground,
            modifier = modifier,
            selfDescribingOperations = selfDescribingOperations,
            operationDetails = operationDetails,
            nativeDetails = nativeDetails,
            expansion = currentExpansion,
            onExpansionChange = updateExpansion,
            stateKey = stateKey,
            defaultExpandedOperationIds = defaultExpandedOperationIds,
        )
        return
    }

    // Split after visibility and receipt resolution so both layouts use the same evidence.
    val reasoning = remember(process.entries) {
        ReplyProcess(entries = process.entries.filterIsInstance<ReplyProcessEntry.Reasoning>())
    }
    val operations = remember(process) {
        process.copy(entries = process.entries.filterIsInstance<ReplyProcessEntry.Operation>())
    }
    var operationsExpanded by rememberSaveable(stateKey) { mutableStateOf(false) }
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
        ReplyProcessPanel(
            process = reasoning,
            expanded = expanded,
            onToggle = onToggle,
            translucentBackground = translucentBackground,
            expansion = currentExpansion,
            onExpansionChange = updateExpansion,
            stateKey = stateKey,
        )
        ReplyProcessPanel(
            process = operations,
            expanded = operationsExpanded,
            onToggle = { operationsExpanded = !operationsExpanded },
            translucentBackground = translucentBackground,
            selfDescribingOperations = selfDescribingOperations,
            operationDetails = operationDetails,
            nativeDetails = nativeDetails,
            expansion = currentExpansion,
            onExpansionChange = updateExpansion,
            stateKey = stateKey,
            defaultExpandedOperationIds = defaultExpandedOperationIds,
        )
    }
}
