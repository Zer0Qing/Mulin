package io.zer0.muse.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path

class MessageBubbleActionMenuWiringTest {

    @Test
    fun `reaction actions require an editable bubble and existing reactions can be changed or cleared`() {
        val source = locateMessageBubbleSource()
        val menu = locateExtendedMenu(source)
        val guard = menu.indexOf("if (onSelectReaction != null) {")
        val action = menu.indexOf("R.string.chat_reaction_title")
        assertTrue(guard >= 0 && action > guard)
        assertTrue(menu.indexOf("onClick = { showReactionSheet = true }", action) > action)
        assertTrue(source.contains("msg.reaction?.let { reactionKey ->"))
        assertTrue(source.contains("reactionIcon(reactionKey)"))
        assertTrue(source.contains("reactionLabelRes(reactionKey)"))
        assertTrue(source.contains("clickable(enabled = onSelectReaction != null) { showReactionSheet = true }"))
        val sheet = source.substringAfter("if (showReactionSheet) {", "")
        assertTrue(sheet.contains("MuseReactionSheet("))
        assertTrue(sheet.contains("onSelectReaction?.invoke(key)"))
        assertTrue(sheet.contains("onDismiss = { showReactionSheet = false }"))
    }

    @Test
    fun `mobile extended menu offers delete when there is no delete shortcut`() {
        val source = locateMessageBubbleSource()
        val menu = locateExtendedMenu(source)

        assertEquals(1, Regex("icon = MuseIcons\\.trash").findAll(menu).count())
        val guardedDelete = Regex(
            """if \(!showQuickActionRow \|\| QuickAction\.DELETE !in rowActions\) \{\s*""" +
                """val label = stringResource\(R\.string\.chat_delete_message\)\s*""" +
                """messageAction\(\s*icon = MuseIcons\.trash,\s*destructive = true,\s*text = label,\s*contentDescription = label,\s*""" +
                """onClick = \{[^{}]*showDeleteConfirm = true\s*\},\s*\)\s*\}""",
        )
        assertTrue("The extended menu opens delete confirmation only when the shortcut is absent", guardedDelete.containsMatchIn(menu))
    }

    @Test
    fun favoriteAndHandoffAreActionsInTheSameMobileMenu() {
        val source = locateMessageBubbleSource()
        val menu = locateExtendedMenu(source)
        val favoriteStart = menu.indexOf("icon = MuseIcons.star")
        val handoffStart = menu.indexOf("onHandOffToAssistant?.takeIf { msg.content.isNotBlank() }")
        val handoffEnd = menu.indexOf("if (!isUser && msg.content.isNotBlank())", handoffStart)
        assertTrue(favoriteStart >= 0 && handoffStart > favoriteStart && handoffEnd > handoffStart)
        val favorite = menu.substring(favoriteStart, handoffStart)
        val handoff = menu.substring(handoffStart, handoffEnd)
        assertTrue(favorite.contains("R.string.chat_favorite_add"))
        assertTrue(favorite.contains("R.string.chat_favorite_remove"))
        assertTrue(favorite.contains("onToggleFavorite()"))
        assertTrue(handoff.contains("R.string.hana_handoff_plan_action"))
        assertTrue(handoff.contains("onClick = handoff"))
    }

    private fun locateExtendedMenu(source: String): String {
        val surface = source.indexOf("if (showActionMenu)")
        require(surface >= 0) { "mobile action surface not found" }
        val rows = source.indexOf("val menuRows = buildList<ChatMoreRow.Action>", surface)
        require(rows > surface) { "mobile action rows not found" }
        val languages = source.indexOf("if (showLanguageSubmenu)", rows)
        require(languages > rows) { "mobile language submenu not found" }
        val renderer = Regex("""Ui106MessageActionsMenu\(\s*rows = menuRows,\s*showLanguages = showLanguageSubmenu,""")
            .find(source, languages) ?: error("mobile renderer no longer consumes the action rows")
        return source.substring(languages, renderer.range.first)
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
