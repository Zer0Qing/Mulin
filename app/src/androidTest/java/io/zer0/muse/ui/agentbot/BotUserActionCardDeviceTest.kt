package io.zer0.muse.ui.agentbot

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.BotActionAnswer
import io.zer0.muse.data.agentbot.BotActionField
import io.zer0.muse.data.agentbot.BotActionKind
import io.zer0.muse.data.agentbot.BotActionRequest
import io.zer0.muse.data.agentbot.BotActionSpec
import io.zer0.muse.ui.theme.MuseTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BotUserActionCardDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun formValidatesBeforeSendingAndKeepsItsDraftWhenCollapsed() {
        val request = request(BotActionKind.FORM).copy(fields = listOf(BotActionSpec(BotActionField.CITY, true)))
        val answers = mutableListOf<Pair<String, BotActionAnswer>>()
        compose.setContent {
            MuseTheme { BotUserActionCard(request, { id, answer -> answers.add(id to answer) }) }
        }

        compose.onNodeWithTag("bot_action_continue").performClick()
        compose.onNodeWithTag("bot_action_submit").performScrollTo().performClick()
        compose.onNodeWithText(context.getString(R.string.bot_action_error_required)).assertExists()
        compose.runOnIdle { assertEquals(emptyList<Pair<String, BotActionAnswer>>(), answers) }

        val city = input("bot_action_field_city")
        val cityName = "Sample City"
        city.performScrollTo().performTextReplacement(cityName)
        compose.onNodeWithContentDescription(context.getString(R.string.bot_action_collapse)).performClick()
        compose.onNodeWithTag("bot_action_sheet").assertDoesNotExist()
        compose.runOnIdle { assertEquals(emptyList<Pair<String, BotActionAnswer>>(), answers) }

        compose.onNodeWithTag("bot_action_continue").performClick()
        compose.onNodeWithTag("bot_action_submit").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(listOf(request.id to BotActionAnswer(true, mapOf(BotActionField.CITY to cityName))), answers)
        }
    }

    @Test
    fun demoRevealsOnlyAReadOnlySampleAndSendsStatusAlone() {
        val request = request(BotActionKind.DEMO)
        val answers = mutableListOf<BotActionAnswer>()
        compose.setContent {
            MuseTheme { BotUserActionCard(request, { _, answer -> answers.add(answer) }) }
        }

        compose.onNodeWithTag("bot_action_continue").performClick()
        input("bot_action_field_nickname").performScrollTo().performTextReplacement("Sample User")
        val password = compose.onNodeWithTag("bot_action_demo_password")
        val hidden = password.fetchSemanticsNode().config[SemanticsProperties.ContentDescription]
        compose.onNodeWithTag("bot_action_reveal").performScrollTo().performClick()
        password.assert(!hasSetTextAction())
        assertNotEquals(hidden, password.fetchSemanticsNode().config[SemanticsProperties.ContentDescription])
        compose.onNodeWithTag("bot_action_reveal").performClick()
        assertEquals(hidden, password.fetchSemanticsNode().config[SemanticsProperties.ContentDescription])
        compose.onNodeWithTag("bot_action_submit").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf(BotActionAnswer(completed = true)), answers) }
    }

    @Test
    fun switchingSessionsClosesThePanelAndWebsiteCancellationNeedsNoBrowser() {
        val form = request(BotActionKind.FORM).copy(fields = listOf(BotActionSpec(BotActionField.CITY, true)))
        val website = request(BotActionKind.WEBSITE).copy(
            id = "site",
            sessionId = "different-session",
            website = "https://example.invalid/sign-in",
            host = "example.invalid",
        )
        var active by mutableStateOf(form)
        val answers = mutableListOf<Pair<String, BotActionAnswer>>()
        compose.setContent {
            MuseTheme { BotUserActionCard(active, { id, answer -> answers.add(id to answer) }) }
        }

        compose.onNodeWithTag("bot_action_continue").performClick()
        compose.onNodeWithTag("bot_action_sheet").assertExists()
        compose.runOnIdle { active = website }
        compose.onNodeWithTag("bot_action_sheet").assertDoesNotExist()

        compose.onNodeWithTag("bot_action_continue").performClick()
        compose.onNodeWithTag("bot_action_open_site").assertExists()
        compose.onNodeWithTag("bot_action_submit").assertIsNotEnabled()
        compose.onNodeWithTag("bot_action_cancel").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf(website.id to BotActionAnswer(completed = false)), answers) }
    }

    private fun request(kind: BotActionKind) = BotActionRequest("action", "bot", "session", "question", kind)

    private fun input(tag: String) = compose.onNode(
        hasSetTextAction() and (hasTestTag(tag) or hasAnyAncestor(hasTestTag(tag))),
        useUnmergedTree = true,
    )
}
