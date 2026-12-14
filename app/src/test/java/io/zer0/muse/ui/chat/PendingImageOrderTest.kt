package io.zer0.muse.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PendingImageOrderTest {
    @Test
    fun `moves change only the neighboring slots and can be repeated`() {
        val providerOrder = listOf("2", "1", "4", "3")
        val corrected = providerOrder.movePendingImage(1, 0)?.movePendingImage(2, 3)

        assertEquals(listOf("1", "2", "3", "4"), corrected)
        assertEquals(listOf("2", "1", "4", "3"), providerOrder)
    }

    @Test
    fun `boundaries and identical images leave the order alone`() {
        val images = listOf("2", "2", "3")

        assertNull(images.movePendingImage(0, -1))
        assertNull(images.movePendingImage(2, 3))
        assertNull(images.movePendingImage(0, 2))
        assertNull(images.movePendingImage(0, 1))
    }
}
