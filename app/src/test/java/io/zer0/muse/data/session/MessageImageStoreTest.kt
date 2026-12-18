package io.zer0.muse.data.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.Base64

/**
 * R-DB-04: MessageImageStore base64 落盘与 LRU 缓存测试。
 */
class MessageImageStoreTest {

    @Test
    fun `long base64 persists to file and reads back`() {
        val dir = Files.createTempDirectory("muse-image-store").toFile()
        val store = MessageImageStore(dir)
        val encoded = Base64.getEncoder().encodeToString(ByteArray(1024) { 1 })

        val persistable = store.toPersistable("m1", listOf(encoded))
        assertEquals(1, persistable.size)
        assertTrue(persistable[0].startsWith("file://"))
        assertEquals(listOf(encoded), store.toBase64List(persistable))
    }

    @Test
    fun `short base64 stays inline`() {
        val dir = Files.createTempDirectory("muse-image-short").toFile()
        val store = MessageImageStore(dir)
        val persistable = store.toPersistable("m2", listOf("abc"))
        assertEquals(listOf("abc"), persistable)
        assertEquals(listOf("abc"), store.toBase64List(persistable))
    }

    @Test
    fun `lru cache serves after file deleted`() {
        val dir = Files.createTempDirectory("muse-image-cache").toFile()
        val store = MessageImageStore(dir)
        val encoded = Base64.getEncoder().encodeToString(ByteArray(1024) { 2 })
        val persistable = store.toPersistable("m3", listOf(encoded))

        assertEquals(listOf(encoded), store.toBase64List(persistable))
        val path = persistable[0].removePrefix("file://")
        assertTrue(File(path).delete())
        assertEquals(listOf(encoded), store.toBase64List(persistable))
    }

    @Test
    fun `request read respects size and refuses missing and foreign references`() {
        val dir = Files.createTempDirectory("muse-image-request").toFile()
        val store = MessageImageStore(dir)
        val encoded = Base64.getEncoder().encodeToString(ByteArray(1024) { 5 })
        val stored = store.toPersistable("request", listOf(encoded)).single()
        val foreign = Files.createTempFile("foreign-image", ".bin").toFile().apply { writeBytes(ByteArray(1024)) }

        assertEquals(encoded, store.readImageForRequest(stored, encoded.length))
        assertEquals("", store.readImageForRequest(stored, encoded.length - 1))
        assertEquals("", store.readImageForRequest("file://" + foreign.absolutePath, encoded.length))
        assertTrue(File(stored.removePrefix("file://")).delete())
        assertEquals("", store.readImageForRequest(stored, encoded.length))
    }

    @Test
    fun `missing file returns empty string`() {
        val dir = Files.createTempDirectory("muse-image-missing").toFile()
        val store = MessageImageStore(dir)
        assertEquals(listOf(""), store.toBase64List(listOf("file:///nonexistent/image.bin")))
    }

    @Test
    fun `restore cleanup removes only preexisting files no longer referenced`() {
        val dir = Files.createTempDirectory("muse-image-restore-cleanup").toFile()
        val store = MessageImageStore(dir)
        val encodedA = Base64.getEncoder().encodeToString(ByteArray(1024) { 3 })
        val encodedB = Base64.getEncoder().encodeToString(ByteArray(1024) { 4 })
        val encodedC = Base64.getEncoder().encodeToString(ByteArray(1024) { 5 })
        val keep = store.toPersistable("keep", listOf(encodedA)).single()
        val remove = store.toPersistable("remove", listOf(encodedB)).single()
        val snapshot = store.snapshotStoredFilePaths()
        val addedAfterSnapshot = store.toPersistable("new", listOf(encodedC)).single()

        store.deleteSnapshotFilesNotReferenced(snapshot, setOf(keep))

        assertTrue(File(keep.removePrefix("file://")).exists())
        assertTrue(!File(remove.removePrefix("file://")).exists())
        assertTrue(File(addedAfterSnapshot.removePrefix("file://")).exists())
    }

    @Test
    fun `cleanup preserves a file referenced through a different path to the same directory`() {
        val dir = Files.createTempDirectory("muse-image-alias").toFile()
        val nested = File(dir, "nested").apply { mkdir() }
        val store = MessageImageStore(dir)
        val encoded = Base64.getEncoder().encodeToString(ByteArray(1024) { 7 })
        val image = File(store.toPersistable("original", listOf(encoded)).single().removePrefix("file://"))
        val alias = "file://${File(nested, "../${image.name}").absolutePath}"

        store.deleteSnapshotFilesNotReferenced(store.storedFilePathsForMessages(setOf("original")), setOf(alias))

        assertTrue(image.isFile)
    }
}
