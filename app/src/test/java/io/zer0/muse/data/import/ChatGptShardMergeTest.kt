@file:Suppress("PackageName")

package io.zer0.muse.data.`import`

import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.StringReader

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ChatGptShardMergeTest {
    @Test
    fun readsArrayAndWrappedShardsInOrder() {
        val shards = listOf(
            "\uFEFF[{\"id\":\"first\"},{\"id\":\"second\"}]",
            "[]",
            "   ",
            """{"metadata":{"version":1},"conversations":[{"id":"third"}]}""",
        )
        val ids = shards.flatMap { shard ->
            ImportJsonRecords(StringReader(shard)).use { stream ->
                stream.array("conversations").map { it.jsonObject.getValue("id").jsonPrimitive.content }.toList()
            }
        }
        assertEquals(listOf("first", "second", "third"), ids)
    }

    @Test
    fun oversizedConversationIsRejectedDuringParsing() {
        val document = """[{"id":"${"a".repeat(8192)}"}]"""
        ImportJsonRecords(StringReader(document), recordLimit = 2048).use { stream ->
            assertThrows(IllegalArgumentException::class.java) { stream.array("conversations").first() }
        }
    }
}
