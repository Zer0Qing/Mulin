package io.zer0.muse.i18n

import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class DecisionTranslationsTest {
    private val res = listOf(File("src/main/res"), File("app/src/main/res")).first { it.isDirectory }

    // 资源回退也会返回非空字符串，所以需要检查每种语言实际打包前的定义。
    private fun names(directory: String): Set<String> = buildSet {
        val parser = DocumentBuilderFactory.newInstance().newDocumentBuilder()
        res.resolve(directory).listFiles().orEmpty().filter { it.extension == "xml" }.forEach { file ->
            val nodes = parser.parse(file).documentElement.childNodes
            for (index in 0 until nodes.length) {
                val entry = nodes.item(index) as? Element ?: continue
                if (entry.tagName in setOf("string", "plurals") && entry.textContent.isNotBlank()) {
                    add(entry.getAttribute("name"))
                }
            }
        }
    }

    @Test
    fun decisionAndCountResourcesHaveDedicatedTranslations() {
        val required = names("values").filter { name ->
            name.startsWith("device_context_") || name.startsWith("agent_mcp_approval_") ||
                name.startsWith("tool_approval_") || name.startsWith("settings_rag_onnx_") ||
                name.startsWith("memory_pinned_dedup_") || name.startsWith("chat_status_") ||
                name.startsWith("agent_status_") || name == "common_save" || name == "chat_shared_attachments_failed"
        }
        for (locale in listOf("en", "ja", "ko", "ru", "es", "pt-rBR")) {
            val missing = required - names("values-$locale")
            assertTrue("$locale: $missing", missing.isEmpty())
        }
    }
}
