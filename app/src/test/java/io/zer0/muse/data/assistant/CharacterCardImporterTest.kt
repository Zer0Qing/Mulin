package io.zer0.muse.data.assistant

import android.content.Context
import android.net.Uri
import android.util.Base64
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class CharacterCardImporterTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun inspectJsonReportsRetainedSkippedAndMuseIdWithoutWriting() = runBlocking {
        val file = File(context.cacheDir, "card-${System.nanoTime()}.json").apply {
            writeText(
                """
                {
                  "spec": "chara_card_v2",
                  "spec_version": "2.0",
                  "data": {
                    "name": "小夏",
                    "description": "描述",
                    "system_prompt": "系统提示",
                    "first_mes": "你好",
                    "mes_example": "示例对话",
                    "creator_notes": "作者说明",
                    "creator": "作者",
                    "character_version": "1.2",
                    "alternate_greetings": ["备选"],
                    "tags": ["陪伴"],
                    "extensions": {"muse_id": "fixture-card"}
                  }
                }
                """.trimIndent(),
            )
        }

        val preview = CharacterCardImporter.inspectAuto(context, Uri.fromFile(file)).getOrThrow()

        assertEquals("JSON V2", preview.source)
        assertEquals("小夏", preview.entity.name)
        assertEquals("系统提示", preview.entity.systemPrompt)
        assertTrue(preview.retainedFields.contains("system_prompt"))
        assertTrue(preview.retainedFields.contains("first_mes"))
        assertTrue(preview.skippedFields.contains("mes_example"))
        assertTrue(preview.skippedFields.contains("alternate_greetings"))
        assertEquals("fixture-card", preview.museId)
        assertNull(preview.avatarBytes)
    }

    @Test
    fun emptyPngStillReportsEmptyWhenTheProviderDoesNotAdvertiseItsType() = runBlocking {
        val png = Base64.decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=",
            Base64.DEFAULT,
        )
        val file = File(context.cacheDir, "empty-png-without-mime")
        val payload = Base64.encodeToString("{}".toByteArray(), Base64.NO_WRAP)
        file.writeBytes(PngChunkUtil.writeTextChunk(png, "chara", payload))
        val uri = Uri.fromFile(file)

        assertNull(context.contentResolver.getType(uri))
        assertTrue(CharacterCardImporter.inspectAuto(context, uri).exceptionOrNull() is CharacterCardImporter.EmptyCard)
    }

    @Test
    fun rejectEmptyObjectsButAcceptANameOrDescription() = runBlocking {
        val file = File(context.cacheDir, "empty-card.json")
        val uri = Uri.fromFile(file)
        file.writeText("{}")
        assertTrue(CharacterCardImporter.inspectAuto(context, uri).isFailure)
        assertTrue(CharacterCardImporter.importFromJson(context, uri).isFailure)
        file.writeText("""{"name":"A"}""")
        assertEquals("A", CharacterCardImporter.inspectAuto(context, uri).getOrThrow().entity.name)
        file.writeText("""{"description":"role","scenario":"stage"}""")
        val description = CharacterCardImporter.inspectAuto(context, uri).getOrThrow()
        assertTrue(description.entity.systemPrompt.contains("role"))
        assertTrue(description.retainedFields.contains("scenario"))
        file.writeText("""{"description":"role","scenario":"stage","personality":"kind","system_prompt":"only"}""")
        val mixed = CharacterCardImporter.inspectAuto(context, uri).getOrThrow()
        assertEquals("only", mixed.entity.systemPrompt)
        assertEquals(listOf("system_prompt"), mixed.retainedFields)
        assertEquals(listOf("description", "personality", "scenario"), mixed.skippedFields)
    }
}
