package io.zer0.muse.ui.chat

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.R
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class ChatImageAnnotationDeviceTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun undoAndSaveKeepTheOriginalImageSeparate() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val canvas = context.getString(R.string.chat_annotation_title)
        val save = context.getString(R.string.chat_annotation_save_copy)
        val undo = context.getString(R.string.chat_annotation_undo)
        val bitmap = Bitmap.createBitmap(60, 60, Bitmap.Config.ARGB_8888)
        val original = try {
            encodeChatImage(bitmap)
        } finally {
            bitmap.recycle()
        }
        val saved = AtomicReference<String>()
        val attempts = java.util.concurrent.atomic.AtomicInteger()
        var closed = false

        compose.setContent {
            ChatImageAnnotationDialog(
                original,
                onSaveCopy = {
                    if (attempts.incrementAndGet() == 1) {
                        false
                    } else {
                        saved.set(it)
                        true
                    }
                },
                onClose = { closed = true },
            )
        }
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithContentDescription(canvas).fetchSemanticsNodes().isNotEmpty()
        }
        fun draw() {
            compose.onNodeWithContentDescription(canvas).performTouchInput {
                swipe(Offset(width * 0.25f, height * 0.5f), Offset(width * 0.75f, height * 0.5f))
            }
        }
        draw()
        compose.onNodeWithText(undo).performClick()
        compose.onNodeWithText(save).assertIsNotEnabled()
        draw()
        compose.onNodeWithText(save).performClick()
        compose.waitUntil(timeoutMillis = 5_000) { attempts.get() > 0 }
        compose.runOnIdle { assertFalse(closed) }
        compose.onNodeWithText(context.getString(R.string.chat_annotation_failed)).assertExists()
        compose.onNodeWithText(save).performClick()
        compose.waitUntil(timeoutMillis = 5_000) { saved.get() != null }
        compose.runOnIdle { assertTrue(closed) }

        assertTrue(AnnotatedChatImage.isCopy(saved.get()))
        assertFalse(AnnotatedChatImage.isCopy(original))
    }
}
