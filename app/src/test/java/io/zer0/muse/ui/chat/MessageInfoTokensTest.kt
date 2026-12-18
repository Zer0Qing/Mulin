package io.zer0.muse.ui.chat

import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.muse.R
import org.junit.Assert.assertEquals
import org.junit.Test

class MessageInfoTokensTest {
    private val reply = UIMessage(role = MessageRole.ASSISTANT, content = "A reply")

    @Test
    fun relatedMeasurementsDoNotInventMissingInputOrOutput() {
        val partial = reply.copy(reasoningTokens = 4, cachedTokens = 18, cacheWriteTokens = 5)

        assertEquals(
            listOf(
                MessageTokenCount(R.string.msg_info_reasoning, 4),
                MessageTokenCount(R.string.msg_info_cached, 18),
                MessageTokenCount(R.string.msg_info_cache_write, 5),
            ),
            measuredMessageTokens(partial),
        )
        assertEquals(
            listOf(MessageTokenCount(R.string.msg_info_prompt, 0)),
            measuredMessageTokens(reply.copy(promptTokens = 0, completionTokens = -1, cacheWriteTokens = 0)),
        )
    }

    @Test
    fun totalsOnlyTheRecordedInputAndOutputWithoutOverflow() {
        val recorded = reply.copy(promptTokens = Int.MAX_VALUE, completionTokens = 20, cachedTokens = 5, reasoningTokens = 4)

        assertEquals(
            MessageTokenCount(R.string.msg_info_total, Int.MAX_VALUE.toLong() + 20L),
            measuredMessageTokens(recorded).last(),
        )
        assertEquals(emptyList<MessageTokenCount>(), measuredMessageTokens(reply))
    }
}
