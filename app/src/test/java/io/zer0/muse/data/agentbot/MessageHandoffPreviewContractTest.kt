package io.zer0.muse.data.agentbot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MessageHandoffPreviewContractTest {
    private fun origin() = MessageHandoffOrigin(
        sourceAssistantId = "assistant-source",
        sourceSessionId = "source-session",
        sourceMessageId = "message-1",
        sourceVersion = "v1",
        targetAssistantId = "assistant-target",
        targetSessionId = "target-session",
        spaceId = "space-1",
        materialVersion = "materials",
    )

    @Test
    fun previewShowsTargetComputerDirectoryExcerptAndAttachments() {
        val preview = messageHandoffPreview(
            origin = origin(),
            assistantName = "Reviewer",
            computerName = "Studio PC",
            directory = "~/projects/report",
            sourceBody = "  please check this paragraph  ",
            attachments = listOf("sketch.png", " ", "notes.pdf"),
        )
        assertEquals("assistant-target", preview.targetAssistantId)
        assertEquals("Reviewer", preview.targetAssistantName)
        assertEquals("Studio PC", preview.computerName)
        assertEquals("~/projects/report", preview.directory)
        assertEquals("please check this paragraph", preview.excerpt)
        assertEquals(listOf("sketch.png", "notes.pdf"), preview.attachments)
        assertEquals(preview.excerpt, preview.editedText)
    }

    @Test
    fun blankComputerAndDirectoryBecomeUnknown() {
        val preview = messageHandoffPreview(
            origin = origin(),
            assistantName = "Reviewer",
            computerName = " ",
            directory = "",
            sourceBody = "body",
            attachments = emptyList(),
        )
        assertNull(preview.computerName)
        assertNull(preview.directory)
    }

    @Test
    fun requestCarriesOnlyTheEditedBodyAndListedAttachmentsNotOtherHistory() {
        val preview = messageHandoffPreview(
            origin = origin(),
            assistantName = "Reviewer",
            computerName = "Studio PC",
            directory = "~/projects/report",
            sourceBody = "old body",
            attachments = listOf("sketch.png"),
        ).withEditedText("  edited request  ")
        val text = requireNotNull(preview.requestText())
        assertTrue(text.startsWith("edited request"))
        assertTrue(text.contains("- sketch.png"))
        assertTrue(!text.contains("old body"))
        assertEquals("", preview.withEditedText("  ").requestText().orEmpty())
    }

    @Test
    fun longSourceBodyIsTruncatedForTheExcerptButEditedTextKeepsUserInput() {
        val longBody = "x".repeat(400)
        val preview = messageHandoffPreview(
            origin = origin(),
            assistantName = "Reviewer",
            computerName = null,
            directory = null,
            sourceBody = longBody,
            attachments = emptyList(),
        )
        assertEquals(280, preview.excerpt.length)
        assertEquals(300, preview.withEditedText("y".repeat(300)).editedText.length)
    }
}
