package io.zer0.muse.ui.groupchat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import io.zer0.ai.core.DelegationCallReceipt
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.groupchat.GROUP_ROUND_CHECKPOINT_PREFIX
import io.zer0.muse.data.groupchat.GroupChatMessageEntity
import io.zer0.muse.schedule.GROUP_TEAM_OUTCOME_SUFFIX
import io.zer0.muse.schedule.GroupChatScheduler
import io.zer0.muse.schedule.GroupTeamWorkflowJournal
import io.zer0.muse.tools.TeamDelegationHistory
import io.zer0.muse.tools.WorkflowJournal
import io.zer0.muse.tools.memberReceipts
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.taskcard.DelegationReceiptsCard
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

internal fun GroupChatMessageEntity.isTeamOutcome(): Boolean =
    id.startsWith(GROUP_ROUND_CHECKPOINT_PREFIX) && id.endsWith(GROUP_TEAM_OUTCOME_SUFFIX) &&
        replyToId != null && whisperTargetId == null

@Composable
internal fun GroupTeamOutcomeReceipts(
    message: GroupChatMessageEntity,
    modifier: Modifier = Modifier,
    journal: WorkflowJournal = koinInject(),
    scheduler: GroupChatScheduler = koinInject(),
) {
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    var submitted by remember(message.id) { mutableStateOf(false) }
    val runId = message.id.removeSuffix(GROUP_TEAM_OUTCOME_SUFFIX)
    val receipts by produceState(emptyList<DelegationCallReceipt>(), message.id, message.chatId, message.replyToId, journal) {
        value = try {
            val (request, receipt) = GroupTeamWorkflowJournal(journal).read(runId)
            if (request != null && request.chatId == message.chatId && request.inputMessageId == message.replyToId) {
                receipt?.outcome?.takeIf { it.requestId == runId && it.subResults.isNotEmpty() }
                    ?.memberReceipts().orEmpty().map { member ->
                        val node = member.retryNodeId
                        if (node != null && !TeamDelegationHistory(journal).isRetryAvailable(runId)) {
                            member.copy(retryNodeId = null)
                        } else {
                            member
                        }
                    }
            } else {
                emptyList()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Logger.w("GroupTeamOutcomeReceipts", "读取成员回执失败", error)
            emptyList()
        }
    }
    DelegationReceiptsCard(
        receipts,
        modifier,
        onRetryMember = if (submitted) {
            null
        } else {
            { nodeId ->
                submitted = true
                scope.launch {
                    val queued = resultOf { scheduler.submitTeamMemberRetry(message.chatId, message.id, nodeId) }
                        .onError { _, error -> Logger.w("GroupTeamOutcomeReceipts", "Could not queue member retry", error) }
                        .getOrNull() == true
                    if (!queued) {
                        submitted = false
                        MuseToast.show(resources.getString(R.string.delegation_retry_unavailable))
                    }
                }
            }
        },
    )
}
