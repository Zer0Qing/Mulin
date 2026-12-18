package io.zer0.muse.ui.chat

import android.app.Application
import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import io.mockk.mockk
import io.zer0.muse.R
import io.zer0.muse.data.HomeLayoutMode
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.tools.AppUiSurfaceOptions
import io.zer0.muse.ui.groupchat.GroupChatTitleBar
import io.zer0.muse.ui.settings.HomeLayoutSection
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
@Config(sdk = [33], application = Application::class, qualifiers = "zh-rCN-w360dp-h780dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ConversationTitleBarAndHomeLayoutTest {

    @get:Rule
    val compose = createComposeRule()

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test
    fun normalTitleBarUsesTranslucentFadeGradientToTransparent() {
        var stops: Array<Pair<Float, Color>> = emptyArray()
        compose.setContent {
            MuseTheme(darkTheme = false) {
                stops = conversationHeaderGradientStops(MaterialTheme.colorScheme.background, dark = false)
                ConversationTitleBar(
                    onBack = {},
                    menuOpen = false,
                    onOpenMenu = {},
                    museClassic = false,
                ) {
                    ConversationTitleText("小聆")
                }
            }
        }
        compose.onNodeWithTag(CHAT_TOPBAR_GRADIENT_TAG).assertIsDisplayed()
        assertTrue(stops.first().second.alpha < 1f)
        assertEquals(0f, stops.last().second.alpha, 0.001f)
    }

    @Test
    fun classicTitleBarRendersThreeIndependentClickableIslandsInDarkAndLargeFont() {
        var backClicks = 0
        var titleClicks = 0
        var menuClicks = 0

        compose.setContent {
            MuseTheme(darkTheme = true) {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 1.3f)) {
                    ConversationTitleBar(
                        onBack = { backClicks++ },
                        menuOpen = false,
                        onOpenMenu = { menuClicks++ },
                        museClassic = true,
                        titleModifier = Modifier.clickable { titleClicks++ },
                    ) {
                        MuseClassicConversationTitle(
                            title = "小聆",
                            subtitle = "今天的工作计划讨论",
                            duration = "相伴第 128 天",
                        )
                    }
                }
            }
        }

        compose.onNodeWithTag(CHAT_TOPBAR_GRADIENT_TAG).assertDoesNotExist()
        compose.onNodeWithTag(CHAT_TOPBAR_CLASSIC_LEFT_ISLAND_TAG).assertIsDisplayed()
        compose.onNodeWithTag(CHAT_TOPBAR_CLASSIC_CENTER_ISLAND_TAG).assertIsDisplayed()
        compose.onNodeWithTag(CHAT_TOPBAR_CLASSIC_RIGHT_ISLAND_TAG).assertIsDisplayed()

        compose.onNodeWithContentDescription(context.getString(R.string.action_back)).performClick()
        compose.onNodeWithText("小聆").performClick()
        compose.onNodeWithContentDescription(context.getString(R.string.chat_top_menu_cd)).performClick()

        compose.runOnIdle {
            assertEquals(1, backClicks)
            assertEquals(1, titleClicks)
            assertEquals(1, menuClicks)
        }
    }

    @Test
    fun groupChatTitleBarSupportsClassicThreeIslandsAndMemberClick() {
        var memberClicks = 0
        compose.setContent {
            MuseTheme {
                GroupChatTitleBar(
                    name = "产品评审群",
                    memberCount = 4,
                    onBack = {},
                    onShowMembers = { memberClicks++ },
                    menuOpen = false,
                    onOpenMenu = {},
                    onStopReading = null,
                    museClassic = true,
                    duration = "相伴第 12 天",
                )
            }
        }
        compose.onNodeWithTag(CHAT_TOPBAR_CLASSIC_CENTER_ISLAND_TAG).assertIsDisplayed()
        compose.onNodeWithText("产品评审群").performClick()
        compose.runOnIdle { assertEquals(1, memberClicks) }
    }

    @Test
    fun homeLayoutSectionHidesMuseClassicAndHiddenToolOptionIsRemoved() {
        assertEquals(HomeLayoutMode.CLASSIC, HomeLayoutMode.fromWire("muse_classic"))
        assertEquals(listOf(HomeLayoutMode.CLASSIC, HomeLayoutMode.DRAWER), HomeLayoutMode.selectableEntries)
        assertFalse(AppUiSurfaceOptions.options.any { it.id == "home_tabs_at_top" })

        val repo = mockk<SettingsRepository>(relaxed = true)
        compose.setContent {
            MuseTheme {
                HomeLayoutSection(settings = repo, layoutMode = HomeLayoutMode.MUSE_CLASSIC, defaultPage = 0)
            }
        }
        compose.onNodeWithText(context.getString(R.string.settings_home_layout_classic)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.settings_home_layout_drawer)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.settings_home_layout_muse_classic)).assertDoesNotExist()
    }
}
