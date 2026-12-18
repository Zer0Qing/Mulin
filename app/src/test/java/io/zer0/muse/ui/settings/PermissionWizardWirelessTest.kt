package io.zer0.muse.ui.settings

import android.app.Application
import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.zer0.muse.R
import io.zer0.muse.automation.AutomationInitializationState
import io.zer0.muse.automation.AutomationInitializer
import io.zer0.muse.permission.PermissionCoordinator
import io.zer0.muse.tools.ToolRegistry
import io.zer0.muse.tools.system.AccessibilityProviderInstaller
import io.zer0.muse.tools.system.ShizukuAuthorizer
import io.zer0.muse.tools.system.ShizukuInstaller
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PermissionWizardWirelessTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun embeddedWizardOpensWirelessSetupAndReturnsToWizard() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val coordinator = mockk<PermissionCoordinator>(relaxed = true)
        every { coordinator.snapshot } returns MutableStateFlow(PermissionCoordinator.PermissionSnapshot())
        startKoin {
            modules(
                module {
                    single { coordinator }
                    single { mockk<AccessibilityProviderInstaller>(relaxed = true) }
                    single { mockk<ShizukuAuthorizer>(relaxed = true) }
                    single { mockk<ShizukuInstaller>(relaxed = true) }
                    single { mockk<ToolRegistry>(relaxed = true) }
                },
            )
        }
        mockkObject(AutomationInitializer)
        try {
            every { AutomationInitializer.state } returns MutableStateFlow<AutomationInitializationState>(
                AutomationInitializationState.Ready(mockk(relaxed = true)),
            )
            every { AutomationInitializer.localWirelessDebugging } returns null
            var exits = 0
            compose.setContent {
                MaterialTheme { PermissionWizardScreen(onBack = { exits++ }) }
            }
            val title = context.getString(R.string.permission_wizard_title)
            compose.onNodeWithText(title).assertExists()
            compose.onNodeWithText(context.getString(R.string.local_adb_title)).performScrollTo().performClick()
            compose.onNodeWithText(title).assertDoesNotExist()
            compose.onNodeWithText(context.getString(R.string.local_adb_unavailable)).assertExists()
            compose.onNodeWithContentDescription(context.getString(R.string.action_back)).performClick()
            compose.onNodeWithText(title).assertExists()
            assertEquals(0, exits)
        } finally {
            unmockkObject(AutomationInitializer)
            stopKoin()
        }
    }
}
