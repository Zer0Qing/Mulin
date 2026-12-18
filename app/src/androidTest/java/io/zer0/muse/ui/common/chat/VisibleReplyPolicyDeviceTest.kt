package io.zer0.muse.ui.common.chat

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VisibleReplyPolicyDeviceTest {
    @Test
    fun supplementaryEmojiAndHiddenMarkupNeedAReplyOnAndroid() {
        val question = "How would you solve the fixture problem?"
        assertTrue(VisibleReplyPolicy.needsAnswer("<think>hidden</think> 👩🏽‍💻 🇸🇬 1️⃣", question))
        assertTrue(VisibleReplyPolicy.needsAnswer("<mood>unfinished", question, hasReaction = true))
        assertFalse(VisibleReplyPolicy.needsAnswer("42 👍🏽", question))
        assertFalse(VisibleReplyPolicy.needsAnswer("`<think>example</think>`", question))
        assertFalse(VisibleReplyPolicy.needsAnswer("👩🏽‍💻", "请只用表情回答。"))
        assertFalse(VisibleReplyPolicy.needsAnswer("", question, hasVisiblePayload = true))
    }
}
