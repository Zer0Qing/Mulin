package io.zer0.muse.ui.theme

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.zer0.common.AppJson
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 气泡皮肤存储(DataStore)测试。
 *
 * 遵循既有 Store 测试约定:单个测试方法内"先读默认值再写入",
 * 避免 DataStore 文件在测试方法间互相污染。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class BubbleSkinStoreTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private val validStyle = BubbleRoleStyle(
        surfaceArgb = 0xFF1B2A38L,
        contentArgb = 0xFFF2F7FBL,
        radiusDp = 16f,
    )

    private fun skin(id: String, style: BubbleRoleStyle = validStyle): BubbleSkin = BubbleSkin(
        id = id,
        name = "Skin $id",
        light = mapOf(BubbleRole.USER to style, BubbleRole.ASSISTANT to style),
        dark = mapOf(BubbleRole.USER to style, BubbleRole.ASSISTANT to style),
    )

    @Test
    fun bubbleSkinStore_defaultsThenPersistsSelectionImportAndDelete() = runBlocking {
        val store = BubbleSkinStore(context)

        // 默认:没有自定义皮肤、选中内置 default → selectedSkinFlow 为 null,
        // 调用方传 null 即保持改造前的渲染路径。
        assertEquals(BubbleSkinCatalog.DEFAULT_SKIN_ID, store.selectedSkinIdFlow.first())
        assertTrue(store.customSkinsFlow.first().isEmpty())
        assertNull(store.selectedSkinFlow.first())

        // 保存合法皮肤并选中
        assertTrue(store.upsertSkin(skin("store-skin")))
        store.saveSelectedSkinId("store-skin")
        assertEquals("store-skin", store.selectedSkinFlow.first()?.id)
        assertEquals(1, store.customSkinsFlow.first().size)

        // 非法皮肤(对比度不足)写入被拒,现有列表/选中不变
        assertFalse(store.upsertSkin(skin("bad-skin", validStyle.copy(contentArgb = 0xFFDDDDDDL, surfaceArgb = 0xFFEEEEEE))))
        assertNull(store.selectedSkinFlow.first()?.takeIf { it.id == "bad-skin" })
        assertEquals(1, store.customSkinsFlow.first().size)

        // 导入非法内容不改变任何状态
        assertNull(store.importSkin("{ not json"))
        assertEquals(1, store.customSkinsFlow.first().size)

        // 导入合法 JSON 后可通过 id 选中
        val imported = store.importSkin(
            AppJson.encodeToString(BubbleSkin.serializer(), skin("imported-skin")),
        )
        assertEquals("imported-skin", imported?.id)
        store.saveSelectedSkinId("imported-skin")
        assertEquals("imported-skin", store.selectedSkinFlow.first()?.id)
        assertEquals(2, store.customSkinsFlow.first().size)

        // 删除当前选中皮肤 → 选中 id 清空并回退内置 default(null 皮肤)
        store.deleteSkin("imported-skin")
        assertEquals(BubbleSkinCatalog.DEFAULT_SKIN_ID, store.selectedSkinIdFlow.first())
        assertNull(store.selectedSkinFlow.first())
        assertEquals(1, store.customSkinsFlow.first().size)

        // 未选中自定义皮肤时再一次写内置 id 仍为默认行为
        store.saveSelectedSkinId(BubbleSkinCatalog.DEFAULT_SKIN_ID)
        assertNull(store.selectedSkinFlow.first())
        store.deleteSkin("store-skin")
    }

    @Test
    fun importSeparatesConflictingStylesAndDoesNotRestoreAStaleSelection() = runBlocking {
        val store = BubbleSkinStore(context)
        val first = skin("first-skin")
        val missing = skin("missing-skin")
        val changed = first.copy(name = "Changed", light = mapOf(BubbleRole.USER to validStyle.copy(fontScale = 1.25f)))
        try {
            store.saveSelectedSkinId(missing.id)
            assertEquals(BubbleSkinImportResult.Saved(missing, false), store.confirmImport(missing, select = false))
            assertNull(store.libraryFlow.first().selectedSkin)

            assertEquals(BubbleSkinImportResult.Saved(first, false), store.confirmImport(first, select = true))
            val result = store.confirmImport(changed, select = false)
            require(result is BubbleSkinImportResult.Saved)
            assertNotEquals(first.id, result.skin.id)
            assertEquals(first, store.libraryFlow.first().selectedSkin)

            val reopened = BubbleSkinStore(context)
            assertEquals(BubbleSkinImportResult.Saved(result.skin, true), reopened.confirmImport(changed, select = true))
            assertEquals(result.skin, reopened.libraryFlow.first().selectedSkin)
            assertEquals(setOf(first, missing, result.skin), reopened.customSkinsFlow.first().toSet())
        } finally {
            store.customSkinsFlow.first().forEach { store.deleteSkin(it.id) }
            store.saveSelectedSkinId(BubbleSkinCatalog.DEFAULT_SKIN_ID)
        }
    }

    @Test
    fun fullLibraryRejectsNewSkinsButCanApplyAnExistingSkin() = runBlocking {
        val store = BubbleSkinStore(context)
        val first = skin("capacity-0")
        val extra = skin("overflow")
        try {
            repeat(BubbleSkinCatalog.MAX_CUSTOM_SKINS) { index ->
                assertTrue(store.upsertSkin(skin("capacity-$index")))
            }
            store.saveSelectedSkinId(first.id)
            assertEquals(BubbleSkinImportResult.LibraryFull, store.confirmImport(extra, select = true))
            assertFalse(store.upsertSkin(extra))
            assertEquals(first, store.libraryFlow.first().selectedSkin)
            assertEquals(BubbleSkinCatalog.MAX_CUSTOM_SKINS, store.customSkinsFlow.first().size)

            assertEquals(BubbleSkinImportResult.Saved(first, true), store.confirmImport(first, select = true))
            assertTrue(store.upsertSkin(first.copy(name = "Edited")))
            store.deleteSkin("capacity-1")
            assertEquals(BubbleSkinImportResult.Saved(extra, false), store.confirmImport(extra, select = true))
            assertEquals(extra, store.libraryFlow.first().selectedSkin)
        } finally {
            store.customSkinsFlow.first().forEach { store.deleteSkin(it.id) }
        }
    }
}
