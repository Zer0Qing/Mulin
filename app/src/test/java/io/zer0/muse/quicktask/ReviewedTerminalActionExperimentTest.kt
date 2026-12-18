package io.zer0.muse.quicktask

import io.zer0.muse.quicktask.ReviewedTerminalActionExperiment.ActionScope
import io.zer0.muse.quicktask.ReviewedTerminalActionExperiment.ActionSource
import io.zer0.muse.quicktask.ReviewedTerminalActionExperiment.ReviewDecision
import io.zer0.muse.quicktask.ReviewedTerminalActionExperiment.ReviewRequest
import io.zer0.muse.quicktask.ReviewedTerminalActionExperiment.ReviewedAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** H84 独立实验：只推荐用户确认过的动作，脚本变化失效，个人动作不进共享仓库。 */
class ReviewedTerminalActionExperimentTest {

    private val digest = ReviewedTerminalActionExperiment.scriptDigest("npm run dev")

    private fun action(
        confirmed: Boolean = true,
        scope: ActionScope = ActionScope.PERSONAL,
        repositoryId: String = "repo-a",
        workspaceId: String = "ws-a",
        version: Int = 1,
        scriptDigest: String = digest,
    ) = ReviewedAction(
        id = "act-1",
        command = "npm run dev",
        repositoryId = repositoryId,
        workspaceId = workspaceId,
        commandVersion = version,
        scriptPath = "package.json",
        scriptDigest = scriptDigest,
        source = ActionSource("user", "终端历史"),
        scope = scope,
        userConfirmed = confirmed,
    )

    private fun request(
        repositoryId: String = "repo-a",
        workspaceId: String = "ws-a",
        version: Int = 1,
        scriptDigest: String = digest,
    ) = ReviewRequest(repositoryId, workspaceId, version, "package.json", scriptDigest)

    @Test
    fun onlyUserConfirmedActionsAreRecommended() {
        val unconfirmed = action(confirmed = false)
        val confirmed = action(confirmed = true)
        assertEquals(listOf(confirmed), ReviewedTerminalActionExperiment.recommend(listOf(unconfirmed, confirmed)))
    }

    @Test
    fun changingStartupScriptInvalidatesOldAuthorization() {
        val old = action()
        assertEquals(ReviewDecision.Current, ReviewedTerminalActionExperiment.review(old, request()))

        val editedDigest = ReviewedTerminalActionExperiment.scriptDigest("npm run dev -- --host")
        val decision = ReviewedTerminalActionExperiment.review(old, request(scriptDigest = editedDigest))
        assertTrue(decision is ReviewDecision.NeedsReview)
        assertTrue("SCRIPT_CHANGED" in (decision as ReviewDecision.NeedsReview).reasons)
    }

    @Test
    fun switchingRepositoryWorkspaceOrCommandVersionRequiresReview() {
        val original = action()
        for (changed in listOf(
            request(repositoryId = "repo-b"),
            request(workspaceId = "ws-b"),
            request(version = 2),
        )) {
            assertTrue(ReviewedTerminalActionExperiment.review(original, changed) is ReviewDecision.NeedsReview)
        }
    }

    @Test
    fun personalActionsDoNotGoIntoSharedRepositoryAndExperimentStaysOff() {
        assertNotNull(ReviewedTerminalActionExperiment.storageFor(action(scope = ActionScope.PERSONAL)))
        assertNull(ReviewedTerminalActionExperiment.storageFor(action(scope = ActionScope.SHARED)))
        assertFalse(ReviewedTerminalActionExperiment.ENABLED)
    }
}
