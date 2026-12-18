package io.zer0.muse.ui.agentbot

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.AgentWatcherEntity
import io.zer0.muse.data.agentbot.AgentWatcherStatus
import io.zer0.muse.data.agentbot.GitHubPullRequestWatcher
import io.zer0.muse.ui.theme.MuseTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WatcherCardDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val watcher = AgentWatcherEntity(watcherId = "watcher", title = "Follow-up")

    @Test
    fun pausedFollowUpOffersResumeAndEndButNoManualCheck() {
        val actions = mutableListOf<WatcherCardAction>()
        compose.setContent {
            MuseTheme {
                WatcherCard(watcher.copy(status = AgentWatcherStatus.PAUSED), true, 1000L, null) { actions += it }
            }
        }
        node(R.string.agent_follow_up_watcher_check_now).assertDoesNotExist()
        node(R.string.agent_follow_up_watcher_resume).assertIsEnabled()
        val endLabel = context.getString(R.string.agent_follow_up_watcher_end)
        node(R.string.agent_follow_up_watcher_end).performClick()
        node(R.string.agent_follow_up_watcher_end_confirm_title).assertIsDisplayed()
        compose.runOnIdle { assertEquals(emptyList<WatcherCardAction>(), actions) }
        compose.onNode(hasText(endLabel) and hasAnyAncestor(isDialog())).performClick()
        compose.runOnIdle { assertEquals(listOf(WatcherCardAction.END), actions) }
    }

    @Test
    fun aPausedScheduleHoldsQueuedRemindersAndPendingCloudStopHasItsOwnAction() {
        var current by mutableStateOf(
            watcher.copy(
                scriptKind = GitHubPullRequestWatcher.KIND,
                lastError = AgentWatcherStatus.WATCHER_NOTIFY_PENDING_PREFIX + "1000|fingerprint|message",
            ),
        )
        val actions = mutableListOf<WatcherCardAction>()
        compose.setContent {
            MuseTheme {
                WatcherCard(current, false, 1000L, null) { actions += it }
            }
        }
        node(R.string.agent_watcher_retry_reminder).assertIsNotEnabled()
        node(R.string.agent_follow_up_watcher_notify_paused).assertIsDisplayed()
        compose.runOnIdle {
            current = watcher.copy(
                status = AgentWatcherStatus.ENDED,
                computeTarget = "cloud",
                remoteWatcherId = "cloud/remote",
                lastError = AgentWatcherStatus.ERROR_REMOTE_REVOCATION_PENDING,
            )
        }
        node(R.string.agent_watcher_waiting_cloud_stop).assertIsDisplayed()
        node(R.string.agent_watcher_retry_remote_stop).performClick()
        compose.runOnIdle { assertEquals(listOf(WatcherCardAction.RETRY_STOP), actions) }
    }

    private fun node(id: Int) = compose.onNodeWithText(context.getString(id))
}
