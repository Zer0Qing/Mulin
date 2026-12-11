package io.zer0.muse.data.assistant

import android.content.Context
import android.net.Uri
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
}
