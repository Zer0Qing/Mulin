package io.zer0.muse.data.assistant

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.just
import io.mockk.mockk
import io.mockk.runs
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * R-TEST-16: 助手角色卡导出/导入往返。
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [33])
class AssistantCardExporterRoundTripTest {

    /**
     * E3 改了这条测试的期望,理由要留在这里:
     *
     * 以前它断言 `toolIdsJson` 与 `customHeadersJson` **会**随角色卡往返 ——
     * 而 `customHeadersJson` 的常见用法就是放 Authorization 头,角色卡是要转发给别人的。
     * 一条把泄漏固化下来的测试比没有测试更坏:它会让未来的修复看起来像"改坏了功能"。
     * 现在期望换成:人设过去,凭据与设备本地绑定留在原地。
     */
    @Test
    fun `export then import carries the persona and leaves credentials behind`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val repository = mockk<AssistantRepository>()
        coEvery { repository.upsert(any()) } just runs

        val source = AssistantEntity(
            id = "orig-id",
            name = "导出助手",
            systemPrompt = "角色设定",
            personaDefinition = "冷静、爱较真",
            toolIdsJson = """["web_search"]""",
            customHeadersJson = """{"Authorization":"Bearer sk-leak-me"}""",
            providerId = "prov-local",
            modelId = "model-local",
            messageCount = 421,
        )
        val zip = File.createTempFile("assistant_card_", ".muse-assistant", context.cacheDir)
        AssistantCardExporter.export(context, source, Uri.fromFile(zip))

        val bytes = zip.readBytes()
        val visible = String(bytes, Charsets.ISO_8859_1)
        assertTrue("zip 里不该出现凭据", !visible.contains("sk-leak-me"))
        assertTrue("zip 里不该出现本机 provider id", !visible.contains("prov-local"))

        val imported = AssistantCardExporter.import(context, repository, Uri.fromFile(zip))
        assertNotNull(imported)
        imported!!
        assertNotEquals("orig-id", imported.id)
        assertTrue(imported.id.isNotBlank())
        assertEquals("导出助手", imported.name)
        assertEquals("角色设定", imported.systemPrompt)
        assertEquals("冷静、爱较真", imported.personaDefinition)

        // 凭据与设备本地引用一律回落到默认值:导入别人的人设不该改变"它用哪个模型、带哪个头"。
        assertEquals("[]", imported.toolIdsJson)
        assertEquals("{}", imported.customHeadersJson)
        assertNull(imported.providerId)
        assertNull(imported.modelId)
        assertEquals("使用统计也不该跟着卡走", 0, imported.messageCount)
        coVerify(exactly = 1) { repository.upsert(imported) }
    }

    @Test
    fun `corrupt card returns null`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val repository = mockk<AssistantRepository>()
        val bad = File.createTempFile("bad_card_", ".muse-assistant", context.cacheDir)
        bad.writeText("not a zip")
        assertNull(AssistantCardExporter.import(context, repository, Uri.fromFile(bad)))
    }

    @Test
    fun failedImportOnlyRemovesItsOwnAvatar() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val repo = mockk<AssistantRepository>()
        coEvery { repo.upsert(any()) } throws java.io.IOException("test")
        coEvery { repo.getById(any()) } returns null
        val dir = File(context.filesDir, "avatars").apply { mkdirs() }
        val previous = File.createTempFile("previous", ".png", dir)
        val before = dir.listFiles().orEmpty().toSet()
        val entity = AssistantEntity(id = "old", name = "test")
        val card = AssistantCardExporter.ParsedCard(
            entity,
            byteArrayOf(1, 2),
            "png",
            PersonaCardCodec.fromEntity(entity),
            false,
        )
        val failure = runCatching { AssistantCardExporter.commitParsed(context, repo, card) }.exceptionOrNull()
        assertTrue(failure is java.io.IOException)
        assertEquals(before, dir.listFiles().orEmpty().toSet())
        assertTrue(previous.exists())
    }

    @Test
    fun missingOrFailingOutputNeverReportsSuccess() {
        val assistant = AssistantEntity("fixture", "A")
        assertTrue(runCatching { AssistantCardExporter.exportToStream(null, assistant) }.exceptionOrNull() is java.io.IOException)
        val broken = object : java.io.OutputStream() {
            override fun write(b: Int) {
                throw java.io.IOException("fixture")
            }
        }
        assertTrue(runCatching { AssistantCardExporter.exportToStream(broken, assistant) }.isFailure)
    }

    @Test
    fun failedInsertRollsBackOnlyTheNewAvatarAndStaleConsumptionKeepsTheNewUri() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = File.createTempFile("persona", ".zip", context.cacheDir)
        val uri = Uri.fromFile(file)
        val previous = Uri.fromFile(File(context.cacheDir, "previous"))
        AssistantCardImportBridge.offer(previous)
        val first = AssistantCardImportBridge.pending.value.single()
        AssistantCardImportBridge.offer(uri)
        val second = AssistantCardImportBridge.pending.value.last()
        assertTrue(!AssistantCardImportBridge.consume(second))
        assertTrue(AssistantCardImportBridge.consume(first))
        assertTrue(!AssistantCardImportBridge.consume(first))
        assertEquals(uri, AssistantCardImportBridge.pending.value.single().uri)
        val image = File(context.cacheDir, "fixture.png").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        AssistantCardExporter.export(context, AssistantEntity("source", "A", avatarImageUrl = image.path), uri)
        val card = requireNotNull(AssistantCardExporter.parse(context, uri))
        assertTrue(AssistantCardImportBridge.consume(second))
        assertTrue(!AssistantCardImportBridge.consume(second))
        assertNotNull(card.avatarBytes)
        val repository = mockk<AssistantRepository>()
        coEvery { repository.upsert(any()) } throws IllegalStateException("fixture")
        coEvery { repository.getById(any()) } returns null
        val directory = File(context.filesDir, "avatars")
        val before = directory.list().orEmpty().toSet()
        assertTrue(runCatching { AssistantCardExporter.commitParsed(context, repository, card) }.isFailure)
        assertEquals(before, directory.list().orEmpty().toSet())
    }

    @Test
    fun `importing a card with an existing name creates a new assistant and never overwrites`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val existing = AssistantEntity(
            id = "existing-1",
            name = "阿澈",
            personaDefinition = "原人设，不可被覆盖",
            customHeadersJson = """{"Authorization":"Bearer sk-original"}""",
            providerId = "prov-local",
            messageCount = 99,
        )
        val repository = mockk<AssistantRepository>()
        val saved = mutableListOf<AssistantEntity>()
        coEvery { repository.upsert(any()) } answers { saved += firstArg<AssistantEntity>() }
        coEvery { repository.getById("existing-1") } returns existing
        coEvery { repository.getAll() } returns listOf(existing)

        val zip = File.createTempFile("same_name_", ".muse-assistant", context.cacheDir)
        AssistantCardExporter.export(
            context,
            AssistantEntity(id = "other", name = "阿澈", personaDefinition = "新人设"),
            Uri.fromFile(zip),
        )
        val imported = AssistantCardExporter.import(context, repository, Uri.fromFile(zip))

        assertNotNull(imported)
        assertNotEquals("同名导入必须新建记录", "existing-1", imported!!.id)
        assertEquals("阿澈", imported.name)
        assertEquals(1, saved.size)
        assertEquals(imported.id, saved.single().id)
        assertNotEquals("原助手不能被更新", existing, saved.single())
        // 新卡也不带原助手的本机凭据
        assertEquals("{}", imported.customHeadersJson)
        assertNull(imported.providerId)
    }
}
