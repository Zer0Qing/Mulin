package io.zer0.muse.ui.media

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** H57：离线副本标时间/来源/可操作范围，损坏只影响该项，换账号或撤权后不可见。 */
class OfflineCopyStoreTest {

    private val now = 1_750_000_000_000L

    private fun dir(): File =
        File(System.getProperty("java.io.tmpdir"), "offline-copy-test-${System.nanoTime()}").apply { mkdirs() }

    @Test
    fun `saved copy reports version time source and actions`() {
        val dir = dir()
        val bytes = "hello offline".toByteArray()

        val meta = OfflineCopyStore.save(
            dir = dir,
            key = "media-1",
            version = "v3",
            source = "session/msg-1",
            ownerId = "account-a",
            bytes = bytes,
            actions = listOf(OfflineCopyAction.VIEW, OfflineCopyAction.SHARE),
            cachedAt = now,
        )

        assertNotNull(meta)
        val state = OfflineCopyStore.read(dir, "media-1", ownerId = "account-a")
        val ready = state as OfflineCopyState.Ready
        assertArrayEquals(bytes, ready.bytes)
        assertEquals(now, ready.meta.cachedAt)
        assertEquals("v3", ready.meta.version)
        assertEquals("session/msg-1", ready.meta.source)
        assertTrue(OfflineCopyAction.SHARE in ready.meta.actions)
    }

    @Test
    fun `another account or revoked source cannot see the old copy`() {
        val dir = dir()
        OfflineCopyStore.save(dir, "media-1", "v1", "site/abc", "account-a", byteArrayOf(1, 2, 3))

        assertEquals(
            OfflineCopyState.Unavailable(OfflineCopyUnavailable.OWNER_CHANGED),
            OfflineCopyStore.read(dir, "media-1", ownerId = "account-b"),
        )
        assertEquals(
            OfflineCopyState.Unavailable(OfflineCopyUnavailable.REVOKED),
            OfflineCopyStore.read(dir, "media-1", ownerId = "account-a", revokedSources = setOf("site/abc")),
        )
    }

    @Test
    fun `a corrupted copy is isolated to its own item and can be refetched`() {
        val dir = dir()
        OfflineCopyStore.save(dir, "good", "v1", "src/1", "account-a", "完整副本".toByteArray())
        val brokenMeta = OfflineCopyStore.save(dir, "broken", "v1", "src/2", "account-a", "会被截断".toByteArray())
        assertNotNull(brokenMeta)

        // 模拟写到半个文件：把内容文件截断
        val brokenBytes = "会被截断".toByteArray()
        val contentFile = dir.listFiles().orEmpty().first { file ->
            file.isFile && file.name.endsWith(".bin") && file.readBytes().contentEquals(brokenBytes)
        }
        contentFile.writeBytes(contentFile.readBytes().copyOf(2))

        assertEquals(
            OfflineCopyState.Unavailable(OfflineCopyUnavailable.CORRUPT),
            OfflineCopyStore.read(dir, "broken", ownerId = "account-a"),
        )
        val good = OfflineCopyStore.read(dir, "good", ownerId = "account-a")
        assertTrue("只坏掉的那一项失效，其它副本仍在", good is OfflineCopyState.Ready)

        OfflineCopyStore.invalidate(dir, "broken")
        assertEquals(
            OfflineCopyState.Unavailable(OfflineCopyUnavailable.NOT_CACHED),
            OfflineCopyStore.read(dir, "broken", ownerId = "account-a"),
        )
        assertTrue(OfflineCopyStore.read(dir, "good", ownerId = "account-a") is OfflineCopyState.Ready)
    }
}
