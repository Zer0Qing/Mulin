package io.zer0.muse.ui

import io.zer0.muse.ui.chat.MessageBubbleRole
import io.zer0.muse.ui.chat.messageBubbleLayout
import org.junit.Assert.assertEquals
import org.junit.Test

class MessageBubbleLayoutTest {

    @Test
    fun assistant_content_layer_reserves_a_reading_margin_without_an_opaque_outer_surface() {
        val layout = messageBubbleLayout(MessageBubbleRole.ASSISTANT)

        assertEquals(0.88f, layout.widthFraction)
        assertEquals(false, layout.hasOpaqueOuterSurface)
    }

    @Test
    fun user_content_keeps_its_bubble_surface() {
        val layout = messageBubbleLayout(MessageBubbleRole.USER)

        assertEquals(0.80f, layout.widthFraction)
        assertEquals(true, layout.hasOpaqueOuterSurface)
    }
}
