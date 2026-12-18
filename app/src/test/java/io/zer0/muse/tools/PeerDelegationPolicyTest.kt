package io.zer0.muse.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PeerDelegationPolicyTest {

    private fun request(
        requestId: String = "req-1",
        origin: DelegationOrigin? = null,
        metadata: DelegationContract.DelegationRequest.RequestMetadata =
            DelegationContract.DelegationRequest.RequestMetadata(),
        callerAssistantId: String? = null,
    ) = DelegationContract.DelegationRequest(
        requestId = requestId,
        task = "task",
        targetType = DelegationContract.DelegationRequest.TargetType.ASSISTANT,
        targetId = "peer",
        callerAssistantId = callerAssistantId,
        origin = origin,
        metadata = metadata,
    )

    private fun origin(
        turnId: String = "turn-1",
        sessionId: String = "session-1",
        surface: DelegationOrigin.Surface = DelegationOrigin.Surface.CHAT,
    ) = DelegationOrigin(
        surface = surface,
        sessionId = sessionId,
        assistantId = "main",
        turnId = turnId,
        anchorMessageId = "anchor-1",
        runId = "run-1",
    )

    @Test
    fun rootId_prefersInheritedRootThenOriginTurnAndSessionThenParentRunThenRequestId() {
        val inherited = request(
            origin = origin(),
            metadata = DelegationContract.DelegationRequest.RequestMetadata(
                rootRequestId = "root-explicit",
                parentRunId = "run-parent",
            ),
        )
        assertEquals("root-explicit", PeerDelegation.rootId(inherited))

        val byOrigin = request(
            origin = origin(turnId = "turn-9", sessionId = "session-7"),
            metadata = DelegationContract.DelegationRequest.RequestMetadata(parentRunId = "run-parent"),
        )
        assertEquals("turn:turn-9+session-7", PeerDelegation.rootId(byOrigin))

        val byRun = request(
            metadata = DelegationContract.DelegationRequest.RequestMetadata(parentRunId = "run-parent"),
        )
        assertEquals("run:run-parent", PeerDelegation.rootId(byRun))

        val byRequest = request(requestId = "req-only")
        assertEquals("request:req-only", PeerDelegation.rootId(byRequest))
    }

    @Test
    fun rootId_ignoresOriginWithBlankTurnOrSession() {
        val blankSession = request(
            origin = origin(sessionId = " "),
            metadata = DelegationContract.DelegationRequest.RequestMetadata(parentRunId = "run-parent"),
        )
        assertEquals("run:run-parent", PeerDelegation.rootId(blankSession))
    }

    @Test
    fun blockedIds_containsAncestorsCallerAndSelfWithoutDuplicates() {
        val req = request(
            callerAssistantId = "caller",
            metadata = DelegationContract.DelegationRequest.RequestMetadata(
                ancestorAssistantIds = listOf("root", "caller"),
            ),
        )
        val blocked = PeerDelegation.blockedIds(req, "self")
        assertEquals(listOf("root", "caller", "self"), blocked)
    }

    @Test
    fun modeOf_defaultsToLegacyDelegateAndParsesExplicitAskNote() {
        assertEquals(DelegationContract.DelegationRequest.ExchangeMode.DELEGATE, PeerDelegation.modeOf(null))
        assertEquals(DelegationContract.DelegationRequest.ExchangeMode.DELEGATE, PeerDelegation.modeOf(" "))
        assertEquals(DelegationContract.DelegationRequest.ExchangeMode.DELEGATE, PeerDelegation.modeOf("delegate"))
        assertEquals(DelegationContract.DelegationRequest.ExchangeMode.DELEGATE, PeerDelegation.modeOf("unknown"))
        assertEquals(DelegationContract.DelegationRequest.ExchangeMode.ASK, PeerDelegation.modeOf("ASK"))
        assertEquals(DelegationContract.DelegationRequest.ExchangeMode.NOTE, PeerDelegation.modeOf(" note "))
    }

    @Test
    fun noteDedupeKey_isStableButScopedToRootRequestPeersAndContent() {
        val base = PeerDelegation.noteDedupeKey("root", "req", "alpha", "beta", "message")
        assertTrue(base.startsWith("peer-note:"))
        assertEquals(base, PeerDelegation.noteDedupeKey("root", "req", "alpha", "beta", "message"))
        assertNotEquals(base, PeerDelegation.noteDedupeKey("root-2", "req", "alpha", "beta", "message"))
        assertNotEquals(base, PeerDelegation.noteDedupeKey("root", "req-2", "alpha", "beta", "message"))
        assertNotEquals(base, PeerDelegation.noteDedupeKey("root", "req", "alpha", "gamma", "message"))
        assertNotEquals(base, PeerDelegation.noteDedupeKey("root", "req", "alpha", "beta", "message 2"))
    }

    @Test
    fun scopeIssue_refusesEverythingThatCannotBeProven() {
        val metadata = DelegationContract.DelegationRequest.RequestMetadata(originSpaceId = "space-a")
        assertEquals(
            PeerScopeIssue.ORIGIN_MISSING,
            PeerDelegation.scopeIssue(request(metadata = metadata), "space-a"),
        )
        assertEquals(
            PeerScopeIssue.SURFACE_NOT_SUPPORTED,
            PeerDelegation.scopeIssue(
                request(
                    origin = origin(surface = DelegationOrigin.Surface.GROUP),
                    metadata = metadata,
                ),
                "space-a",
            ),
        )
        assertEquals(
            PeerScopeIssue.SESSION_MISSING,
            PeerDelegation.scopeIssue(
                request(origin = origin(sessionId = " "), metadata = metadata),
                "space-a",
            ),
        )
        assertEquals(
            PeerScopeIssue.SPACE_MISSING,
            PeerDelegation.scopeIssue(
                request(
                    origin = origin(),
                    metadata = DelegationContract.DelegationRequest.RequestMetadata(),
                ),
                "space-a",
            ),
        )
        assertEquals(
            PeerScopeIssue.SPACE_MISMATCH,
            PeerDelegation.scopeIssue(request(origin = origin(), metadata = metadata), "space-b"),
        )
        assertEquals(
            PeerScopeIssue.SPACE_MISMATCH,
            PeerDelegation.scopeIssue(request(origin = origin(), metadata = metadata), null),
        )
        assertNull(PeerDelegation.scopeIssue(request(origin = origin(), metadata = metadata), "space-a"))
    }

    @Test
    fun mergePrompt_marksFailuresSoTheAskerCannotPretendTheySucceeded() {
        val prompt = PeerDelegation.mergePrompt(
            listOf(
                PeerDelegation.Outcome(label = "Beta", ok = true, detail = "answer B"),
                PeerDelegation.Outcome(label = "Gamma", ok = false, detail = "refused: cycle"),
            ),
        )
        assertTrue(prompt.contains("Beta（成功）"))
        assertTrue(prompt.contains("answer B"))
        assertTrue(prompt.contains("Gamma（失败）"))
        assertTrue(prompt.contains("refused: cycle"))
        assertTrue(prompt.contains("不要编造"))
    }
}
