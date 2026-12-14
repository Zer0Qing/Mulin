package io.zer0.muse.data.sticker

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import io.zer0.common.Result
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * 表情包管理操作（表情包重做 P4）。
 *
 * 这些操作同时改清单与文件系统，所以每条断言都**两边都看**：
 * "清单说挪走了、文件还在原处"正是这类改动最容易留下的鬼状态，
 * 用户看到的是图在两个包里都出现、或者点开是空白。
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [33])
class StickerLibraryManagementTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val repository = StickerLibraryRepository(context)
    private lateinit var workDir: File

    private val stickersRoot get() = File(context.filesDir, "stickers")

    @Before
    fun setUp() = runTest {
        repository.clearAll()
        workDir = kotlin.io.path.createTempDirectory("muse-sticker-mgmt").toFile()
    }

    @After
    fun tearDown() = runTest {
        repository.clearAll()
        workDir.deleteRecursively()
    }

    /**
     * 一张"图片"。
     *
     * 头部用真的 PNG 魔数：生产代码现在按字节判类型（文件名在部分入口拿不到），
     * 夹具再写一堆随机字节就会被正确地挡掉 —— 那不是我们要测的东西。
     * 后面的负载故意不是可解码的 PNG：尺寸解不出时应按"中性方图"收下，这条也要被覆盖。
     */
    private fun imageFile(name: String, seed: Int): File = File(workDir, name).apply {
        val magic = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        writeBytes(magic + ByteArray(128) { (it + seed).toByte() })
    }

    /** 往某个包里放两张图；断言"批量添加本身是好的"，后面的用例才有干净起点。 */
    private suspend fun seedPack(category: String) {
        val result = repository.importImages(
            listOf(Uri.fromFile(imageFile("a.png", 1)), Uri.fromFile(imageFile("b.png", 2))),
            category,
        )
        assertTrue("批量添加应成功: $result", result.isSuccess)
        assertEquals(2, result.getOrNull())
    }

    @Test
    fun `batch add puts files under the chosen pack`() = runTest {
        seedPack("猫猫")

        val items = repository.listStickers()
        assertEquals(2, items.size)
        items.forEach { item ->
            assertEquals("猫猫", item.category)
            assertTrue("文件要真的落盘: ${item.relativePath}", File(context.filesDir, item.relativePath).isFile)
        }
    }

    @Test
    fun `non-images are skipped instead of aborting the batch`() = runTest {
        val txt = File(workDir, "notes.txt").apply { writeText("hello") }

        val result = repository.importImages(listOf(Uri.fromFile(txt), Uri.fromFile(imageFile("c.png", 3))), "杂项")

        assertTrue(result.isSuccess)
        assertEquals("只有图片被收下", 1, repository.listStickers().size)
    }

    @Test
    fun `a batch with nothing usable says so rather than importing zero`() = runTest {
        val txt = File(workDir, "notes.txt").apply { writeText("hello") }

        val result = repository.importImages(listOf(Uri.fromFile(txt)), "杂项")

        assertTrue("全被跳过时要失败并说明: $result", result is Result.Error)
        assertTrue(
            "原因要写清跳过了几个",
            (result as Result.Error).message.contains("跳过"),
        )
        assertEquals(0, repository.listStickers().size)
    }

    @Test
    fun `renaming a pack moves the files and leaves no copy behind`() = runTest {
        seedPack("猫猫")

        val result = repository.renameCategory("猫猫", "柴犬")

        assertTrue("改名应成功: $result", result.isSuccess)
        val items = repository.listStickers("柴犬")
        assertEquals(2, items.size)
        items.forEach { assertTrue("新位置要有文件", File(context.filesDir, it.relativePath).isFile) }
        assertFalse("旧目录应该已经不在了", File(stickersRoot, "猫猫").exists())
        assertEquals(0, repository.listStickers("猫猫").size)
    }

    @Test
    fun `renaming onto an existing pack name is refused not silently merged`() = runTest {
        seedPack("猫猫")
        repository.importImages(listOf(Uri.fromFile(imageFile("d.png", 4))), "柴犬")

        val result = repository.renameCategory("猫猫", "柴犬")

        assertTrue("撞名要拒绝: $result", result is Result.Error)
        assertEquals("两个包都该还在", 2, repository.listCategories().size)
        assertEquals(2, repository.listStickers("猫猫").size)
    }

    @Test
    fun `moving one sticker rewrites both manifest and file location`() = runTest {
        seedPack("猫猫")
        val moving = repository.listStickers("猫猫").first()

        assertTrue(repository.moveSticker(moving.id, "备用"))

        val moved = repository.listStickers().first { it.id == moving.id }
        assertEquals("备用", moved.category)
        assertTrue("新位置要有文件", File(context.filesDir, moved.relativePath).isFile)
        assertFalse("旧位置不能再有文件", File(stickersRoot, "猫猫/" + moving.fileName).exists())
        assertEquals("旧包还剩一张", 1, repository.listStickers("猫猫").size)
    }

    @Test
    fun `moving into the same pack is refused`() = runTest {
        seedPack("猫猫")
        val item = repository.listStickers("猫猫").first()

        assertFalse(repository.moveSticker(item.id, "猫猫"))
        assertEquals(2, repository.listStickers("猫猫").size)
    }

    @Test
    fun `caption is trimmed capped and can be cleared`() = runTest {
        seedPack("猫猫")
        val item = repository.listStickers("猫猫").first()
        // 局部 suspend 函数不被允许，用挂起 lambda 读当前配文
        val captionOf: suspend () -> String? = {
            repository.listStickers().first { it.id == item.id }.caption
        }

        assertTrue(repository.setCaption(item.id, "  小猫歪头  "))
        assertEquals("小猫歪头", captionOf())

        assertTrue(repository.setCaption(item.id, "字".repeat(500)))
        assertEquals("配文有上限", 200, captionOf()!!.length)

        assertTrue(repository.setCaption(item.id, "   "))
        assertNull("全是空白等于没有配文", captionOf())
    }

    @Test
    fun `unknown ids are reported instead of pretending success`() = runTest {
        seedPack("猫猫")

        assertFalse(repository.moveSticker("no-such-id", "备用"))
        assertFalse(repository.setCaption("no-such-id", "x"))
        val renamed = repository.renameCategory("没有这个包", "别的")
        assertTrue("不存在的包要直说: $renamed", renamed is Result.Error)
        assertTrue(
            (renamed as Result.Error).message.contains("没有找到"),
        )
    }

    @Test
    fun `listing follows order, not file name`() = runTest {
        // 这条刻意不依赖文件名（Robolectric 拿不到 DISPLAY_NAME，名字是合成出来的）：
        // 先用 move 造出"order 与文件名字典序相反"的状态，再看列表跟谁走
        repository.importImages(
            listOf(
                Uri.fromFile(imageFile("p1.png", 1)),
                Uri.fromFile(imageFile("p2.png", 2)),
                Uri.fromFile(imageFile("p3.png", 3)),
            ),
            "顺序",
        )
        val inserted = repository.listStickers("顺序")
        val moved = inserted.last()

        assertTrue(repository.moveStickerInCategory(moved.id, -2))

        val after = repository.listStickers("顺序")
        assertEquals("最后加的现在排最前", moved.id, after.first().id)
        val names = after.map { it.fileName }
        assertTrue("列表没有退回文件名字典序: $names", names != names.sorted())
        assertEquals(listOf(0, 1, 2), after.map { it.order })
    }

    @Test
    fun `a second batch continues the numbering instead of restarting`() = runTest {
        repository.importImages(listOf(Uri.fromFile(imageFile("m1.png", 1))), "顺序")
        repository.importImages(listOf(Uri.fromFile(imageFile("m2.png", 2))), "顺序")
        repository.importImages(listOf(Uri.fromFile(imageFile("m3.png", 3))), "顺序")

        assertEquals(listOf(0, 1, 2), repository.listStickers("顺序").map { it.order })
    }

    @Test
    fun `move within the pack rewrites the whole numbering`() = runTest {
        repository.importImages(
            listOf(
                Uri.fromFile(imageFile("p1.png", 1)),
                Uri.fromFile(imageFile("p2.png", 2)),
                Uri.fromFile(imageFile("p3.png", 3)),
            ),
            "顺序",
        )
        val last = repository.listStickers("顺序").last()

        assertTrue(repository.moveStickerInCategory(last.id, -2))

        val after = repository.listStickers("顺序")
        assertEquals("移到了最前", last.id, after.first().id)
        assertEquals("序号重编成连续值", listOf(0, 1, 2), after.map { it.order })
    }

    @Test
    fun `moving past the edges is refused and changes nothing`() = runTest {
        repository.importImages(
            listOf(Uri.fromFile(imageFile("e1.png", 1)), Uri.fromFile(imageFile("e2.png", 2))),
            "顺序",
        )
        val first = repository.listStickers("顺序").first()

        assertTrue("已经在最前还往前移要返回 false", !repository.moveStickerInCategory(first.id, -1))
        assertEquals(listOf(0, 1), repository.listStickers("顺序").map { it.order })
        assertTrue("未知 id 要返回 false", !repository.moveStickerInCategory("nope", 1))
    }

    @Test
    fun `moving across packs keeps each pack numbering tight`() = runTest {
        repository.importImages(
            listOf(Uri.fromFile(imageFile("x1.png", 1)), Uri.fromFile(imageFile("x2.png", 2))),
            "甲包",
        )
        val mover = repository.listStickers("甲包").last()

        assertTrue(repository.moveSticker(mover.id, "乙包"))

        assertEquals("原包重排后仍是连续序号", listOf(0), repository.listStickers("甲包").map { it.order })
        assertEquals("新包从 0 起排", listOf(0), repository.listStickers("乙包").map { it.order })
    }

    @Test
    fun previewAndDeletionLabelsFormatInEveryTranslatedStickerLocale() {
        val packLabels = mapOf(
            "zh" to "个表情包",
            "en" to "packs",
            "ja" to "スタンプパック",
            "es" to "paquetes",
            "ko" to "스티커 팩",
            "pt-BR" to "pacotes",
            "ru" to "наборов",
        )
        for ((tag, pack) in packLabels) {
            val config = android.content.res.Configuration(context.resources.configuration)
            config.setLocale(java.util.Locale.forLanguageTag(tag))
            val localized = context.createConfigurationContext(config)
            val preview = localized.getString(io.zer0.muse.R.string.settings_sticker_review_hint, "sample")
            assertTrue(tag, preview.contains("sample"))
            listOf(
                io.zer0.muse.R.string.settings_sticker_batch_confirm_content,
                io.zer0.muse.R.string.settings_sticker_cleared_toast,
                io.zer0.muse.R.string.settings_sticker_deleted_toast,
            ).forEach { id ->
                val text = localized.getString(id, 2)
                assertTrue(tag, text.contains("2"))
                assertFalse(tag, text.contains(pack))
            }
        }
    }

    @Test
    fun unreadableManifestRejectsBothImportPathsWithoutChangingTheLibrary() = runTest {
        seedPack("old")
        val originals = repository.listStickers().map(repository::fileOf)
        val manifest = File(stickersRoot, "manifest.json")
        val valid = manifest.readBytes()
        val broken = "[{"
        try {
            manifest.writeText(broken)
            val uri = Uri.fromFile(imageFile("next.png", 4))
            assertTrue(repository.importImage(uri, "next.png").isError)
            assertTrue(repository.importImages(listOf(uri), "old").isError)
            assertEquals(0, repository.clearAll())
            assertEquals(broken, manifest.readText())
            assertEquals(originals.toSet(), stickersRoot.walk().filter { it.extension == "png" }.toSet())
        } finally {
            manifest.writeBytes(valid)
        }
    }

    @Test
    fun failedSecondCopyKeepsTheFirstImageAndOriginalManifest() = runTest {
        seedPack("source")
        val items = repository.listStickers()
        val manifest = File(stickersRoot, "manifest.json")
        val original = manifest.readText()
        assertTrue(repository.fileOf(items.last()).delete())
        assertTrue(repository.renameCategory("source", "other").isError)
        assertTrue(repository.fileOf(items.first()).isFile)
        assertEquals(original, manifest.readText())
        assertFalse(File(stickersRoot, "other").exists())
        assertFalse(repository.editSticker(items.last().id, "changed", "other"))
        assertEquals(original, manifest.readText())
    }

    @Test
    fun normalizedNamesMatchTheStoredCategoryAndEditsAreAtomic() = runTest {
        seedPack("old")
        val sticker = repository.listStickers().first()
        assertTrue(repository.renameCategory("old", "   ").isError)
        assertFalse(repository.editSticker(sticker.id, "changed", "old."))
        assertNull(repository.listStickers().first().caption)
        val longName = "a".repeat(39) + "🌲"
        assertEquals("a".repeat(39), repository.safeCategoryName(longName))
        assertTrue(repository.renameCategory("old", longName).isSuccess)
        assertEquals(listOf(repository.safeCategoryName(longName)), repository.listCategories())
        assertTrue(repository.editSticker(sticker.id, "changed", "new"))
        assertEquals("changed", repository.listStickers("new").single().caption)
    }

    @Test
    fun failedDeletesRemainVisibleAndRetryableAcrossSingleBatchAndClear() = runTest {
        seedPack("keep")
        val items = repository.listStickers()
        val blocked = repository.fileOf(items.first())
        val bytes = blocked.readBytes()
        assertTrue(blocked.delete())
        assertTrue(blocked.mkdir())
        val marker = File(blocked, "marker").apply { writeText("keep") }
        try {
            assertFalse(repository.deleteSticker(items.first().id))
            assertEquals(1, repository.deleteStickers(items.map { it.id }.toSet()))
            assertEquals(0, repository.deleteCategory("keep"))
            assertEquals(StickerLibraryRepository.Deletion(0, 1), repository.clearWithResult())
            assertEquals(items.first(), repository.listStickers().single())
            assertTrue(marker.isFile)
        } finally {
            marker.delete()
            blocked.delete()
            blocked.writeBytes(bytes)
        }
        assertTrue(repository.deleteSticker(items.first().id))
        assertTrue(repository.listStickers().isEmpty())
    }

    @Test
    fun singleAndGalleryImportsRejectEmptyAndDisguisedFilesAndKeepValidItems() = runTest {
        val empty = Uri.fromFile(File(workDir, "empty.png").apply { createNewFile() })
        val invalid = Uri.fromFile(File(workDir, "fake.png").apply { writeText("invalid") })
        val good = Uri.fromFile(imageFile("good.png", 1))
        assertTrue(repository.importImage(empty, "empty.png").isError)
        assertTrue(repository.importImage(invalid, "fake.png").isError)
        assertTrue(repository.importImages(listOf(empty, invalid)).isError)
        assertTrue(repository.listStickers().isEmpty())
        assertEquals(1, repository.importImage(good, "good.png").getOrThrow())
        repeat(3) {
            assertEquals(1, repository.importImages(listOf(empty, good, invalid)).getOrThrow())
        }
        assertEquals(4, repository.listStickers().size)
        assertTrue(repository.listStickers().all { repository.fileOf(it).length() > 0 })
        assertTrue(stickersRoot.listFiles().orEmpty().none { it.name.startsWith(".staging_") })
    }
}
