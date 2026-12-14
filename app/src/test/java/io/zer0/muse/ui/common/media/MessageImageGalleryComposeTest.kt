package io.zer0.muse.ui.common.media

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import io.zer0.muse.R
import io.zer0.muse.ui.chat.movePendingImage
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MusePaddings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "en-rUS-w320dp-h640dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MessageImageGalleryComposeTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val images =
        List(3) { "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+aOioAAAAASUVORK5CYII=" }

    @Test
    fun `outgoing shows first image and side action then exposes ordered indexes`() {
        val opened = mutableListOf<Int>()
        compose.setContent {
            MaterialTheme {
                Box(Modifier.width(300.dp)) {
                    MessageImageGallery(images, outgoing = true, onOpenImage = { opened += it })
                }
            }
        }

        val first = compose.onNodeWithContentDescription("Image 1 / 3")
        val expand = compose.onNodeWithText("Show 3 photos")
        assertTrue(expand.fetchSemanticsNode().boundsInRoot.right <= first.fetchSemanticsNode().boundsInRoot.left)
        compose.onNodeWithContentDescription("Image 2 / 3").assertDoesNotExist()
        first.performClick()
        expand.performClick()
        compose.onNodeWithContentDescription("Image 3 / 3").performClick()
        compose.runOnIdle { assertEquals(listOf(0, 2), opened) }
        compose.onNodeWithText("Collapse").performClick()
        compose.onNodeWithContentDescription("Image 3 / 3").assertDoesNotExist()
    }

    @Test
    fun `incoming on a narrow layout with large text keeps the action below the cover`() {
        compose.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)) {
                    Box(Modifier.width(150.dp)) {
                        MessageImageGallery(images, outgoing = false, onOpenImage = {})
                    }
                }
            }
        }

        val first = compose.onNodeWithContentDescription("Image 1 / 3").fetchSemanticsNode().boundsInRoot
        val expand = compose.onNodeWithText("Show 3 photos")
        assertTrue(expand.fetchSemanticsNode().boundsInRoot.top >= first.bottom)
        expand.performClick()
        compose.onNodeWithContentDescription("Image 3 / 3").assertExists()
        compose.onNodeWithText("Collapse").assertExists()
    }

    @Test
    fun `history gallery scrolls to the final image and leaves collapse below the grid`() {
        val many = List(14) { images.first() }
        val opened = mutableListOf<Int>()
        compose.setContent {
            MaterialTheme {
                MuseMotion.WithAnimatorScale(0f) {
                    Box(Modifier.width(300.dp)) {
                        MessageImageGallery(many, outgoing = true, onOpenImage = { opened += it })
                    }
                }
            }
        }

        compose.onNodeWithText("Show 14 photos").performClick()
        compose.onNodeWithContentDescription("Image 14 / 14").assertDoesNotExist()
        compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex)).performScrollToIndex(13)
        val finalImage = compose.onNodeWithContentDescription("Image 14 / 14").assertIsDisplayed()
        val collapse = compose.onNodeWithText("Collapse").assertIsDisplayed()
        assertTrue(collapse.fetchSemanticsNode().boundsInRoot.top >= finalImage.fetchSemanticsNode().boundsInRoot.bottom)
        finalImage.performClick()
        compose.runOnIdle { assertEquals(listOf(13), opened) }
        collapse.performClick()
        compose.onNodeWithContentDescription("Image 14 / 14").assertDoesNotExist()
    }

    @Test
    fun `draft shows the first image and the compact grid keeps the last image and collapse reachable`() {
        var draft by mutableStateOf<List<String>>(emptyList())
        val opened = mutableListOf<Int>()
        compose.setContent {
            MaterialTheme {
                Column(Modifier.width(170.dp).height(210.dp)) {
                    PendingImagesShelf(
                        images = draft,
                        onPreview = { opened += it },
                        onRemove = { index -> draft = draft.filterIndexed { position, _ -> position != index } },
                        imagesAreDataUris = true,
                    )
                    Text("Editor")
                }
            }
        }

        val first = compose.onNodeWithContentDescription(compose.activity.getString(R.string.chat_pending_image_cd, 1))
        first.assertDoesNotExist()
        compose.runOnIdle { draft = listOf(images.first()) }
        val remove = compose.onNodeWithContentDescription(compose.activity.getString(R.string.chat_remove_image_cd))
        assertDistinctTouchTargets(first, remove)
        first.assertIsDisplayed().performTouchInput { click(center) }
        compose.runOnIdle { assertEquals(1, draft.size) }
        remove.performTouchInput { click(center) }
        first.assertDoesNotExist()

        compose.runOnIdle { draft = List(15) { images.first() } }
        val expand = compose.onNodeWithContentDescription("Show 15 photos")
        expand.performClick()
        compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex)).performScrollToIndex(14)
        val last = compose.onNodeWithContentDescription(compose.activity.getString(R.string.chat_pending_image_cd, 15))
        val collapse = compose.onNodeWithText("Collapse").assertIsDisplayed()
        assertTrue(collapse.fetchSemanticsNode().boundsInRoot.top >= last.fetchSemanticsNode().boundsInRoot.bottom)
        last.assertIsDisplayed().performTouchInput { click(center) }
        compose.runOnIdle { assertEquals(15, draft.size) }
        compose.onNodeWithText("Editor").assertIsDisplayed()
        compose.runOnIdle { assertEquals(listOf(0, 14), opened) }
        collapse.performClick()
        expand.assertIsDisplayed()
    }

    @Test
    fun `expanded regular draft previews the first of five only when the image is touched`() {
        var draft by mutableStateOf(List(5) { images.first() })
        val opened = mutableListOf<Int>()
        val removed = mutableListOf<Int>()
        compose.setContent {
            MaterialTheme {
                Column(Modifier.width(170.dp).height(222.dp)) {
                    PendingImagesShelf(
                        images = draft,
                        onPreview = { opened += it },
                        onRemove = { index ->
                            removed += index
                            draft = draft.filterIndexed { position, _ -> position != index }
                        },
                        imagesAreDataUris = true,
                    )
                    Text("Editor")
                }
            }
        }

        compose.onNodeWithContentDescription("Show 5 photos").performClick()
        val first = compose.onNodeWithContentDescription(compose.activity.getString(R.string.chat_pending_image_cd, 1))
        val remove = compose.onAllNodesWithContentDescription(compose.activity.getString(R.string.chat_remove_image_cd))[0]
        first.assertIsDisplayed().performTouchInput { click(center) }
        compose.runOnIdle {
            assertEquals(listOf(0), opened)
            assertTrue(removed.isEmpty())
            assertEquals(5, draft.size)
        }
        assertDistinctTouchTargets(first, remove)
        val previewBounds = first.fetchSemanticsNode().boundsInRoot
        val previewSize = with(compose.density) { MusePaddings.previewThumb.toPx() } - 1f
        assertTrue(previewBounds.width >= previewSize && previewBounds.height >= previewSize)
        remove.performTouchInput { click(center) }
        compose.runOnIdle {
            assertEquals(listOf(0), opened)
            assertEquals(listOf(0), removed)
            assertEquals(4, draft.size)
        }
    }

    @Test
    fun `short composer expands into a dialog and returns to its thumbnail row`() {
        var draft by mutableStateOf(images)
        val opened = mutableListOf<Int>()
        val removed = mutableListOf<Int>()
        compose.setContent {
            MaterialTheme {
                Column(Modifier.width(170.dp).height(135.dp)) {
                    PendingImagesShelf(
                        images = draft,
                        onPreview = { opened += it },
                        onRemove = { index ->
                            removed += index
                            draft = draft.filterIndexed { position, _ -> position != index }
                        },
                        imagesAreDataUris = true,
                    )
                    Text("Editor")
                }
            }
        }

        val expand = compose.onNodeWithContentDescription("Show 3 photos")
        expand.performClick()
        val inDialog = hasAnyAncestor(isDialog())
        val collapse = compose.onNode(hasText("Collapse") and inDialog)
        val last = compose.onNode(hasContentDescription(compose.activity.getString(R.string.chat_pending_image_cd, 3)) and inDialog)
        last.assertIsDisplayed()
        assertTrue(collapse.fetchSemanticsNode().boundsInRoot.top >= last.fetchSemanticsNode().boundsInRoot.bottom)

        val first = compose.onNode(hasContentDescription(compose.activity.getString(R.string.chat_pending_image_cd, 1)) and inDialog)
        val remove = compose.onAllNodes(hasContentDescription(compose.activity.getString(R.string.chat_remove_image_cd)) and inDialog)[0]
        assertDistinctTouchTargets(first, remove)
        first.performTouchInput { click(center) }
        collapse.assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(listOf(0), opened)
            assertTrue(removed.isEmpty())
        }

        expand.performClick()
        remove.performTouchInput { click(center) }
        compose.runOnIdle {
            assertEquals(listOf(0), opened)
            assertEquals(listOf(0), removed)
        }
        collapse.performClick()
        compose.onNodeWithText("Editor").assertIsDisplayed()
        compose.onNodeWithContentDescription("Show 2 photos").assertIsDisplayed()
    }

    private fun assertDistinctTouchTargets(preview: SemanticsNodeInteraction, remove: SemanticsNodeInteraction) {
        val previewBounds = preview.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val removeBounds = remove.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val minimum = with(compose.density) { MusePaddings.touchTarget.toPx() } - 1f
        assertTrue("Preview target is too small: $previewBounds", previewBounds.width >= minimum && previewBounds.height >= minimum)
        assertTrue("Remove target is too small: $removeBounds", removeBounds.width >= minimum && removeBounds.height >= minimum)
        assertTrue("Preview and removal overlap", previewBounds.right <= removeBounds.left || removeBounds.right <= previewBounds.left)
    }

    @Test
    fun `draft preview moves the selected image and stays on its new position`() {
        val first = images[0]
        val second = "$first\n"
        val third = "$first\n\n"
        var draft by mutableStateOf(listOf(first, second, third))
        compose.setContent {
            MaterialTheme {
                PendingImageOrderPreview(
                    images = draft,
                    initialIndex = 0,
                    onDismiss = {},
                    onMove = { expected, from, to ->
                        val next = expected.movePendingImage(from, to)
                        if (expected != draft || next == null) {
                            false
                        } else {
                            draft = next
                            true
                        }
                    },
                    imagesAreDataUris = true,
                )
            }
        }

        compose.onNodeWithText("Move earlier").assertIsNotEnabled()
        compose.onNodeWithText("Move later").performClick()
        compose.onNodeWithText("2 / 3").assertExists()
        compose.runOnIdle { assertEquals(listOf(second, first, third), draft) }
        compose.onNodeWithText("Move later").performClick()
        compose.onNodeWithText("3 / 3").assertExists()
        compose.onNodeWithText("Move later").assertIsNotEnabled()
        compose.runOnIdle { assertEquals(listOf(second, third, first), draft) }
    }
}
