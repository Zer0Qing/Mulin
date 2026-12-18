package io.zer0.muse.data.agentbot

import io.zer0.muse.tools.BotLiveYield
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BotLiveSchedulerRunControlTest {
    private val permit = BotLivePermit(
        BotLiveBinding("task", "bot", "chat", "message", "run", 1, "space", 4L),
        controlSequence = 0L,
        stateVersion = 2L,
        fenceToken = 5L,
    )

    @Test
    fun aControlChangeDuringToolExecutionDiscardsTheLateResultAndFencesTheNextTool() = runTest {
        var authorized = true
        var dispatched = 0
        val entered = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val control = BotLiveSchedulerRunControl(
            permit,
            authorized = { authorized },
            verifiedAmendments = { emptyList() },
            actions = { actual, _, _, _, _, invoke ->
                assertEquals(permit, actual)
                dispatched++
                invoke()
            },
        )
        val oldCall = async {
            yields {
                control.dispatch("browser_extract", "first", "{}", true) {
                    entered.complete(Unit)
                    finish.await()
                    "Late fixture result"
                }
            }
        }
        entered.await()
        authorized = false
        finish.complete(Unit)

        assertTrue(oldCall.await())
        assertTrue(yields { control.beforeTool("browser_download", "second", "{}") })
        assertTrue(yields { control.dispatch("browser_download", "second", "{}", true) { "unreachable" } })
        assertEquals(1, dispatched)
    }

    @Test
    fun approvalCannotRefreshTheOldPlanPermit() = runTest {
        var approved = false
        val control = BotLiveSchedulerRunControl(
            permit,
            authorized = { !approved },
            verifiedAmendments = { emptyList() },
            actions = { _, _, _, _, _, _ -> error("The stale approval must not reach the router") },
        )
        control.beforeTool("browser_download", "call", "{}")
        approved = true
        assertTrue(yields { control.dispatch("browser_download", "call", "{}", true) { "unreachable" } })
    }

    @Test
    fun aCorrectionReadFromAnExpiredPlanIsDiscardedBeforeItReachesTheModel() = runTest {
        var current = true
        val control = BotLiveSchedulerRunControl(
            permit,
            authorized = { current },
            verifiedAmendments = {
                current = false
                listOf("Changed fixture keyword")
            },
            actions = { _, _, _, _, _, invoke -> invoke() },
        )
        assertTrue(yields { control.beforeModel() })
    }

    @Test
    fun statusOnlyAndEmojiAreNotFinalText() {
        assertFalse(isLiveFinalText(""))
        assertFalse(isLiveFinalText("✅ 👍"))
        assertFalse(isLiveFinalText("1️⃣"))
        assertTrue(isLiveFinalText("已找到文档"))
        assertTrue(isLiveFinalText("The report is available"))
    }

    private suspend fun yields(block: suspend () -> Unit): Boolean = try {
        block()
        false
    } catch (_: BotLiveYield) {
        true
    }
}
