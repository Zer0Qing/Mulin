package io.zer0.muse.data.agentbot

import io.zer0.muse.tools.AcceptedExplicitDelegation
import io.zer0.muse.tools.DelegationContract
import io.zer0.muse.tools.ExplicitDelegationOrigin
import io.zer0.muse.tools.ExplicitDelegationTarget
import io.zer0.muse.tools.TeamRetryClaim
import io.zer0.muse.tools.TeamRetryScope
import io.zer0.muse.tools.TeamRetrySelection
import io.zer0.muse.tools.DelegationContract.DelegationRequest
import io.zer0.muse.tools.DelegationOrigin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TeamRecoveryContractTest {

    private val origin = DelegationOrigin(DelegationOrigin.Surface.AGENT, "session", "bot", "turn", "message", "run")
    private val scope = TeamRetryScope(origin, "revision", "input")
    private val sourceOrigin = ExplicitDelegationOrigin("bot", "session", "turn", "branch", "message", "default")
    private val target = ExplicitDelegationTarget(
        DelegationRequest.TargetType.TEAM,
        "team",
        "Team",
        "revision",
    )
    private val selection = TeamRetrySelection("source-request", "review")
    private val source = AcceptedExplicitDelegation(target, sourceOrigin, "quoted-message", "quoted-text")
    private val retry = source.copy(retrySelection = selection)

    private fun facts(
        sourceAccepted: AcceptedExplicitDelegation? = source,
        retryAccepted: AcceptedExplicitDelegation? = retry,
        retryTaskId: String = "retry-task",
        expectedRetryTaskId: String = "retry-task",
        retryGoal: String = "goal",
        sourceGoal: String? = "goal",
        retryPermissionScope: String = "",
        sourcePermissionScope: String = "",
        retryResourceScope: String = "",
        sourceResourceScope: String = "",
        retryMessageId: String = "message",
        sourceMessageId: String? = "message",
        storedScope: TeamRetryScope? = scope,
        expectedScope: TeamRetryScope? = scope,
        sourceJournalRunId: String? = "workflow-1",
        claim: TeamRetryClaim? = TeamRetryClaim("review", "explicit:run-1"),
        attemptId: String = "explicit:run-1",
        selectionValid: Boolean = true,
    ) = TeamRecoveryFacts(
        retryTaskId = retryTaskId,
        expectedRetryTaskId = expectedRetryTaskId,
        retryAccepted = retryAccepted,
        sourceAccepted = sourceAccepted,
        retryGoal = retryGoal,
        sourceGoal = sourceGoal,
        retryPermissionScope = retryPermissionScope,
        sourcePermissionScope = sourcePermissionScope,
        retryResourceScope = retryResourceScope,
        sourceResourceScope = sourceResourceScope,
        retryMessageId = retryMessageId,
        sourceMessageId = sourceMessageId,
        storedScope = storedScope,
        expectedScope = expectedScope,
        sourceJournalRunId = sourceJournalRunId,
        claim = claim,
        attemptId = attemptId,
        selectionValid = selectionValid,
    )

    @Test
    fun grantRequiresSameRequestApprovalScopeSelectionAndJournal() {
        val grant = checkNotNull(TeamRecoveryPolicy.grant(facts()))
        assertEquals("source-request", grant.sourceRequestId)
        assertEquals("workflow-1", grant.journalRunId)
        assertEquals(selection, grant.selection)
        assertEquals(scope, grant.scope)
    }

    @Test
    fun grantRefusesNewOrChangedTasksAndScopes() {
        assertNull(TeamRecoveryPolicy.grant(facts(retryAccepted = source)))
        assertNull(TeamRecoveryPolicy.grant(facts(retryTaskId = "other-retry")))
        assertNull(TeamRecoveryPolicy.grant(facts(retryGoal = "other goal")))
        assertNull(TeamRecoveryPolicy.grant(facts(retryPermissionScope = "elevated")))
        assertNull(TeamRecoveryPolicy.grant(facts(retryResourceScope = "all")))
        assertNull(TeamRecoveryPolicy.grant(facts(retryMessageId = "other-message")))
        assertNull(
            TeamRecoveryPolicy.grant(
                facts(sourceAccepted = source.copy(quotedText = "different material")),
            ),
        )
        assertNull(
            TeamRecoveryPolicy.grant(
                facts(storedScope = scope.copy(materialVersion = "old", authorizationScope = "0:0")),
            ),
        )
        assertNull(TeamRecoveryPolicy.grant(facts(selectionValid = false)))
        assertNull(TeamRecoveryPolicy.grant(facts(sourceJournalRunId = "../escape")))
        assertNull(TeamRecoveryPolicy.grant(facts(claim = TeamRetryClaim("review", "explicit:other"))))
        assertNull(
            TeamRecoveryPolicy.grant(
                facts(retryAccepted = retry.copy(retrySelection = selection.copy(takeoverToAssistantId = " "))),
            ),
        )
        assertNull(TeamRecoveryPolicy.grant(facts(sourceAccepted = null)))
        assertNull(TeamRecoveryPolicy.grant(facts(storedScope = null)))
    }
}
