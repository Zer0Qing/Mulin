package io.zer0.muse.schedule

import io.zer0.muse.data.groupchat.GroupChatMessageEntity
import io.zer0.muse.data.groupchat.groupRoundInputId
import io.zer0.muse.ui.groupchat.FileAttachment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupChatSchedulerAttachmentTest {
    @Test
    fun stableRoundInputAndPublicReferencesHavePriorityOverRecentHistory() {
        val input = message("input", 3, replyTo = "quote")
        val quoted = message("quote", 1)
        val prior = message("prior", 2)
        val speaker = message("speaker", 4, senderType = "assistant")
        val newer = message("newer", 5)
        val whisper = message("private", 6, whisperTo = "only-one")
        val otherGroup = message("other", 6, chatId = "other-group")
        val recent = listOf(quoted, prior, input, speaker, newer)
        val sources = prioritizeGroupAttachmentMessages(
            "group",
            groupRoundAttachmentMessages(input, recent),
            listOf(quoted, whisper, otherGroup),
            recent,
        )
        assertEquals(listOf("input", "speaker", "quote", "newer", "prior"), sources.map { it.id })
        assertEquals("input_id", groupRoundInputId("gc-round-run_input_id"))
        assertNull(groupRoundInputId("gc-round-old-run"))
    }

    @Test
    fun budgetCanFitFourFilesAndAReferencedImage() {
        val files = (1..4).map {
            GroupPromptAttachment.File("user", FileAttachment("file$it", "text/plain", excerpt = "excerpt $it"))
        }
        val output = allocateGroupAttachments(files + GroupPromptAttachment.Image("quoted user", "image"), 1_400)
        assertEquals(0, output.omittedFiles)
        assertEquals(0, output.omittedImages)
        assertEquals(listOf("image"), output.images)
        files.forEach { assertTrue(it.attachment.name in output.text) }
    }

    @Test
    fun budgetOmitsImagesAndTruncatesLongExcerptsExplicitly() {
        val longFile = GroupPromptAttachment.File("user", FileAttachment("file", "text/plain", excerpt = "长".repeat(4_000)))
        val result = allocateGroupAttachments(listOf(longFile, GroupPromptAttachment.Image("user", "image")), 200)
        assertTrue("摘录已截短" in result.text)
        assertTrue(result.text.length < 250)
        assertEquals(0, result.omittedFiles)
        assertEquals(1, result.omittedImages)
        assertTrue(result.images.isEmpty())
    }

    @Test
    fun requestSkipsUnreadableImageAndStopsReadingWhenTheByteBudgetIsFull() {
        val attachments = (1..8).map {
            GroupPromptAttachment.Image("sender", it.toString(), "source" + it)
        }
        val attempts = mutableListOf<String>()
        val result = allocateGroupAttachments(attachments, 20_000, imagePayloadBudget = 6 * 129) { value, _ ->
            attempts.add(value)
            value.takeUnless { it == "2" }.orEmpty()
        }

        assertEquals(listOf("1", "3", "4", "5", "6", "7"), result.images)
        assertEquals(listOf("source1", "source3", "source4", "source5", "source6", "source7"), result.imageSources)
        assertEquals(listOf("1", "2", "3", "4", "5", "6", "7"), attempts)
        assertEquals(2, result.omittedImages)
    }

    private fun message(
        id: String,
        time: Long,
        senderType: String = "user",
        chatId: String = "group",
        replyTo: String? = null,
        whisperTo: String? = null,
    ) = GroupChatMessageEntity(
        id, chatId, senderType, "sender", "sender", "", timestamp = time,
        replyToId = replyTo, whisperTargetId = whisperTo,
    )
}
