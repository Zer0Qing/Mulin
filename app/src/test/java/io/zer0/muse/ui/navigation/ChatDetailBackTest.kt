package io.zer0.muse.ui.navigation

import android.app.Application
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class ChatDetailBackTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun imeOpeningAndClosingTakePriorityInBothModes() {
        var predictive by mutableStateOf(false)
        var opening by mutableStateOf(true)
        lateinit var nav: NavHostController
        compose.setContent {
            nav = rememberNavController()
            MuseNavHost(nav, HomeRoute, Modifier.fillMaxSize()) {
                composable<HomeRoute> {}
                composable<GroupChatDetailRoute> { entry ->
                    ChatDetailBack(
                        nav, entry, predictive,
                        ime = WindowInsets(bottom = if (opening) 0 else 300),
                        imeTarget = WindowInsets(bottom = if (opening) 300 else 0),
                    )
                }
            }
        }
        compose.runOnIdle { nav.navigate(GroupChatDetailRoute("fixture")) }
        for (preview in listOf(false, true)) {
            for (enter in listOf(true, false)) {
                compose.runOnIdle {
                    predictive = preview
                    opening = enter
                }
                compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
                compose.runOnIdle { assertTrue(nav.currentDestination?.hasRoute<GroupChatDetailRoute>() == true) }
            }
        }
    }

    @Test fun preferenceOnlyControlsPreviewAndChildStillClosesFirst() {
        var predictive by mutableStateOf(false)
        var child by mutableStateOf(true)
        lateinit var nav: NavHostController
        compose.setContent {
            nav = rememberNavController()
            MuseNavHost(nav, HomeRoute, Modifier.fillMaxSize()) {
                composable<HomeRoute> {}
                composable<SearchRoute> {}
                composable<ChatDetailRoute> { entry ->
                    ChatDetailBack(nav, entry, predictive)
                    BackHandler(enabled = child) { child = false }
                    Box(Modifier.fillMaxSize().testTag("detail"))
                }
            }
        }
        val dispatcher = compose.activity.onBackPressedDispatcher
        compose.runOnIdle {
            nav.navigate(SearchRoute)
            nav.navigate(ChatDetailRoute)
        }
        compose.runOnIdle { dispatcher.onBackPressed() }
        compose.runOnIdle {
            assertFalse(child)
            assertTrue(nav.currentDestination?.hasRoute<ChatDetailRoute>() == true)
        }
        fun position() = compose.onNodeWithTag("detail").fetchSemanticsNode().boundsInRoot.left
        val start = position()
        for (enabled in listOf(false, true)) {
            compose.runOnIdle { predictive = enabled }
            compose.runOnIdle { dispatcher.dispatchOnBackStarted(BackEventCompat(0f, 0f, 0f, BackEventCompat.EDGE_LEFT)) }
            compose.runOnIdle { dispatcher.dispatchOnBackProgressed(BackEventCompat(0f, 0f, 0.6f, BackEventCompat.EDGE_LEFT)) }
            if (enabled) assertTrue(position() > start) else assertEquals(start, position(), 0f)
            compose.runOnIdle { dispatcher.dispatchOnBackCancelled() }
            assertEquals(start, position(), 0f)
            compose.runOnIdle {
                assertTrue(nav.currentDestination?.hasRoute<ChatDetailRoute>() == true)
                dispatcher.onBackPressed()
            }
            compose.runOnIdle {
                assertTrue(nav.currentDestination?.hasRoute<SearchRoute>() == true)
                if (!enabled) nav.navigate(ChatDetailRoute)
            }
        }
    }
}
