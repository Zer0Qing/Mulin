package io.zer0.muse.tools.script

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ProcessSkillEngineTest {

    @get:Rule
    val tempFolder = TemporaryFolder()
    private val separator = "\nMUSE_NODE_RESULT_test\n"

    @Test
    fun `raw stdout and stderr remain logs beside the framed value`() {
        val stdout = """{"ok":false,"error":"user stdout"}""" + separator +
            """{"ok":true,"value":42,"logs":["[log] ready"]}""" + "\nlate stdout"
        assertEquals(
            SkillEngineResult.Success(
                "42",
                listOf("[log] ready", """[stdout] {"ok":false,"error":"user stdout"}""", "[stdout] late stdout", "[stderr] warning"),
            ),
            parseNodeResult(stdout, "warning", separator),
        )
    }

    @Test
    fun `JSON printed by the script without a receipt is still an error`() {
        val output = """{"ok":true,"value":42}"""
        assertEquals(
            SkillEngineResult.Error("Node 脚本未返回执行回执", listOf(output)),
            parseNodeResult(output, "", separator),
        )
    }

    @Test
    fun `large successful node payload is represented by a complete file reference`() {
        val file = File(tempFolder.root, "large-success.json")
        file.writeText("raw stdout without newline" + separator + """{"ok":true,"value":"${"x".repeat(300_000)}","logs":[]}""" + "\n")
        val reference = "[完整输出已保存到: /data/data/io.zer0.muse/files/tool_outputs/large-success.json]"

        val result = parseLargeNodePayload(file, reference, separator)

        assertTrue(result is SkillEngineResult.Success)
        assertTrue((result as SkillEngineResult.Success).valueJson.contains(reference))
        assertTrue(file.readText().contains("x".repeat(300_000)))
    }

    @Test
    fun `large failed node payload remains a failure and keeps its file reference`() {
        val file = File(tempFolder.root, "large-failure.json")
        file.writeText(separator + """{"ok":false,"error":"script failed","logs":["${"e".repeat(300_000)}"]}""" + "\n")
        val reference = "[完整输出已保存到: /data/data/io.zer0.muse/files/tool_outputs/large-failure.json]"

        val result = parseLargeNodePayload(file, reference, separator)

        assertTrue(result is SkillEngineResult.Error)
        assertTrue((result as SkillEngineResult.Error).message.contains("Node 脚本执行失败"))
        assertTrue(result.message.contains(reference))
    }
}
