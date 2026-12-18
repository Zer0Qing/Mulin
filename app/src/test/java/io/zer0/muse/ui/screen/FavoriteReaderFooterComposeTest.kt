package io.zer0.muse.ui.screen

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.muse.R
import io.zer0.muse.data.session.FavoriteSourceLookup
import io.zer0.muse.data.session.FavoriteSourceOpenResult
import io.zer0.muse.ui.artifact.ArtifactRenderMode
import io.zer0.muse.ui.artifact.FullScreenDocumentReader
import io.zer0.muse.ui.chat.ChatUiState
import io.zer0.muse.ui.chat.ChatViewModel
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "en-rUS-w280dp-h560dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FavoriteReaderFooterComposeTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun imageOnlyFavoriteKeepsBothFooterActionsVisibleAndSourceCanRetry() {
        val photo = UIMessage(
            role = MessageRole.USER,
            content = "",
            imageBase64List = listOf(
                "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=",
            ),
            favorite = true,
        )
        val vm = favoriteViewModel(photo, FavoriteSourceLookup.ReadFailed)
        val checkedSource = CompletableDeferred<FavoriteSourceLookup>()
        coEvery { vm.inspectFavoriteSource(photo.id.toString()) } coAnswers { checkedSource.await() }
        val firstOpen = CompletableDeferred<FavoriteSourceOpenResult>()
        coEvery { vm.openFavoriteSource(photo.id.toString()) } coAnswers { firstOpen.await() }
        var opens = 0
        showFavorite(vm, photo) { opens++ }

        val sourceLabel = label(R.string.quote_open_source)
        val copyLabel = label(R.string.common_copy)
        val inReader = hasAnyAncestor(isDialog())
        val inMenu = hasAnyAncestor(isPopup())
        val source = compose.onNode(hasText(sourceLabel) and inReader)
        val copy = compose.onNode(hasText(copyLabel) and inReader)
        source.assertIsDisplayed().assertIsNotEnabled()
        copy.assertIsDisplayed().assertIsNotEnabled()
        compose.runOnIdle { checkedSource.complete(FavoriteSourceLookup.ReadFailed) }
        compose.onNodeWithText(label(R.string.favorites_source_check_failed)).assertIsDisplayed()
        val sourceBounds = source.assertIsDisplayed().assertIsEnabled().fetchSemanticsNode().boundsInRoot
        val copyBounds = copy.assertIsDisplayed().assertIsNotEnabled().fetchSemanticsNode().boundsInRoot
        val dialogBounds = compose.onNode(isDialog()).fetchSemanticsNode().boundsInRoot
        assertTrue(copyBounds.right <= sourceBounds.left)
        assertEquals(copyBounds.center.y, sourceBounds.center.y, 1f)
        assertTrue(sourceBounds.right <= dialogBounds.right && sourceBounds.bottom <= dialogBounds.bottom)

        compose.onNode(hasContentDescription(label(R.string.action_more)) and hasAnyAncestor(isDialog())).performClick()
        compose.onNode(hasText(label(R.string.ux91_daily_view_image)) and inMenu)
            .performScrollTo().assertIsDisplayed()
        compose.onAllNodes(hasText(sourceLabel) and inMenu).assertCountEquals(0)
        compose.onAllNodes(hasText(copyLabel) and inMenu).assertCountEquals(0)
        source.assertExists()
        val largeText = label(R.string.ui106_workspace_reader_size, label(R.string.settings_theme_font_large))
        compose.onNode(hasText(largeText) and inMenu).performScrollTo().performClick()

        val sameFrame = requireNotNull(source.fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        compose.runOnIdle {
            sameFrame()
            sameFrame()
        }
        source.assertIsNotEnabled()
        compose.onNodeWithText(label(R.string.favorites_source_opening)).assertIsDisplayed()
        compose.runOnIdle { firstOpen.complete(FavoriteSourceOpenResult.FAILED) }
        compose.onNodeWithText(label(R.string.favorites_source_open_failed)).assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, opens) }
        coVerify(exactly = 1) { vm.openFavoriteSource(photo.id.toString()) }

        coEvery { vm.openFavoriteSource(photo.id.toString()) } returns FavoriteSourceOpenResult.OPENED
        source.assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(1, opens) }
        coVerify(exactly = 2) { vm.openFavoriteSource(photo.id.toString()) }
        source.assertDoesNotExist()
    }

    @Test
    fun removingTheFavoriteDuringRetryKeepsOnlyTheOpenReader() {
        val saved = UIMessage(role = MessageRole.USER, content = "Saved during retry", favorite = true)
        val state = MutableStateFlow(ChatUiState(favoriteMessages = listOf(saved), isFavoritesLoading = false))
        val vm = favoriteViewModel(saved, FavoriteSourceLookup.ReadFailed)
        every { vm.state } returns state
        val pending = CompletableDeferred<FavoriteSourceOpenResult>()
        coEvery { vm.openFavoriteSource(saved.id.toString()) } returns FavoriteSourceOpenResult.FAILED
        showFavorite(vm, saved) { error("A removed source must not navigate") }
        val source = compose.onNodeWithText(label(R.string.quote_open_source))
        source.assertIsEnabled().performClick()
        compose.onNodeWithText(label(R.string.favorites_source_open_failed)).assertIsDisplayed()
        coEvery { vm.openFavoriteSource(saved.id.toString()) } coAnswers { pending.await() }
        source.assertIsEnabled().performClick()
        compose.onNodeWithText(label(R.string.favorites_source_opening)).assertIsDisplayed()
        compose.runOnIdle { state.value = state.value.copy(favoriteMessages = emptyList()) }
        compose.onNodeWithText(label(R.string.quote_source_unavailable)).assertIsDisplayed()
        compose.runOnIdle { pending.complete(FavoriteSourceOpenResult.UNAVAILABLE) }
        compose.onNodeWithText(saved.content).assertIsDisplayed()
        source.assertIsNotEnabled()
        coVerify(exactly = 2) { vm.openFavoriteSource(saved.id.toString()) }
        compose.onNode(hasContentDescription(label(R.string.action_back)) and hasAnyAncestor(isDialog())).performClick()
        source.assertDoesNotExist()
        compose.onNodeWithText(saved.content).assertDoesNotExist()
        compose.onNodeWithText(label(R.string.favorites_empty_title)).assertIsDisplayed()
    }

    @Test
    fun missingSourceHasADisabledActionAndKeepsItsOwnExplanation() =
        assertUnavailable(FavoriteSourceLookup.Missing, R.string.quote_source_unavailable)

    @Test
    fun legacySnapshotHasADisabledSourceAndKeepsItsOwnExplanation() =
        assertUnavailable(FavoriteSourceLookup.LegacySnapshot, R.string.favorite_legacy_copy)

    @Test
    fun cardCopyHasADisabledSourceAndKeepsItsOwnExplanation() =
        assertUnavailable(FavoriteSourceLookup.CardSnapshot, R.string.favorites_source_snapshot)

    @Test
    fun otherConversationHasADisabledSourceAndKeepsItsOwnExplanation() =
        assertUnavailable(FavoriteSourceLookup.OtherConversation, R.string.favorites_source_other_conversation)

    @Test
    fun documentReaderKeepsTheCopyAndSessionActions() {
        var jumped = false
        var copied: String? = null
        val body = "A document outside Favorites"
        compose.setContent {
            MuseTheme(fontSizeScale = "large") {
                FullScreenDocumentReader(
                    title = "Document fixture",
                    content = body,
                    mode = ArtifactRenderMode.PlainText,
                    onDismiss = {},
                    onCopy = { copied = it },
                    onOpenSession = { jumped = true },
                )
            }
        }
        compose.onNodeWithText(label(R.string.common_copy)).assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(body, copied) }
        compose.onNodeWithText(label(R.string.quote_open_source)).assertDoesNotExist()
        compose.onNodeWithText(label(R.string.artifact_jump_to_chat)).performScrollTo().assertIsDisplayed().performClick()
        compose.runOnIdle { assertTrue(jumped) }
    }

    private fun assertUnavailable(lookup: FavoriteSourceLookup, note: Int) {
        val message = UIMessage(role = MessageRole.ASSISTANT, content = "Favorite fixture", favorite = true)
        val vm = favoriteViewModel(message, lookup)
        showFavorite(vm, message) { error("This source cannot open") }
        compose.onNodeWithText(label(note)).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.quote_open_source)).assertIsDisplayed().assertIsNotEnabled()
        compose.onNodeWithText(label(R.string.common_copy)).assertIsEnabled()
        coVerify(exactly = 0) { vm.openFavoriteSource(any()) }
    }

    private fun favoriteViewModel(message: UIMessage, lookup: FavoriteSourceLookup) = mockk<ChatViewModel> {
        every { state } returns MutableStateFlow(ChatUiState(favoriteMessages = listOf(message), isFavoritesLoading = false))
        coEvery { inspectFavoriteSource(message.id.toString()) } returns lookup
    }

    private fun showFavorite(vm: ChatViewModel, message: UIMessage, onSourceOpened: () -> Unit) {
        compose.setContent {
            MuseTheme(fontSizeScale = "large") {
                FavoritesScreen(
                    onBack = {},
                    viewModel = vm,
                    onSourceOpened = onSourceOpened,
                    initialFavoriteId = message.id.toString(),
                )
            }
        }
    }

    private fun label(id: Int, vararg args: String) = compose.activity.getString(id, *args)
}
