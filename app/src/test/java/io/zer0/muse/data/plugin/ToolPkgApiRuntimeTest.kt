package io.zer0.muse.data.plugin

import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ToolPkgApiRuntimeTest {
    @Test fun promptMutationKeepsTheSourceMessageIdentityAndImages() {
        val source = UIMessage(role = MessageRole.USER, content = "original", imageBase64List = listOf("fixture"))
        val changed = decodeToolPkgHistory(
            Json.parseToJsonElement("""{"preparedHistory":[{"sourceIndex":0,"role":"user","content":"changed"}]}"""),
            listOf(source),
        )
        assertEquals(listOf(source.copy(content = "changed")), changed)
    }

    @Test fun promptMutationRejectsDuplicateSourcesAndFabricatedToolResults() {
        val original = listOf(UIMessage(role = MessageRole.USER, content = "original"))
        val invalid = listOf(
            """[{"sourceIndex":0,"role":"user","content":"a"},{"sourceIndex":0,"role":"user","content":"b"}]""",
            """[{"sourceIndex":0,"role":"assistant","content":"a"}]""",
            """[{"role":"tool","content":"a"}]""",
        )
        invalid.forEach {
            assertNull(decodeToolPkgHistory(Json.parseToJsonElement("""{"preparedHistory":$it}"""), original))
        }
    }

    @Test fun chunkOrderUsesTextBeforeContentAndKeepsWhitespaceDeltas() {
        val event = Json.parseToJsonElement("""{"chunk":"a","chunks":[" ",42,"b"],"text":"c","content":"ignored"}""")
        assertEquals(listOf("a", " ", "b", "c"), toolPkgChunks(event))
        assertEquals(emptyList<String>(), toolPkgChunks(Json.parseToJsonElement("""{"usage":{"output":12}}""")))
    }
}
