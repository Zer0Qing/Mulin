package io.zer0.muse.ui.settings

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.R
import io.zer0.muse.permission.PermissionCoordinator.PermissionSnapshot
import io.zer0.muse.ui.screen.NotificationMemoryPreference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import io.zer0.muse.accessibility.R as AccessibilityR

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "en-rUS")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PermissionDisclosureComposeTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test
    fun wizardExplainsLocalAndCloudUseBeforeTheSystemAction() {
        var opened = 0
        compose.setContent {
            MaterialTheme {
                Column {
                    PermissionWizardPrivacyStatus("Device permissions")
                    AccessibilityAuthorizationCard(PermissionSnapshot()) { opened++ }
                }
            }
        }

        val cloud = context.getString(AccessibilityR.string.device_automation_cloud_vision_disclosure)
        assertTrue(cloud.contains("screen images and interface summaries"))
        assertTrue(cloud.contains("model provider"))
        val detail = context.getString(R.string.permission_privacy_notice_body, cloud)
        assertTrue(detail.contains("happen on this device"))
        assertTrue(detail.contains("revoke access"))
        val notice = compose.onNodeWithText(detail)
        val action = compose.onNodeWithText(context.getString(R.string.permission_accessibility_open_system_settings))
        assertTrue(notice.fetchSemanticsNode().boundsInRoot.bottom < action.fetchSemanticsNode().boundsInRoot.top)
        action.assertHasClickAction().performClick()
        compose.runOnIdle { assertEquals(1, opened) }
    }

    @Test
    fun wizardShowsInstalledLabelsAndKeepsAuthorizationStatusSeparate() {
        val oldLabel = "Mulin UI automation (standalone)"
        val state = mutableStateOf(PermissionSnapshot(providerInstalled = true, providerServiceLabel = oldLabel))
        compose.setContent {
            MaterialTheme {
                AccessibilityAuthorizationCard(state.value) {}
            }
        }

        val builtInLabel = context.getString(R.string.automation_permission_a11y)
        compose.onNodeWithText(context.getString(R.string.permission_accessibility_builtin_system_label, builtInLabel)).assertExists()
        compose.onNodeWithText(context.getString(R.string.permission_accessibility_standalone_system_label, oldLabel)).assertExists()
        compose.onNodeWithText(context.getString(R.string.permission_accessibility_builtin_off)).assertExists()

        compose.runOnIdle { state.value = state.value.copy(accessibilityEnabled = true, accessibilityServiceDead = true) }
        compose.onNodeWithText(context.getString(R.string.ui106_permissions_screen_unavailable)).assertExists()
        compose.onNodeWithText(context.getString(R.string.accessibility_status_enabled)).assertDoesNotExist()

        compose.runOnIdle { state.value = state.value.copy(accessibilityServiceDead = false) }
        compose.onNodeWithText(context.getString(R.string.accessibility_status_enabled)).assertExists()
    }

    @Test
    fun installedCompanionStillShowsTheVolumeKeyWarningAndOffersUpdate() {
        var updated = 0
        compose.setContent {
            MaterialTheme {
                A11yProviderCard(
                    installed = true,
                    bundled = true,
                    installedServiceLabel = null,
                    needsBrandUpdate = false,
                    needsAbortUpdate = true,
                    onInstall = { updated++ },
                )
            }
        }

        val canonicalLabel = context.getString(AccessibilityR.string.standalone_accessibility_service_name)
        assertEquals(canonicalLabel, context.getString(R.string.permission_a11y_provider_title))
        compose.onNodeWithText(canonicalLabel).assertExists()
        compose.onNodeWithText(context.getString(R.string.permission_a11y_provider_installed)).assertExists()
        compose.onNodeWithText(context.getString(R.string.automation_guard_provider_update)).assertExists()
        compose.onNodeWithText(context.getString(R.string.permission_a11y_provider_update_btn)).performClick()
        compose.runOnIdle { assertEquals(1, updated) }
    }

    @Test
    fun notificationExamplesCanBeOpenedWhileSwitchIsDisabledAndNeverToggleIt() {
        val enabled = mutableStateOf(false)
        val changes = mutableListOf<Boolean>()
        compose.setContent {
            MaterialTheme {
                Column {
                    NotificationMemoryPreference(checked = false, enabled = enabled.value, onCheckedChange = { changes.add(it) })
                }
            }
        }

        val disclosure = context.getString(R.string.notif_memory_desc)
        assertTrue(disclosure.contains("model provider"))
        val memorySwitch = compose.onNode(
            hasText(context.getString(R.string.notif_memory_title)) and hasText(disclosure) and
                SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch),
        )
        memorySwitch.assertIsOff().assertIsNotEnabled()
        val examples = compose.onNode(
            hasText(context.getString(R.string.notif_memory_examples_title)) and
                SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button),
        )
        val examplesBody = compose.onNodeWithText(context.getString(R.string.notif_memory_examples_body))
        examplesBody.assertDoesNotExist()
        examples.performClick().assert(
            SemanticsMatcher.expectValue(
                SemanticsProperties.StateDescription,
                context.getString(R.string.notif_memory_examples_expanded),
            ),
        )
        examplesBody.assertExists()
        examples.performClick().assert(
            SemanticsMatcher.expectValue(
                SemanticsProperties.StateDescription,
                context.getString(R.string.notif_memory_examples_collapsed),
            ),
        )
        examplesBody.assertDoesNotExist()
        compose.runOnIdle {
            assertTrue(changes.isEmpty())
            enabled.value = true
        }
        memorySwitch.performClick()
        compose.runOnIdle { assertEquals(listOf(true), changes) }
    }
}
