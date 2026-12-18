package io.zer0.muse.ui.chat

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.muse.R
import io.zer0.muse.ui.theme.MuseTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "en-rUS-w320dp-h480dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MessageBubbleSharedMenuComposeTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun favoriteAndHandoffAreReachableFromTheSameMessageMenu() {
        val message = UIMessage(role = MessageRole.USER, content = "A message from the fixture")
        val favorite = mutableStateOf(false)
        var favoriteCalls = 0
        var handoffCalls = 0
        compose.setContent {
            MuseTheme {
                MessageBubble(
                    msg = message.copy(favorite = favorite.value),
                    isStreaming = false,
                    isLastAssistant = false,
                    isTranslating = false,
                    onEdit = null,
                    onQuote = {},
                    onRegenerate = null,
                    onTranslate = {},
                    onToggleFavorite = {
                        favoriteCalls++
                        favorite.value = !favorite.value
                    },
                    onHandOffToAssistant = { handoffCalls++ },
                    showAvatar = false,
                )
            }
        }
        val menuLabel = compose.activity.getString(R.string.chat_message_menu_actions)
        fun openMenu() {
            val source = compose.onNode(
                SemanticsMatcher("message exposes $menuLabel") { node ->
                    node.config.getOrNull(SemanticsActions.CustomActions)?.any { it.label == menuLabel } == true
                },
                useUnmergedTree = true,
            ).assertIsDisplayed().fetchSemanticsNode()
            compose.runOnIdle {
                assertTrue(source.config[SemanticsActions.CustomActions].single { it.label == menuLabel }.action())
            }
            compose.onNodeWithTag("muse-sheet-scrim").assertExists()
        }
        fun menuAction(id: Int) = compose.onNode(
            hasText(compose.activity.getString(id)) and hasClickAction() and hasAnyAncestor(isDialog()),
        ).performScrollTo().assertIsDisplayed()

        openMenu()
        menuAction(R.string.chat_favorite_add)
        menuAction(R.string.hana_handoff_plan_action)
        menuAction(R.string.chat_favorite_add).performTouchInput { click() }
        compose.onNodeWithTag("muse-sheet-scrim").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(1, favoriteCalls)
            assertEquals(0, handoffCalls)
        }

        openMenu()
        menuAction(R.string.chat_favorite_remove).performTouchInput { click() }
        compose.runOnIdle {
            assertEquals(2, favoriteCalls)
            assertEquals(false, favorite.value)
        }

        openMenu()
        menuAction(R.string.hana_handoff_plan_action).performTouchInput { click() }
        compose.runOnIdle {
            assertEquals(2, favoriteCalls)
            assertEquals(1, handoffCalls)
        }
    }
}
