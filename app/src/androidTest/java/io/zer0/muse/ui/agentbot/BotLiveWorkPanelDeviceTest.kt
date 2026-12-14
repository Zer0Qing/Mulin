package io.zer0.muse.ui.agentbot

import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.BotLiveBinding
import io.zer0.muse.data.agentbot.BotLivePhase
import io.zer0.muse.data.agentbot.BotLiveState
import io.zer0.muse.data.agentbot.BotLiveWorkFence
import io.zer0.muse.data.agentbot.BotLiveWorkGate
import io.zer0.muse.data.agentbot.BotLiveWorkHandoff
import io.zer0.muse.ui.theme.MuseTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BotLiveWorkPanelDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun mailPreviewHandsOffExactlyOnceAndLeavesDeliveryUnconfirmed() {
        val calls = mutableListOf<Intent>()
        showMailPanel { intent ->
            calls += intent
            BotLiveWorkHandoff.OPENED_UNCONFIRMED
        }
        enterMail()
        compose.runOnIdle { assertEquals(0, calls.size) }
        compose.onNodeWithTag("bot_live_work_open_editor").performScrollTo().performClick()
        compose.onNodeWithText(compose.activity.getString(R.string.bot_live_work_mail_unknown)).assertExists()
        compose.onNodeWithTag("bot_live_work_open_editor").assertIsNotEnabled()
        compose.runOnIdle {
            val intent = calls.single()
            assertEquals(Intent.ACTION_SENDTO, intent.action)
            assertEquals("editor@example.org", intent.getStringArrayExtra(Intent.EXTRA_EMAIL)?.single())
            assertEquals("Draft subject", intent.getStringExtra(Intent.EXTRA_SUBJECT))
            assertNull(intent.getStringExtra(Intent.EXTRA_STREAM))
        }
    }

    @Test
    fun revokeAfterPreviewPreventsAnyHandoff() {
        var authorized = true
        var calls = 0
        showMailPanel(authorized = { authorized }) {
            calls++
            BotLiveWorkHandoff.OPENED_UNCONFIRMED
        }
        enterMail()
        compose.runOnIdle { authorized = false }
        compose.onNodeWithTag("bot_live_work_open_editor").performScrollTo().performClick()
        compose.onNodeWithText(compose.activity.getString(R.string.bot_live_work_locked)).assertExists()
        compose.runOnIdle { assertEquals(0, calls) }
    }

    @Test
    fun missingEditorKeepsPreviewAndReportsFailure() {
        showMailPanel { BotLiveWorkHandoff.NO_EDITOR }
        enterMail()
        compose.onNodeWithTag("bot_live_work_open_editor").performScrollTo().performClick()
        compose.onNodeWithText(compose.activity.getString(R.string.bot_live_work_no_editor)).assertExists()
        compose.onNodeWithText(compose.activity.getString(R.string.bot_live_work_draft_preview)).assertExists()
    }

    private fun enterMail() {
        field("bot_live_work_recipient").performTextInput("editor@example.org")
        field("bot_live_work_draft_title").performTextInput("Draft subject")
        field("bot_live_work_body").performTextInput("A local test draft.")
        compose.onNodeWithTag("bot_live_work_prepare_draft").performScrollTo().performClick()
    }

    private fun field(tag: String) = compose.onNode(
        (hasTestTag(tag) or hasAnyAncestor(hasTestTag(tag))) and hasSetTextAction(),
        useUnmergedTree = true,
    ).performScrollTo()

    private fun showMailPanel(authorized: () -> Boolean = { true }, forward: (Intent) -> BotLiveWorkHandoff) {
        val binding = BotLiveBinding("task", "bot", "session", "request", "run", 1, "space", ProcessWriteGate.generation)
        val state = BotLiveState(
            binding = binding,
            requestRevision = 1L,
            processId = "process",
            phase = BotLivePhase.RUNNING,
            stateVersion = 1L,
            controlSequence = 0L,
            appliedSequence = 0L,
            lastInputSequence = 1L,
            confirmedSteps = 0,
            lastConfirmedStepId = null,
            unresolvedActions = 0,
            revoked = false,
            eventSequence = 1L,
            lastProgressSequence = 0L,
            reviewStateVersion = null,
            updatedAt = 1L,
        )
        val fence = BotLiveWorkFence(state)
        val gate = BotLiveWorkGate(fence, authorized, { true }, { state })
        compose.setContent {
            MuseTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    BotLiveWorkDraftPanel(BotLiveWorkDraftKind.MAIL, fence, gate, enabled = true) { _, intent ->
                        forward(intent)
                    }
                }
            }
        }
    }
}
