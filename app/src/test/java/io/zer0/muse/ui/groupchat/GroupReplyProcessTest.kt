package io.zer0.muse.ui.groupchat

import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.ui.common.chat.ReplyOperation
import io.zer0.muse.ui.common.chat.ReplyOperationKind
import io.zer0.muse.ui.common.chat.ReplyOperationStatus
import io.zer0.muse.ui.common.chat.ReplyProcessEntry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class GroupReplyProcessTest {
    @Test
    fun liveAndSavedTraceContainOnlySafeFactsInExecutionOrder() = runBlocking {
        var now = 1_000L
        val tracker = GroupReplyProcessTracker { now }
        val samples = mutableListOf<GroupReplyProcessData>()
        val reasoning = "Review numbers. Compare totals."
        tracker.finishReasoning("Review numbers. ".length, 321)
        now = 2_000
        tracker.execute("one", "workspace_read", { samples += tracker.snapshot(false) }) {
            now = 4_000
            "sample-secret-content"
        }
        now = 5_000
        tracker.execute("two", "terminal_exec", { samples += tracker.snapshot(false) }) {
            now = 10_000
            "Error: sample-private-output"
        }
        tracker.finishReasoning(reasoning.length, 999)
        val saved = tracker.snapshot(completed = true)
        val raw = GroupReplyProcessMetadata.encode(null, saved)
        val decoded = GroupReplyProcessMetadata.decode(raw)

        assertEquals(
            listOf(
                ReplyOperationStatus.RUNNING,
                ReplyOperationStatus.SUCCEEDED,
                ReplyOperationStatus.RUNNING,
                ReplyOperationStatus.FAILED,
            ),
            samples.map { it.operations.last().status },
        )
        assertEquals(listOf(ReplyOperationKind.READ, ReplyOperationKind.COMMAND), saved.operations.map { it.kind })
        assertEquals(8_000L, saved.toolSpanMs)
        assertEquals(9_000L, saved.roundDurationMs)
        assertEquals(saved, decoded.process)
        assertNull(decoded.receipt)
        assertFalse(raw.orEmpty().contains("sample-secret-content") || raw.orEmpty().contains("sample-private-output"))
        val projected = groupReplyProcess(decoded.process, reasoning, true, 999)
        assertEquals(reasoning.split(". ").first() + ".", (projected.entries.first() as? ReplyProcessEntry.Reasoning)?.segment?.text)
        assertEquals(listOf(321L, 678L), projected.entries.filterIsInstance<ReplyProcessEntry.Reasoning>().map { it.segment.durationMs })
        assertEquals(2, groupReplyProcess(decoded.process, null, true, 999).operations.size)
        assertEquals(0, groupReplyProcess(decoded.process, null, false, 999).entries.size)
    }

    @Test
    fun anOldStreamEventCannotReopenACompletedCall() {
        val completed = ReplyOperation("call", ReplyOperationKind.COMMAND, ReplyOperationStatus.SUCCEEDED)
        val stale = completed.copy(status = ReplyOperationStatus.RUNNING)
        val retry = stale.copy(attempts = 2)
        val trace = GroupReplyProcessData(operations = listOf(completed, stale))
        assertEquals(listOf(completed), groupReplyProcess(trace, null, true, null).operations)
        val restarted = trace.copy(operations = listOf(completed, retry, completed))
        val live = GroupLiveProcess("reply", "speaker", 1, 1, restarted)
        assertEquals(listOf(retry), groupReplyProcess(restarted, null, true, null, live = live).operations)
        assertEquals(ReplyOperationStatus.UNKNOWN, groupReplyProcess(restarted, null, true, null).operations.single().status)
    }

    @Test
    fun aCallIsVisibleOnlyInItsPublicSpeakerTurnAndRespectsToolPreference() {
        val trace = GroupReplyProcessData(
            operations = listOf(ReplyOperation("sample-call", ReplyOperationKind.READ, ReplyOperationStatus.RUNNING)),
        )
        val state = GroupChatUiState(
            historyChatId = "group",
            isAgentResponding = true,
            currentSpeakerId = "member-a",
            currentTurnStartedAt = 10,
            streamingReasoning = GroupChatActivityHub.StreamingReasoning(
                text = "",
                process = GroupLiveProcess("reply", "member-a", 11, 1, trace),
            ),
            chatPreferences = ChatPreferences(showReasoning = false, showToolCallDetails = true),
        )
        assertEquals(GroupLiveReplyPhase.OPERATING, state.liveReplyFor("group")?.phase)
        assertNull(state.copy(currentSpeakerId = "member-b").liveReplyFor("group")?.process)
        assertNull(state.copy(currentTurnStartedAt = 12).liveReplyFor("group")?.process)
        assertNull(state.copy(isWhispering = true).liveReplyFor("group")?.process)
        assertEquals(
            GroupLiveReplyPhase.WAITING,
            state.copy(chatPreferences = ChatPreferences(showReasoning = true, showToolCallDetails = false))
                .liveReplyFor("group")?.phase,
        )
    }
}
