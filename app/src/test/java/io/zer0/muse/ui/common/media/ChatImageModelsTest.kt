package io.zer0.muse.ui.common.media

import org.junit.Assert.assertEquals
import org.junit.Test

class ChatImageModelsTest {
    @Test
    fun `mixed history preserves qualified sources and recognizes bare JPEG before file paths`() {
        val jpeg = "/9j/4AAQSkZJRgABAQAAAQABAAD/"
        val data = "data:image/jpeg;base64,$jpeg"
        val paths = listOf(
            "/9j/fixtures/photo.jpg",
            "file:///pictures/photo.jpg",
            "content://pictures/history/1",
            "https://example.test/photo.jpg",
        )

        assertEquals(listOf(data, data) + paths, chatImageModels(listOf(jpeg, data) + paths))
        assertEquals(listOf(data) + paths, chatImageModels(emptyList(), listOf(jpeg) + paths))
        val png = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAAB"
        assertEquals("data:image/png;base64,$png", chatImageModels(listOf(png)).single())
        assertEquals(data, embeddedChatImageModel(jpeg))
        assertEquals(listOf(null, null, null, null), paths.map(::embeddedChatImageModel))
    }

    @Test
    fun `producing a gallery does not read the encoded pictures until accessed`() {
        val reads = mutableListOf<Int>()
        val encoded = object : AbstractList<String>() {
            override val size = 32

            override fun get(index: Int): String {
                reads += index
                return "photo$index"
            }
        }
        val models = chatImageModels(encoded, listOf("file:///first.jpg"))

        assertEquals(33, models.size)
        assertEquals("file:///first.jpg", models.first())
        assertEquals(emptyList<Int>(), reads)
        assertEquals("data:image/jpeg;base64,photo31", models.last())
        assertEquals(listOf(31), reads)
    }
}
