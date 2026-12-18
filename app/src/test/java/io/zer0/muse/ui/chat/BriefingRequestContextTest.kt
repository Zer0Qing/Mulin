package io.zer0.muse.ui.chat

import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class BriefingRequestContextTest {
    @Test
    fun detachedExcerptDoesNotMutateVisibleOrReplayHistory() {
        val persona = UIMessage(role = MessageRole.SYSTEM, content = "Assistant instructions")
        val excerpt = UIMessage(role = MessageRole.SYSTEM, content = "Earlier statement excerpt")
        val question = UIMessage(role = MessageRole.USER, content = "What should I prepare?")
        val original = listOf(persona, question)
        assertEquals(listOf(persona, excerpt, question), addBriefingRequestContext(original, excerpt))
        assertEquals(listOf(persona, question), original)
        assertSame(original, addBriefingRequestContext(original, null))
    }
}
