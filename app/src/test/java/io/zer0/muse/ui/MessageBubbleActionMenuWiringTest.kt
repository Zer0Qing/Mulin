package io.zer0.muse.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path

class MessageBubbleActionMenuWiringTest {

    @Test
    fun `reaction actions and badges are not exposed from message bubble`() {
        val source = locateMessageBubbleSource()

        assertFalse(source.contains("MuseReactionSheet("))
        assertFalse(source.contains("showReactionSheet"))
        assertFalse(source.contains("chat_reaction_title"))
        assertFalse(source.contains("reactionIcon("))
        assertFalse(source.contains("reactionLabelRes("))
    }

    @Test
    fun `mobile extended menu offers delete when there is no delete shortcut`() {
        val source = locateMessageBubbleSource()
        val menuStart = source.indexOf("if (showLanguageSubmenu)")
        require(menuStart >= 0) { "mobile extended menu not found" }
        val menuEnd = source.indexOf("MessageBubbleTranslations(", menuStart)
        require(menuEnd > menuStart) { "mobile extended menu boundary not found" }
        val menu = source.substring(menuStart, menuEnd)

        assertEquals(1, Regex("icon = MuseIcons\\.trash").findAll(menu).count())
        val guardedDelete = Regex(
            """if \(!showQuickActionRow \|\| QuickAction\.DELETE !in rowActions\) \{\s*""" +
                """val label = stringResource\(R\.string\.chat_delete_message\)\s*""" +
                """messageAction\(\s*icon = MuseIcons\.trash,\s*destructive = true,\s*text = label,\s*contentDescription = label,\s*""" +
                """onClick = \{[^{}]*showDeleteConfirm = true\s*\},\s*\)\s*\}""",
        )
        assertTrue("The extended menu opens delete confirmation only when the shortcut is absent", guardedDelete.containsMatchIn(menu))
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
