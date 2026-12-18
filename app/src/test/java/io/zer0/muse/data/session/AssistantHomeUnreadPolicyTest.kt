package io.zer0.muse.data.session

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantHomeUnreadPolicyTest {
    @Test fun placeholderAndEmptyRepliesDoNotQualify() {
        val blank = HomeAssistantReplyRow("reply", " ", hasMedia = false)
        assertFalse(blank.hasAssistantHomeReply(projectParts = false))
        assertTrue(blank.copy(content = "A real reply").hasAssistantHomeReply(projectParts = true))
        assertFalse(blank.copy(content = MessageMarkers.NO_VISIBLE_REPLY, hasMedia = true).hasAssistantHomeReply(projectParts = true))
    }

    @Test fun pureImageAndOrderedTextPartsQualifyWithoutResolvingAnAttachment() {
        val blank = HomeAssistantReplyRow("reply", "", hasMedia = false)
        assertTrue(blank.copy(hasMedia = true).hasAssistantHomeReply(projectParts = false))
        assertTrue(blank.copy(hasMedia = true).hasAssistantHomeReply(projectParts = true))
        assertFalse(blank.hasAssistantHomeReply(projectParts = false, parts = sequenceOf("first", " second")))
        assertTrue(blank.hasAssistantHomeReply(projectParts = true, parts = sequenceOf("", "second")))
        assertTrue(blank.copy(content = "legacy").hasAssistantHomeReply(projectParts = true, parts = sequenceOf(" ")))
        assertFalse(blank.copy(content = "legacy").hasAssistantHomeReply(
            projectParts = true, parts = sequenceOf(MessageMarkers.NO_VISIBLE_REPLY),
        ))
    }
}
