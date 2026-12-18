package io.zer0.muse.ui

import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.ui.common.forReading
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path

class ChatRenderRowsWiringTest {
    @Test
    fun `main chat renders message projection rows instead of raw messages`() {
        val source = readUi("ChatScreen.kt")
        val rowBlock =
            source.substringAfter("itemsIndexed(", missingDelimiterValue = "")
                .substringBefore("val prevMsg", missingDelimiterValue = "")

        assertTrue(rowBlock.contains("renderRows"))
        assertTrue(rowBlock.contains("row.key"))
        assertFalse(rowBlock.contains("key = { _, it -> it.id }"))
        val continuationIndex = rowBlock.indexOf("ChatRenderContinuationRow(")
        assertTrue(continuationIndex >= 0)
        assertTrue(
            "continuation rows must not execute header, footer, or callback setup",
            rowBlock.indexOf("return@itemsIndexed", continuationIndex) > continuationIndex,
        )
    }

    @Test
    fun `continuation receives search highlight and body typography preferences`() {
        val source = readUi("ChatScreen.kt")
        val continuationCall =
            source.substringAfter("ChatRenderContinuationRow(")
                .substringBefore("return@itemsIndexed", missingDelimiterValue = "")

        assertTrue(source.contains("val preferences = state.chatPreferences"))
        assertTrue(source.contains("val messagePreferences = remember(preferences) { preferences.forReading() }"))
        assertTrue(continuationCall.contains("chatPreferences = messagePreferences"))
        assertTrue(
            continuationCall.contains("highlightText =") &&
                continuationCall.contains("msg.id.toString() == state.highlightedMessageId") &&
                continuationCall.contains("state.searchHighlightQuery"),
        )
        val continuation = readUi("chat/render/ChatRenderContinuationRow.kt")
        assertTrue(continuation.contains("ChatBodyTypography.style(MaterialTheme.typography.bodyMedium, chatPreferences)"))
        assertTrue(continuation.contains("val highlightQuery = highlightText?.takeIf { it.isNotBlank() }"))
        assertTrue(continuation.contains("buildHighlightedText(chunk.text, highlightQuery)"))
        assertTrue(continuation.contains("stateDescription = \"search-highlighted\""))
    }

    @Test
    fun `lazy rows use distinct content types per projected row kind`() {
        val source = readUi("ChatScreen.kt")
        val contentType =
            source.substringAfter("contentType = { _, row ->")
                .substringBefore("},")

        assertTrue(contentType.contains("row.kind"))
        assertTrue(contentType.contains("ChatMessageRenderRowKind.Header"))
        assertTrue(contentType.contains("ChatMessageRenderRowKind.Body"))
        assertTrue(contentType.contains("ChatMessageRenderRowKind.Footer"))
        assertTrue(contentType.contains("ChatMessageRenderRowKind.Complete"))
    }

    @Test
    fun `projection cache observes every render row input`() {
        val source = readUi("ChatScreen.kt")
        val cacheKeys =
            source.substringAfter("val renderRows by", missingDelimiterValue = "")
                .substringAfter("remember(")
                .substringBefore(") {")

        assertTrue(cacheKeys.contains("visibleMessages"))
        assertTrue(cacheKeys.contains("isStreaming"))
        assertTrue(source.contains("val preferences = state.chatPreferences"))
        assertTrue(source.contains("val messagePreferences = remember(preferences) { preferences.forReading() }"))
        assertTrue(cacheKeys.contains("messagePreferences"))
        assertTrue(cacheKeys.contains("showToolCallDetails"))
        assertTrue(source.contains("val showToolCallDetails = messagePreferences.showToolCallDetails"))
        assertTrue(cacheKeys.contains("state.taskCards"))
        assertTrue(cacheKeys.contains("state.selectionMode"))
        assertTrue(cacheKeys.contains("state.isTranslating"))
        assertTrue(cacheKeys.contains("state.translatingMessageId"))
        assertTrue(cacheKeys.contains("showTokenStats"))
        assertTrue(source.contains("val showTokenStats = preferences.showProcess && state.tokenEstimateEnabled"))
        assertTrue(cacheKeys.contains("state.isSwitchingSession"))
        assertTrue(cacheKeys.contains("latestMessageId"))
        assertTrue(cacheKeys.contains("effectiveSessionId"))
        assertTrue(cacheKeys.contains("state.currentAssistant?.id"))
        assertTrue(cacheKeys.contains("state.currentAssistant?.regexRulesJson"))
        assertTrue(cacheKeys.contains("isAgentMode"))
        assertTrue(cacheKeys.contains("standaloneAssistantIds"))
        assertTrue(cacheKeys.contains("blocksLatestReplyAction"))
        assertTrue(cacheKeys.contains("branchIndex"))
        assertTrue(cacheKeys.contains("traceReceipts"))
        val projection = source.substringAfter("val renderRows by").substringBefore("val isAtBottom")
        assertTrue(projection.contains("derivedStateOf {"))
        assertTrue(projection.contains("regexDisplay.bodyOf(message)"))
        assertTrue(projection.contains("chatPreferences = messagePreferences"))
        assertTrue(projection.contains("showsTokenStats = message.id == lastVisibleMessageId && showTokenStats"))
    }

    @Test
    fun `reading preferences keep typography and explicit tool detail choice`() {
        val classic =
            ChatPreferences(
                showProcess = true,
                showToolCallDetails = false,
                messageFontScale = 1.2f,
                messageLetterSpacingEm = 0.03f,
            )
        val classicReading = classic.forReading()
        assertFalse(classicReading.showToolCallDetails)
        assertEquals(1.2f, classicReading.messageFontScale, 0f)
        assertEquals(0.03f, classicReading.messageLetterSpacingEm, 0f)

        val quiet =
            ChatPreferences(
                showProcess = false,
                showToolCallDetails = true,
                messageFontScale = 1.2f,
                messageLetterSpacingEm = 0.03f,
            )
        val quietReading = quiet.forReading()
        assertFalse(quietReading.showToolCallDetails)
        assertEquals(1.2f, quietReading.messageFontScale, 0f)
        assertEquals(0.03f, quietReading.messageLetterSpacingEm, 0f)
    }

    private fun readUi(relative: String): String {
        val candidates = listOf(
            Path.of("src/main/java/io/zer0/muse/ui/$relative"),

            Path.of("src/main/java/io/zer0/muse/ui/chat/$relative"),

            Path.of("app/src/main/java/io/zer0/muse/ui/chat/$relative"),
            Path.of("app/src/main/java/io/zer0/muse/ui/$relative"),

            Path.of("src/main/java/io/zer0/muse/ui/chat/$relative"),

            Path.of("app/src/main/java/io/zer0/muse/ui/chat/$relative"),
        )
        val path =
            candidates.firstOrNull(Files::exists)
                ?: error("Unable to locate ui/$relative from ${System.getProperty("user.dir")}")
        return Files.newBufferedReader(path).use { it.readText() }
    }
}
