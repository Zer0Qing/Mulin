package io.zer0.muse.ui.navigation

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class Ui107CrossPageNavigationTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun groupSearchKeepsGroupMessageAndQueryThenReturnsToTheResults() {
        val expected = GroupChatDetailRoute("group-7", "message-12", "实验? A/B # 50% + &")
        compose.setContent {
            val nav = rememberNavController()
            NavHost(nav, startDestination = SearchRoute) {
                composable<SearchRoute> {
                    Text("Results", Modifier.clickable { nav.navigateSingleTop(expected) })
                }
                composable<GroupChatDetailRoute> { entry ->
                    assertEquals(expected, entry.toRoute<GroupChatDetailRoute>())
                    Text("Back to results", Modifier.clickable { nav.popBackStackSafe() })
                }
            }
        }

        compose.onNodeWithText("Results").performClick()
        compose.onNodeWithText("Back to results").performClick()
        compose.onNodeWithText("Results").assertExists()
    }

    @Test fun priorRoutesDecodeWithoutScopedTargetArguments() {
        assertEquals(
            GroupChatDetailRoute("group-7"),
            Json.decodeFromString(GroupChatDetailRoute.serializer(), """{"chatId":"group-7"}"""),
        )
        assertEquals(
            KnowledgeDocumentRoute("document-3", query = "电路"),
            Json.decodeFromString(
                KnowledgeDocumentRoute.serializer(),
                """{"documentId":"document-3","query":"电路"}""",
            ),
        )
        assertEquals(
            ChannelConversationsRoute("channel-5"),
            Json.decodeFromString(ChannelConversationsRoute.serializer(), """{"channelId":"channel-5"}"""),
        )
    }
}
