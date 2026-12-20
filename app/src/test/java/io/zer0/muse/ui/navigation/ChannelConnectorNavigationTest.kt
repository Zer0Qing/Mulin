package io.zer0.muse.ui.navigation

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import io.zer0.muse.ui.agentbot.AgentProfileDestination
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ChannelConnectorNavigationTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private lateinit var nav: NavHostController

    @Test fun openingChannelsFromConnectorsReturnsToTheOriginalHub() {
        mountGraph()
        compose.runOnIdle {
            nav.navigateSingleTop(ChannelSettingsRoute)
            val originalHub = nav.currentBackStackEntry
            nav.openConnectorsFromChannels()
            assertTrue(nav.currentDestination?.hasRoute<ConnectorSettingsRoute>() == true)

            nav.openChannelsFromConnectors()
            assertSame(originalHub, nav.currentBackStackEntry)
            assertTrue(nav.popBackStackSafe())
            assertTrue(nav.currentDestination?.hasRoute<SearchRoute>() == true)
        }
    }

    @Test fun directConnectorsEntryCollapsesTheReverseLinkBackToConnectors() {
        mountGraph()
        compose.runOnIdle {
            nav.navigateSingleTop(ConnectorSettingsRoute)
            val originalConnectors = nav.currentBackStackEntry
            nav.openChannelsFromConnectors()
            assertTrue(nav.currentDestination?.hasRoute<ChannelSettingsRoute>() == true)
            assertTrue(nav.popBackStackSafe())
            assertSame(originalConnectors, nav.currentBackStackEntry)

            nav.openChannelsFromConnectors()
            nav.openConnectorsFromChannels()
            assertSame(originalConnectors, nav.currentBackStackEntry)
            assertTrue(nav.popBackStackSafe())
            assertTrue(nav.currentDestination?.hasRoute<SearchRoute>() == true)
        }
    }

    @Test fun returningToAnAssistantHubRetainsItsOriginalAssistant() {
        mountGraph()
        compose.runOnIdle {
            val assistantHub = AssistantChannelsRoute("assistant")
            nav.navigateSingleTop(assistantHub)
            val originalHub = nav.currentBackStackEntry
            nav.openConnectorsFromChannels()
            nav.openChannelsFromConnectors()

            assertSame(originalHub, nav.currentBackStackEntry)
            assertEquals(assistantHub, nav.currentBackStackEntry?.toRoute<AssistantChannelsRoute>())
            assertTrue(nav.popBackStackSafe())
            assertTrue(nav.currentDestination?.hasRoute<SearchRoute>() == true)
        }
    }

    @Test fun profileOpensChannelsForTheRequestedAssistant() {
        mountGraph()
        compose.runOnIdle {
            nav.openAgentProfileDestination(AgentProfileDestination.CHANNELS, "assistant-b")
            assertEquals(AssistantChannelsRoute("assistant-b"), nav.currentBackStackEntry?.toRoute<AssistantChannelsRoute>())
        }
    }

    @Test fun profileAndConnectorReturnKeepTheCreationIdentity() {
        mountGraph()
        compose.runOnIdle {
            nav.openAgentProfileDestination(AgentProfileDestination.CHANNELS, "assistant-b", 42L)
            val original = nav.currentBackStackEntry
            nav.openConnectorsFromChannels()
            nav.openChannelsFromConnectors()
            assertSame(original, nav.currentBackStackEntry)
            assertEquals(AssistantChannelOwnerRoute("assistant-b", 42L), original?.toRoute<AssistantChannelOwnerRoute>())
        }
    }

    private fun mountGraph() {
        compose.setContent {
            val controller = rememberNavController()
            NavHost(controller, startDestination = SearchRoute) {
                composable<SearchRoute> {}
                composable<ChannelSettingsRoute> {}
                composable<AssistantChannelsRoute> {}
                composable<AssistantChannelOwnerRoute> {}
                composable<ConnectorSettingsRoute> {}
            }
            nav = controller
        }
    }
}
