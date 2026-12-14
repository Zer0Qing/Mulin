package io.zer0.muse.ui.chat

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.ui.geometry.Offset
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ChatImageAnnotationTest {
    @Test
    fun renderingFailureNeverWritesAReplacementDraft() = runBlocking {
        var wroteDraft = false
        val saved = renderAndSaveAnnotation(
            render = { error("Rendering failed") },
            saveCopy = {
                wroteDraft = true
                true
            },
        )
        assertFalse(saved)
        assertFalse(wroteDraft)
    }

    @Test
    fun annotatedCopyMarkerSurvivesDraftRoundTripAndRemainsDecodable() {
        val bitmap = Bitmap.createBitmap(80, 96, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
        val original = try {
            encodeChatImage(bitmap)
        } finally {
            bitmap.recycle()
        }
        val copy = renderAnnotation(original, listOf(listOf(Offset(0.1f, 0.5f), Offset(0.9f, 0.5f))), Color.RED)
        val restored = ChatInputDraft.decode(ChatInputDraft(imageRefs = listOf(original, copy)).encode())
        assertEquals(listOf(original, copy), restored.imageRefs)
        assertFalse(AnnotatedChatImage.isCopy(restored.imageRefs.first()))
        assertTrue(AnnotatedChatImage.isCopy(restored.imageRefs.last()))
        val decoded = decodeChatImageForEditing(copy)
        try {
            assertEquals(80, decoded.width)
            assertEquals(96, decoded.height)
            val stroke = decoded.getPixel(40, 48)
            assertTrue(Color.green(stroke) < Color.red(stroke))
        } finally {
            decoded.recycle()
        }
    }
}
