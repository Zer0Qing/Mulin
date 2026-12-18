package io.zer0.muse.ui.chat

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.AnnotatedString
import androidx.test.core.app.ApplicationProvider
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.zer0.muse.R
import io.zer0.muse.tools.BrowserManager
import io.zer0.muse.ui.common.feedback.MuseToast
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BrowserCapsuleTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun displayState_exposesNotStartedLoadingAndReadyStates() {
        assertEquals(
            BrowserDisplayState.NOT_STARTED,
            browserDisplayState(isActive = false, isLoading = false, url = ""),
        )
        assertEquals(
            BrowserDisplayState.LOADING,
            browserDisplayState(isActive = true, isLoading = true, url = ""),
        )
        assertEquals(
            BrowserDisplayState.BLANK_PAGE,
            browserDisplayState(isActive = true, isLoading = false, url = "about:blank"),
        )
        assertEquals(
            BrowserDisplayState.READY,
            browserDisplayState(isActive = true, isLoading = false, url = "https://example.com"),
        )
        assertEquals(false, shouldShowBrowserCapsule(BrowserDisplayState.NOT_STARTED))
        assertEquals(true, shouldShowBrowserCapsule(BrowserDisplayState.LOADING))
        assertEquals(true, shouldShowBrowserCapsule(BrowserDisplayState.BLANK_PAGE))
        assertEquals(true, shouldShowBrowserCapsule(BrowserDisplayState.READY))
    }

    @Test
    fun pageLabel_prefersTitleThenUsesHostAndHidesBlankUrl() {
        assertEquals("Article", browserPageLabel(" Article ", "https://example.com/article"))
        assertEquals("example.com", browserPageLabel("", "https://www.example.com/article"))
        assertEquals("", browserPageLabel("", "about:blank"))
    }

    @Test
    fun capsule_isHiddenBeforeAiUsesBrowser() {
        val manager = mockk<BrowserManager>()
        every { manager.isActive } returns MutableStateFlow(false)
        every { manager.isLoading } returns MutableStateFlow(false)
        every { manager.currentUrl } returns MutableStateFlow("")
        every { manager.currentTitle } returns MutableStateFlow("")

        composeTestRule.setContent {
            MaterialTheme {
                BrowserStatusCapsule(manager = manager)
            }
        }

        composeTestRule
            .onAllNodesWithText(
                ApplicationProvider.getApplicationContext<android.content.Context>()
                    .getString(R.string.browser_status_not_started),
            )
            .assertCountEquals(0)
    }

    @Test
    fun blankViewerOffersAnEditableAddressAndSubmitsSearchOrUrlThroughTheManager() {
        val url = MutableStateFlow("")
        val manager = viewerManager(url)
        val query = "weather tomorrow"
        val destination = "https://example.test/"
        coEvery { manager.showBlankPageIfNeeded() } coAnswers {
            url.value = "about:blank"
            Result.success(Unit)
        }
        coEvery { manager.navigate(query) } returns Result.failure(SecurityException("Fixture denial"))
        coEvery { manager.navigate(destination) } coAnswers {
            url.value = destination
            Result.success(Unit)
        }

        MuseToast.clear()
        try {
            composeTestRule.setContent {
                MaterialTheme {
                    BrowserViewerDialog(manager, onDismiss = {})
                }
            }
            val address = composeTestRule.onNode(hasContentDescription(text(R.string.browser_address_bar)) and hasSetTextAction())
            address.assertIsDisplayed().assert(addressText(""))
            composeTestRule.onNodeWithText(text(R.string.browser_viewer_blank_title)).assertDoesNotExist()

            address.performClick().performTextReplacement(query)
            address.performImeAction()
            address.assert(addressText(query))
            composeTestRule.runOnIdle {
                assertEquals(text(R.string.web_navigation_denied), MuseToast.message.value?.text)
            }

            address.performClick().performTextReplacement(destination)
            address.performImeAction()
            address.assert(addressText(destination))
            coVerify(exactly = 1) { manager.navigate(query) }
            coVerify(exactly = 1) { manager.navigate(destination) }
        } finally {
            MuseToast.clear()
        }
    }

    @Test
    fun viewerReportsAssistantNavigationWhileKeepingTheAddressReachable() {
        val url = MutableStateFlow("")
        val loading = MutableStateFlow(true)
        val manager = viewerManager(url, loading)
        composeTestRule.setContent {
            MaterialTheme {
                BrowserViewerDialog(manager, onDismiss = {})
            }
        }

        val address = composeTestRule.onNode(hasContentDescription(text(R.string.browser_address_bar)) and hasSetTextAction())
        val progress = composeTestRule.onNodeWithContentDescription(text(R.string.browser_status_loading))
        progress.assertExists()
        address.assertIsDisplayed().assert(addressText(""))
        val destination = "https://example.test/assistant"
        composeTestRule.runOnIdle {
            url.value = destination
            loading.value = false
        }
        progress.assertDoesNotExist()
        address.assert(addressText(destination))
        coVerify(exactly = 0) { manager.navigate(any()) }
    }

    private fun viewerManager(url: MutableStateFlow<String>, loading: MutableStateFlow<Boolean> = MutableStateFlow(false)) =
        mockk<BrowserManager>(relaxed = true).also { manager ->
            every { manager.currentUrl } returns url
            every { manager.isLoading } returns loading
            every { manager.canGoBack } returns MutableStateFlow(false)
            every { manager.canGoForward } returns MutableStateFlow(false)
            coEvery { manager.showBlankPageIfNeeded() } returns Result.success(Unit)
        }

    private fun addressText(value: String) =
        SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString(value))

    private fun text(id: Int) = ApplicationProvider.getApplicationContext<android.content.Context>().getString(id)
}
