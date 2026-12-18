package io.zer0.muse.miniphone.ui.chat

import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatMenuPositionProviderTest {
    @Test
    fun tightWindowsGiveUpMarginsBeforeClippingTheActionAtEitherEdge() {
        val window = IntSize(320, 180)
        for (end in listOf(false, true)) {
            val provider = ChatMenuPositionProvider(end, gapPx = 4, marginPx = 12)
            for (anchor in listOf(IntRect(0, 0, 40, 24), IntRect(220, 150, 320, 180))) {
                for (extra in 0..32) {
                    val size = IntSize(window.width - extra, window.height - extra)
                    val offset = provider.calculatePosition(anchor, window, LayoutDirection.Ltr, size)
                    val inset = minOf(extra / 2, 12)
                    assertTrue(offset.x in inset..(extra - inset))
                    assertTrue(offset.y in inset..(extra - inset))
                }
            }
        }
    }
}
