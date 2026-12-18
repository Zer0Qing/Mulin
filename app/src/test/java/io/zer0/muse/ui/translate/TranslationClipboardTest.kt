package io.zer0.muse.ui.translate

import android.content.ClipboardManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class TranslationClipboardTest {
    @Test
    fun missingOrDeniedServiceCannotShowSuccess() {
        val context = mockk<Context>()
        every { context.getSystemService(Context.CLIPBOARD_SERVICE) } returns null
        assertFalse(writeTranslationClipboard(context, "sentence"))
        every { context.getSystemService(Context.CLIPBOARD_SERVICE) } throws SecurityException()
        assertFalse(writeTranslationClipboard(context, "sentence"))
    }

    @Test
    fun writingValidResultsIsObservable() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertTrue(writeTranslationClipboard(context, "source and translation"))
        val manager = requireNotNull(context.getSystemService(ClipboardManager::class.java))
        assertEquals("source and translation", manager.primaryClip?.getItemAt(0)?.text.toString())
        assertFalse(writeTranslationClipboard(context, " "))
        assertEquals("source and translation", manager.primaryClip?.getItemAt(0)?.text.toString())
    }
}
