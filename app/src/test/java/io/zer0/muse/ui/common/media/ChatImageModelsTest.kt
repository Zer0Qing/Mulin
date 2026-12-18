package io.zer0.muse.ui.common.media

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ChatImageModelsTest {
    @get:Rule val directory = TemporaryFolder()

    @Test
    fun mixedColumnsKeepLinksFirstAndOnlyRemoveMatchingInlineRepresentations() {
        val raw = "/9j/4AAQSkZJRgABAQAAAQABAAD/"
        val wrapped = "data:image/jpeg;base64," + raw.chunked(12).joinToString("\r\n")
        val second = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAAB"
        val file = "file:///pictures/blue.jpg"
        val models = mergedChatImageModels(listOf(raw, second, "/pictures/blue.jpg"), listOf(file, wrapped))
        assertEquals(listOf(file, wrapped, "data:image/png;base64,$second"), models)
        assertEquals(listOf(file), mergedChatImageModels(emptyList(), listOf(file)))
        assertEquals(listOf(file, wrapped, "data:image/jpeg;base64,$raw"),
            mergedChatImageModels(listOf(raw, raw), listOf(file, wrapped)))
        assertEquals(
            listOf(file, "data:image/jpeg;base64,$raw"),
            mergedChatImageModels(listOf(raw), listOf(file), listOf(wrapped, file)),
        )
        assertEquals(listOf("data:image/jpeg;base64,$raw"),
            mergedChatImageModels(listOf(raw.chunked(12).joinToString("\n")), listOf("data:image/jpeg;base64,$raw")))
    }

    @Test
    fun userLinksAndNewSupplementsStayOnTheExistingLocalImagePaths() {
        val files = directory.newFolder("files")
        val cache = directory.newFolder("cache")
        val store = files.resolve("muse_images").apply { mkdir() }
        fun fileUri(file: File) = file.toURI().toASCIIString().replaceFirst("file:/", "file:///")
        val local = fileUri(cache.resolve("blue photo.jpg"))
        val managed = fileUri(store.resolve("old.bin"))
        val remote = "https://example.test/never-request"
        val outside = fileUri(files.resolve("outside.jpg"))
        val traversal = fileUri(cache.resolve("../files/outside.jpg"))
        val privateValue = fileUri(cache.resolve("value.txt"))
        val embedded = "data:image/png;base64,iVBORw0KGgo"
        val inputs = listOf(remote, outside, traversal, privateValue, "content://other/file", local, managed, embedded)
        assertEquals(
            listOf("", "", "", "", "", local, managed, embedded),
            localChatImageSlots(inputs, files, cache),
        )
        assertEquals(listOf(local, managed, embedded, "iVBORw0KGgo"), localChatImageSupplements(inputs + "iVBORw0KGgo", files, cache))
    }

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
