package io.zer0.muse.ui.artifact

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import io.mockk.every
import io.mockk.mockk
import io.zer0.muse.R
import io.zer0.muse.data.artifact.ArtifactRepository
import io.zer0.muse.data.media.MediaGenerationManager
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ArtifactCenterEmptyHelpTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val hasItems = MutableStateFlow(false)
    private val repository = mockk<ArtifactRepository>()
    private val media = mockk<MediaGenerationManager>()

    @Test
    fun onlyTheEmptyLibraryOffersOnDemandSavingHelp() {
        every { repository.observeLibraryPage(any(), any(), any()) } returns flowOf(emptyList())
        showLibrary()
        waitFor(R.string.artifact_center_empty)
        val action = compose.onNode(hasClickAction() and hasText(text(R.string.artifact_center_save_help)))
        val help = compose.onNodeWithText(text(R.string.artifact_center_save_from_chat_help))
        compose.onNodeWithText(text(R.string.artifact_center_empty_hint)).assertDoesNotExist()
        help.assertDoesNotExist()
        action.performClick()
        help.assertIsDisplayed()
        compose.onNodeWithText(text(R.string.common_close)).performClick()
        help.assertDoesNotExist()

        compose.runOnIdle { hasItems.value = true }
        waitFor(R.string.artifact_center_filter_empty)
        compose.onNodeWithText(text(R.string.artifact_center_filter_empty)).assertIsDisplayed()
        action.assertDoesNotExist()
    }

    @Test
    fun loadingFailureExposesRetryAndARecoveredEmptyLibraryShowsHelp() {
        every { repository.observeLibraryPage(any(), any(), any()) } returnsMany listOf(
            flow { throw IllegalStateException("Test library load failed") },
            flowOf(emptyList()),
        )
        showLibrary()
        waitFor(R.string.artifact_center_load_failed)
        val action = compose.onNode(hasClickAction() and hasText(text(R.string.artifact_center_save_help)))
        action.assertDoesNotExist()
        compose.onNode(hasText(text(R.string.common_retry)) and hasClickAction()).performClick()
        waitFor(R.string.artifact_center_empty)
        action.assertIsDisplayed()
    }

    private fun showLibrary() {
        every { repository.observeLibraryHasItems() } returns hasItems
        every { media.observeAssetsPage(any(), any()) } returns flowOf(emptyList())
        compose.setContent {
            MuseTheme {
                ArtifactCenterScreen(onBack = {}, repository = repository, mediaManager = media, mediaStorage = mockk())
            }
        }
    }

    private fun text(id: Int): String = compose.activity.getString(id)

    private fun waitFor(id: Int) {
        val label = text(id)
        compose.waitUntil(5_000) { compose.onAllNodes(hasText(label)).fetchSemanticsNodes().isNotEmpty() }
    }
}
