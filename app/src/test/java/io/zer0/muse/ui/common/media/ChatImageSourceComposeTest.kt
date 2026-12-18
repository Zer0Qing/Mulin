package io.zer0.muse.ui.common.media

import android.app.Application
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import io.zer0.common.AppJson
import io.zer0.muse.R
import io.zer0.muse.data.groupchat.GroupChatMessageEntity
import io.zer0.muse.data.session.MessageImageStore
import io.zer0.muse.perf.DataUriImageCache
import io.zer0.muse.ui.chat.SmartImage
import io.zer0.muse.ui.chat.encodeChatImage
import io.zer0.muse.ui.groupchat.GroupMessageImages
import io.zer0.muse.ui.theme.MuseMotion
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "en-rUS-w320dp-h640dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ChatImageSourceComposeTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @get:Rule
    val directory = TemporaryFolder()

    @Test
    fun `shared renderer loads bare JPEG sent directly as an image model`() {
        val raw = fixtureJpeg(seed = 0)
        val ready = AtomicReference<IntSize?>(null)
        val failed = AtomicBoolean(false)
        compose.setContent {
            MaterialTheme {
                SmartImage(
                    model = raw,
                    modifier = Modifier.size(96.dp),
                    contentDescription = "Legacy image",
                    onImageReady = { ready.set(it) },
                    onImageError = { failed.set(true) },
                )
            }
        }
        compose.waitUntil(5_000) { ready.get() != null || failed.get() }
        assertFalse(failed.get())
        assertEquals(IntSize(96, 72), ready.get())
        compose.onNodeWithContentDescription("Legacy image").assertIsDisplayed()
    }

    @Test
    fun `reopened five photo group gallery decodes and opens the first and last pictures`() {
        val original = (1..5).map(::fixtureJpeg)
        assertTrue(original.all { it.startsWith("/9j/") && it.length > 1024 })
        val storage = directory.newFolder("photos")
        val references = MessageImageStore(storage).toPersistable("photos", original.map { "data:image/jpeg;base64,$it" })
        assertTrue(references.all { it.startsWith("file://") })
        val legacy = MessageImageStore(storage).toBase64List(references)
        assertEquals(original, legacy)
        val message = GroupChatMessageEntity(
            id = "photos",
            chatId = "group",
            senderType = "user",
            senderId = "local",
            senderName = "Local",
            body = "",
            imageBase64Json = AppJson.encodeToString(ListSerializer(String.serializer()), legacy),
        )
        compose.setContent {
            MaterialTheme {
                MuseMotion.WithAnimatorScale(0f) {
                    Box(Modifier.width(300.dp)) {
                        GroupMessageImages(message, outgoing = true, enabled = true)
                    }
                }
            }
        }

        assertRendered(legacy[0])
        compose.onNodeWithContentDescription("Image 1 / 5").performClick()
        assertFullScreenImage("Image 1 / 5")
        compose.onNodeWithContentDescription(compose.activity.getString(R.string.common_close)).performClick()
        compose.onNodeWithText("Show 5 photos").performClick()
        compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex)).performScrollToIndex(4)
        assertRendered(legacy[4])
        compose.onNodeWithContentDescription("Image 5 / 5").performClick()
        assertFullScreenImage("Image 5 / 5")
    }

    private fun assertRendered(raw: String) {
        val key = DataUriImageCache.keyOf("data:image/jpeg;base64,$raw")
        compose.waitUntil(5_000) { DataUriImageCache.get(key) != null }
        val decoded = checkNotNull(DataUriImageCache.get(key))
        assertEquals(96, decoded.width)
        assertEquals(72, decoded.height)
    }

    private fun assertFullScreenImage(label: String) {
        val preview = hasContentDescription(label) and hasAnyAncestor(isDialog())
        compose.waitUntil(5_000) { compose.onAllNodes(preview).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(preview).assertIsDisplayed()
        compose.onNodeWithText(compose.activity.getString(R.string.image_preview_load_failed)).assertDoesNotExist()
    }

    private fun fixtureJpeg(seed: Int): String {
        val random = Random(seed)
        val pixels = IntArray(96 * 72) { random.nextInt() or (0xff shl 24) }
        val bitmap = Bitmap.createBitmap(pixels, 96, 72, Bitmap.Config.ARGB_8888)
        return try {
            encodeChatImage(bitmap)
        } finally {
            bitmap.recycle()
        }
    }
}
