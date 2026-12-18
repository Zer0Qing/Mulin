package io.zer0.muse.ui.navigation

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import io.mockk.mockk
import io.mockk.verify
import io.zer0.muse.ui.chat.ChatViewModel
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class HandoffStackRestoreTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private class Owner : ViewModelStoreOwner {
        override val viewModelStore = ViewModelStore()
    }

    private fun restore(handoff: Boolean, cold: Boolean) {
        val tester = StateRestorationTester(compose)
        val chat = mockk<ChatViewModel>(relaxed = true)
        var owner = Owner()
        lateinit var nav: NavHostController
        tester.setContent {
            CompositionLocalProvider(LocalViewModelStoreOwner provides owner) {
                nav = rememberConversationNavigation(chat)
                NavHost(nav, startDestination = HomeRoute) {
                    composable<HomeRoute> {}
                    composable<AgentMessageHandoffRoute> {}
                    composable<SearchRoute> {}
                    composable<ChatDetailRoute> {}
                }
            }
        }
        compose.runOnIdle {
            if (handoff) nav.navigate(AgentMessageHandoffRoute("B"))
            nav.navigate(SearchRoute)
            nav.navigate(ChatDetailRoute)
        }
        compose.runOnIdle {
            assertTrue(nav.currentDestination?.hasRoute<ChatDetailRoute>() == true)
            if (cold) owner = Owner()
        }
        tester.emulateSavedInstanceStateRestore()
        compose.runOnIdle {
            if (cold && handoff) {
                assertTrue(nav.currentDestination?.hasRoute<HomeRoute>() == true)
                assertNull(nav.previousBackStackEntry)
                verify(exactly = 1) { chat.leaveHandoffForHome() }
            } else {
                assertTrue(nav.currentDestination?.hasRoute<ChatDetailRoute>() == true)
                assertTrue(nav.previousBackStackEntry?.destination?.hasRoute<SearchRoute>() == true)
                verify(exactly = 0) { chat.leaveHandoffForHome() }
            }
        }
    }

    @Test fun coldHandoffUnderSearchDropsTheDetailStack() = restore(handoff = true, cold = true)
    @Test fun rotationKeepsHandoffUnderSearch() = restore(handoff = true, cold = false)
    @Test fun coldOrdinarySearchKeepsItsStack() = restore(handoff = false, cold = true)
}
