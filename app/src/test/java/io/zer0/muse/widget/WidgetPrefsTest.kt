package io.zer0.muse.widget

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * R-TEST-20: widget 偏好存取测试。
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [33])
class WidgetPrefsTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun `chat widget assistant round trips`() {
        WidgetAssistantSlot.CHAT.save(context, widgetId = 42, assistantId = "assistant-1")
        assertEquals("assistant-1", WidgetAssistantSlot.CHAT.read(context, widgetId = 42))
    }

    @Test
    fun `quick widget assistant round trips`() {
        WidgetAssistantSlot.QUICK.save(context, widgetId = 7, assistantId = "assistant-2")
        assertEquals("assistant-2", WidgetAssistantSlot.QUICK.read(context, widgetId = 7))
    }

    @Test
    fun `chat widget assistant defaults to default`() {
        assertEquals("default", WidgetAssistantSlot.CHAT.read(context, widgetId = 999))
    }

    @Test
    fun `quick widget assistant defaults to default`() {
        assertEquals("default", WidgetAssistantSlot.QUICK.read(context, widgetId = 999))
    }

    @Test
    fun `two chat widgets keep their own assistant`() {
        WidgetAssistantSlot.CHAT.save(context, widgetId = 1, assistantId = "assistant-a")
        WidgetAssistantSlot.CHAT.save(context, widgetId = 2, assistantId = "assistant-b")

        assertEquals("assistant-a", WidgetAssistantSlot.CHAT.read(context, widgetId = 1))
        assertEquals("assistant-b", WidgetAssistantSlot.CHAT.read(context, widgetId = 2))
    }

    @Test
    fun `chat and quick widgets do not share the same key space`() {
        WidgetAssistantSlot.CHAT.save(context, widgetId = 5, assistantId = "assistant-chat")

        assertEquals("default", WidgetAssistantSlot.QUICK.read(context, widgetId = 5))
    }
}
