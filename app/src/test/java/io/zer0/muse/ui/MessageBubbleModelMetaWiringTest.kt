package io.zer0.muse.ui

import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path

class MessageBubbleModelMetaWiringTest {

    @Test
    fun `model metadata is aligned to the trailing edge`() {
        val source = locateMessageBubbleSource()
        val marker = "if (!isUser && chatPrefs.showModelName && !modelName.isNullOrBlank())"
        val start = source.indexOf(marker)
        require(start >= 0) { "model metadata block not found" }
        val block = source.substring(start, (start + 700).coerceAtMost(source.length))

        assertTrue(block.contains("textAlign = TextAlign.End"))
    }

    private fun locateMessageBubbleSource(): String {
        val candidates =
            listOf(
                Path.of("src/main/java/io/zer0/muse/ui/chat/MessageBubble.kt"),
                Path.of("app/src/main/java/io/zer0/muse/ui/chat/MessageBubble.kt"),
            )
        val path = candidates.firstOrNull(Files::exists)
            ?: error("Unable to locate MessageBubble.kt from ${System.getProperty("user.dir")}")
        return Files.newBufferedReader(path).use { it.readText() }
    }
}
