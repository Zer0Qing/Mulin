package io.zer0.muse.ui.channel

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import io.zer0.muse.R
import io.zer0.muse.channel.ChannelConfig
import io.zer0.muse.channel.ChannelConnectionState
import io.zer0.muse.channel.ChannelManager
import io.zer0.muse.channel.ChannelPlatform
import io.zer0.muse.ui.theme.MuseTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en-rUS-w520dp-h840dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ChannelInboxFiltersComposeTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun wideFiltersDisplayTheirLabelsAndExposeSelection() {
        showFilters()

        option(R.string.channel_inbox_filter_all).assertIsDisplayed().assertIsSelected()
        option(R.string.channel_inbox_filter_issues).assertIsDisplayed().assertIsNotSelected().performClick()
        option(R.string.channel_inbox_filter_issues).assertIsSelected()
        option(R.string.channel_inbox_filter_all).assertIsNotSelected()
    }

    @Test
    @Config(qualifiers = "en-rUS-w320dp-h840dp-mdpi")
    fun narrowLargeTextFiltersOpenASelectableList() {
        showFilters(fontScale = 2f)

        val trigger = compose.onNodeWithContentDescription(label(R.string.channel_inbox_filter_title))
        fun openWithSelection(id: Int) {
            trigger.assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, label(id)))
                .assert(SemanticsMatcher.keyIsDefined(SemanticsActions.Expand))
                .performClick()
            trigger.assert(SemanticsMatcher.keyIsDefined(SemanticsActions.Collapse))
        }
        fun dropdownOption(id: Int) = compose.onNode(
            hasText(label(id)) and hasClickAction() and hasAnyAncestor(isPopup()),
        ).performScrollTo().assertIsDisplayed()

        openWithSelection(R.string.channel_inbox_filter_all)
        dropdownOption(R.string.channel_inbox_filter_all).assertIsSelected()
        dropdownOption(R.string.channel_inbox_filter_issues).assertIsNotSelected().performClick()
        openWithSelection(R.string.channel_inbox_filter_issues)
        dropdownOption(R.string.channel_inbox_filter_issues).assertIsSelected()
        dropdownOption(R.string.channel_inbox_filter_all).assertIsNotSelected()
    }

    @Test
    fun switchingPlatformClearsSecretsAndHidesThem() {
        val manager = ChannelManager(compose.activity, emptyMap())
        compose.setContent {
            MuseTheme {
                ChannelSetupWizardSheet(
                    initialPlatform = ChannelPlatform.FEISHU,
                    assistantId = "fixture",
                    assistantName = "Fixture",
                    manager = manager,
                    onDismiss = {},
                    onCompleted = {},
                    onRestartReceiver = {},
                )
            }
        }
        compose.onAllNodes(hasSetTextAction())[1].performTextInput("fixture-app")
        compose.onAllNodes(hasSetTextAction())[2].performTextInput("fixture-secret")
        compose.onNodeWithContentDescription(label(R.string.channel_secret_show)).performClick()
        compose.onNodeWithText(label(R.string.channel_wizard_next)).assertIsEnabled()
        compose.onNodeWithText(label(R.string.channel_wizard_prev)).performClick()
        compose.onNodeWithText(label(channelPlatformNameRes(ChannelPlatform.QQ))).performClick()
        compose.onNodeWithContentDescription(label(R.string.channel_secret_show)).performClick()
        compose.onNodeWithText("fixture-app").assertDoesNotExist()
        compose.onNodeWithText("fixture-secret").assertDoesNotExist()
        compose.onNodeWithText(label(R.string.channel_wizard_next)).assertIsNotEnabled()
        assertTrue(manager.channels.value.isEmpty())
    }

    @Test
    fun connectionAndDraftDecisionsRespectIdentityAndEdits() {
        val cfg = ChannelConfig("fixture", ChannelPlatform.WECLAW, appId = "bot", targetId = "owner")
        val custom = cfg.copy(policyTargets = listOf("first", "second"))
        val same = custom.withWeClawScan(custom, "bot", "renewed", "", "owner")
        assertEquals("renewed", same.appSecret)
        assertEquals(custom.policyTargets, same.policyTargets)
        val swapped = custom.withWeClawScan(custom, "other", "changed", "", "peer")
        assertEquals("changed", swapped.appSecret)
        assertEquals("peer", swapped.targetId)
        assertEquals(listOf("peer"), swapped.policyTargets)
        assertTrue(custom.withWeClawScan(custom, "other", "changed", "", "").policyTargets.isEmpty())
        assertFalse(cfg.isNewWeClawIdentity("bot", "owner"))
        assertTrue(cfg.isNewWeClawIdentity("new", "owner"))
        assertTrue(cfg.isNewWeClawIdentity("bot", "new"))
        assertEquals(R.string.channel_status_auth_error, weClawConnectionMessage(ChannelConnectionState.AUTH_ERROR))
        assertEquals(R.string.channel_connection_unconfirmed, weClawConnectionMessage(null))
        val keyword = cfg.copy(groupTriggerMode = ChannelConfig.GROUP_TRIGGER_KEYWORD)
        assertFalse(keyword.validChannelKeywords())
        assertTrue(keyword.copy(triggerKeywords = listOf("hello")).validChannelKeywords())
        assertFalse(validChannelHours("23", "24"))
        assertFalse(validChannelHours("", "0"))
        assertTrue(validChannelHours("23", "0"))
        assertTrue(validChannelHours("7", "7"))
        assertEquals("next", remainingChannelDraft("next", 2, 1))
        assertEquals("", remainingChannelDraft("sent", 1, 1))
    }

    private fun showFilters(fontScale: Float = 1f) {
        compose.setContent {
            MuseTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                    var selected by remember { mutableStateOf<UnifiedInboxFilter>(UnifiedInboxFilter.All) }
                    UnifiedInboxFilterRow(
                        filters = listOf(
                            UnifiedInboxFilter.All,
                            UnifiedInboxFilter.Issues,
                            UnifiedInboxFilter.PlatformFilter(ChannelPlatform.WECLAW),
                        ),
                        current = selected,
                        onSelect = { selected = it },
                    )
                }
            }
        }
    }

    private fun option(id: Int) = compose.onNode(
        hasText(label(id)) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton),
    )

    private fun label(id: Int) = compose.activity.getString(id)
}
