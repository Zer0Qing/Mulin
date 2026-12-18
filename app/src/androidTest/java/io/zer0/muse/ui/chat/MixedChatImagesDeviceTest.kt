package io.zer0.muse.ui.chat

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.util.Base64
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.ai.core.UserBubblePart
import io.zer0.muse.R
import io.zer0.muse.data.session.FavoriteSourceLookup
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.ui.screen.FavoritesScreen
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
class MixedChatImagesDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val context get() = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun favoriteAndOriginalUserBubbleOpenTheSameBlueAndRedPictures() = withBluePhoto { blue ->
        val koin = GlobalContext.get()
        val db = koin.get<MuseDb>()
        val sessions = koin.get<SessionRepository>()
        val vm = koin.get<ChatViewModel>()
        val original = UUID.randomUUID().toString()
        val active = UUID.randomUUID().toString()
        val previous = vm.snapshot.currentSessionId
        val message = UIMessage(
            role = MessageRole.USER,
            content = "Blue and red favorite $original",
            favorite = true,
            imageUrls = listOf(blue),
            imageBase64List = listOf(inlinePhoto(android.graphics.Color.RED)),
        )
        var inFavorites by mutableStateOf(true)
        try {
            runBlocking {
                db.sessionDao().insert(SessionEntity(original, "Mixed picture source", 1, 1, ignoreMemory = true))
                db.sessionDao().insert(SessionEntity(active, "Mixed picture origin", 1, 1, ignoreMemory = true))
                sessions.appendMessage(original, message)
            }
            compose.setContent {
                MuseTheme {
                    if (inFavorites) {
                        FavoritesScreen(onBack = {}, viewModel = vm, onSourceOpened = { inFavorites = false })
                    } else {
                        ChatScreen(onOpenProviderSettings = {}, viewModel = vm)
                    }
                }
            }
            compose.runOnIdle { vm.switchSession(active) }
            compose.waitUntil(15_000) {
                effectiveChatSessionId(vm.snapshot) == active && !vm.snapshot.isSwitchingSession &&
                    vm.snapshot.favoriteMessages.any { it.id == message.id }
            }
            val source = runBlocking { vm.inspectFavoriteSource(message.id.toString()) }
            val address = (source as? FavoriteSourceLookup.Available)?.source
            assertEquals(original, address?.sessionId)
            assertEquals(message.id.toString(), address?.messageId)
            val stored = runBlocking { sessions.getMessageAsUiMessage(original, message.id.toString()) }
            assertEquals(message.imageUrls, stored?.imageUrls)
            assertEquals(message.imageBase64List, stored?.imageBase64List)

            compose.onNodeWithText(message.content).performClick()
            compose.onNode(hasContentDescription(label(R.string.action_more)) and hasAnyAncestor(isDialog())).performClick()
            compose.onNodeWithText(label(R.string.ux91_daily_view_image)).performScrollTo().performClick()
            assertColor(viewerPage(1, 2), Color.Blue)
            viewerPage(1, 2).performTouchInput { swipeLeft() }
            assertColor(viewerPage(2, 2), Color.Red)
            closeViewer()

            compose.onNode(hasText(label(R.string.quote_open_source)) and hasAnyAncestor(isDialog())).performClick()
            compose.waitUntil(15_000) {
                !inFavorites && effectiveChatSessionId(vm.snapshot) == original &&
                    vm.snapshot.highlightedMessageId == message.id.toString()
            }
            compose.onNodeWithText(message.content).assertIsDisplayed()
            assertBubbleGallery(Color.Blue, Color.Red)
        } finally {
            compose.runOnIdle {
                vm.cancelMessageLocation()
                previous?.let(vm::switchSession)
            }
            runBlocking {
                db.messageDao().deleteBySession(original)
                db.sessionDao().deleteById(original)
                db.sessionDao().deleteById(active)
            }
        }
    }

    @Test
    fun pureAssistantGalleryDoesNotDropInlinePictures() = withBluePhoto { blue ->
        showBubble(UIMessage(role = MessageRole.ASSISTANT, content = "", imageUrls = listOf(blue),
            imageBase64List = listOf(inlinePhoto(android.graphics.Color.RED))))
        assertBubbleGallery(Color.Blue, Color.Red)
    }

    @Test
    fun linkOnlyUserBubbleCanOpenItsPicture() = withBluePhoto { blue ->
        showBubble(UIMessage(role = MessageRole.USER, content = "", imageUrls = listOf(blue)))
        val thumbnail = compose.onNode(hasContentDescription(label(R.string.chat_user_image_cd)))
        assertColor(thumbnail, Color.Blue)
        thumbnail.performClick()
        assertColor(viewerPage(1, 1), Color.Blue)
    }

    @Test
    fun additionalLinkDoesNotMoveTheOtherSegmentPicture() = withBluePhoto { blue ->
        val first = "First segment"
        val second = "Second segment"
        showBubble(
            UIMessage(
                role = MessageRole.USER,
                content = "$first\n\n$second",
                imageUrls = listOf(blue),
                imageBase64List = listOf(inlinePhoto(android.graphics.Color.GREEN), inlinePhoto(android.graphics.Color.RED)),
                userBubbles = listOf(UserBubblePart(first, 1, 0), UserBubblePart(second, 1, 0)),
            ),
        )
        compose.onNodeWithText(first).assertIsDisplayed()
        compose.onNodeWithText(second).assertIsDisplayed()
        assertBubbleGallery(Color.Blue, Color.Green)
        val secondThumb = compose.onNode(hasContentDescription(label(R.string.chat_user_image_cd)))
        secondThumb.performScrollTo()
        assertColor(secondThumb, Color.Red)
        secondThumb.performClick()
        assertColor(viewerPage(1, 1), Color.Red)
    }

    private fun assertBubbleGallery(first: Color, second: Color) {
        val collapsed = compose.onNode(hasContentDescription(page(1, 2)))
        assertColor(collapsed, first)
        collapsed.performClick()
        assertColor(viewerPage(1, 2), first)
        closeViewer()

        compose.onNodeWithText(context.getString(R.string.chat_image_gallery_expand, 2)).performClick()
        val secondThumb = compose.onNode(hasContentDescription(page(2, 2)))
        assertColor(secondThumb, second)
        secondThumb.performClick()
        assertColor(viewerPage(2, 2), second)
        closeViewer()
        compose.onNodeWithText(label(R.string.chat_image_gallery_collapse)).performClick()
    }

    private fun assertColor(node: SemanticsNodeInteraction, expected: Color) {
        compose.waitUntil(8_000) {
            node.isDisplayed() && node.captureToImage().toPixelMap().let { pixels ->
                val actual = pixels[pixels.width / 2, pixels.height / 2]
                abs(actual.red - expected.red) < 0.08f && abs(actual.green - expected.green) < 0.08f &&
                    abs(actual.blue - expected.blue) < 0.08f
            }
        }
        node.assertIsDisplayed()
    }

    private fun showBubble(message: UIMessage) {
        compose.setContent {
            MuseTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    MessageBubble(
                        msg = message, isStreaming = false, isLastAssistant = false, isTranslating = false,
                        onEdit = null, onRegenerate = null, onQuote = {}, onTranslate = {},
                    )
                }
            }
        }
    }

    private fun viewerPage(index: Int, count: Int) =
        compose.onNode(hasContentDescription(page(index, count)) and hasAnyAncestor(isDialog()))

    private fun closeViewer() =
        compose.onNode(hasContentDescription(label(R.string.common_close)) and hasAnyAncestor(isDialog())).performClick()

    private fun page(index: Int, count: Int) = context.getString(R.string.chat_image_page_cd, index, count)
    private fun label(id: Int) = context.getString(id)

    private fun withBluePhoto(test: (String) -> Unit) {
        val local = File.createTempFile("mixed-chat-blue-", ".jpg", context.cacheDir)
        try {
            local.writeBytes(photo(android.graphics.Color.BLUE))
            test(Uri.fromFile(local).toString())
        } finally {
            local.delete()
        }
    }

    private fun inlinePhoto(color: Int) = Base64.encodeToString(photo(color), Base64.NO_WRAP)

    private fun photo(color: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        return try {
            bitmap.eraseColor(color)
            ByteArrayOutputStream().use { output ->
                check(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, output))
                output.toByteArray()
            }
        } finally {
            bitmap.recycle()
        }
    }
}
