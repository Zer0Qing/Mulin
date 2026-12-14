package io.zer0.muse.miniphone.ui.shell

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.miniphone.api.MpProfile
import io.zer0.muse.miniphone.ui.theme.MiniPhoneTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private const val FEATURE_PAGE_TAG = "mp-feature-page"
private const val FEATURE_BACK_TAG = "mp-feature-back"

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class MiniPhoneFeatureNavigationTest {

    @get:Rule
    val compose = createComposeRule()

    private val profile = MpProfile(nickname = "我")

    @Test
    fun discoveryOpensEveryoneAfterMyMoments() {
        compose.setContent {
            MiniPhoneTheme(darkTheme = false) {
                MiniPhoneShell(
                    state = ShellUiState(profile = profile),
                    momentsContent = { mine, back ->
                        Text(mine.toString(), modifier = Modifier.testTag(FEATURE_PAGE_TAG).clickable(onClick = back))
                    },
                )
            }
        }
        compose.onNodeWithTag(MiniPhoneTags.tab(MiniPhoneTab.ME)).performClick()
        compose.onNodeWithTag(MiniPhoneTags.MY_MOMENTS_ROW).performScrollTo().performClick()
        compose.onNodeWithTag(FEATURE_PAGE_TAG).assertTextEquals("true").performClick()
        compose.onNodeWithTag(MiniPhoneTags.MY_MOMENTS_ROW).assertIsDisplayed()
        compose.onNodeWithTag(MiniPhoneTags.tab(MiniPhoneTab.DISCOVER)).performClick()
        val context: Context = ApplicationProvider.getApplicationContext()
        val moments = compose.onNodeWithTag(MiniPhoneTags.MOMENTS_ENTRY)
        moments.assertIsDisplayed()
            .assertTextEquals(context.getString(MiniPhoneFeature.MOMENTS.labelRes))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assertHasClickAction()
            .performClick()
        compose.onNodeWithTag(FEATURE_PAGE_TAG).assertTextEquals("false").performClick()
        moments.assertIsDisplayed().performClick()
        compose.onNodeWithTag(FEATURE_PAGE_TAG).assertTextEquals("false")
    }

    @Test
    fun `发现页每个入口都打开注册表里对应的模块并能返回`() {
        val opened = mutableListOf<String>()
        compose.setContent {
            MiniPhoneTheme(darkTheme = false) {
                MiniPhoneShell(
                    state = ShellUiState(profile = profile),
                    featureContent = { feature, onBack ->
                        opened.add(feature.id)
                        Text(text = feature.id, modifier = Modifier.testTag(FEATURE_PAGE_TAG))
                        Text(
                            text = "back",
                            modifier = Modifier
                                .testTag(FEATURE_BACK_TAG)
                                .clickable(onClick = onBack),
                        )
                    },
                )
            }
        }

        compose.onNodeWithTag(MiniPhoneTags.tab(MiniPhoneTab.DISCOVER)).performClick()
        val discoverList = compose.onNode(hasScrollToIndexAction())
        MiniPhoneFeatureCatalog.entries.forEach { feature ->
            // 屏外项可能尚未组合，先用列表键定位入口。
            discoverList.performScrollToKey(feature.id)
            compose.onNodeWithTag(feature.tag).assertIsDisplayed().performClick()
            compose.onNodeWithTag(FEATURE_PAGE_TAG).assertTextEquals(feature.id)
            compose.onNodeWithTag(FEATURE_BACK_TAG).performClick()
            // 返回后回到发现页，下一个入口仍在
            compose.onNodeWithTag(MiniPhoneTags.PAGE_TITLE).assertIsDisplayed()
        }
        assertEquals(MiniPhoneFeatureCatalog.entries.map { it.id }, opened)
    }

    @Test
    fun `打开模块时 tab 栏与页头让位给整页内容`() {
        compose.setContent {
            MiniPhoneTheme(darkTheme = false) {
                MiniPhoneShell(
                    state = ShellUiState(profile = profile),
                    featureContent = { feature, _ ->
                        Text(text = feature.id, modifier = Modifier.testTag(FEATURE_PAGE_TAG))
                    },
                )
            }
        }
        compose.onNodeWithTag(MiniPhoneTags.tab(MiniPhoneTab.DISCOVER)).performClick()
        compose.onNodeWithTag(MiniPhoneTags.MOMENTS_ENTRY).assertIsDisplayed()
        compose.onNodeWithTag(MiniPhoneTags.MOMENTS_ENTRY).performClick()
        compose.onNodeWithTag(FEATURE_PAGE_TAG).assertTextEquals(MiniPhoneFeature.MOMENTS.id)
        compose.onNodeWithTag(MiniPhoneTags.PAGE_TITLE).assertDoesNotExist()
        compose.onNodeWithTag(MiniPhoneTags.tab(MiniPhoneTab.DISCOVER)).assertDoesNotExist()
    }
}
