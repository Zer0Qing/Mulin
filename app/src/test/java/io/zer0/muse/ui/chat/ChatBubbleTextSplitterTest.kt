package io.zer0.muse.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Test

class ChatBubbleTextSplitterTest {
    @Test
    fun splitsSentencesAndKeepsOriginalSeparators() {
        assertParts("  你好！", "现在有空吗？ \r\n", "我们聊一会儿。  ")
        assertParts("Hi! ", "How are you?\n", "I'm fine.")
        assertParts("こんにちは。", "またね！")
        assertParts("안녕하세요. ", "잘 지냈어요?")
        assertParts("Привет! ", "Как дела?")
        assertParts("¡Hola! ", "¿Qué tal?")
    }

    @Test
    fun keepsNestedQuotesParenthesesAndContractions() {
        assertParts("她说：「等一下（真的？），马上就好！」", "我们继续。")
        assertParts("(One thing. Another?) We're ready. ", "Let's go!")
        assertParts("He asked, \"Are you sure? Really?\" ", "I nodded.")
        assertParts("He called it the 'students’ room'. ", "We went in.")
    }

    @Test
    fun keepsNumbersUrlsAndInlineMarkdownIntact() {
        assertParts("Dr. Lee measured 3.14 cm. ", "It was v1.2.3.")
        assertParts("Try https://example.com/v1.2?q=one.two&x=3. ", "Next step.")
        assertParts("打开 https://example.com/a。", "好了！")
        assertParts("Open [Example. Now](https://example.com/a_(b)). ", "Then use `foo.bar()`.")
        assertParts("Use **this. exact** value. ", "Continue.")
    }

    @Test
    fun keepsEmojiClustersWithThePrecedingSentence() {
        assertParts("好耶！ 👩🏽‍💻🇸🇬1️⃣ ", "下一句。")
        assertParts("Yes!❤️ ", "No? ✨")
        assertParts("😀👨‍👩‍👧‍👦")
    }

    @Test
    fun preservesStructuredAndRichPayloadsAsOneBlock() {
        assertParts("Here.\n```kotlin\nprintln(\"Hi.\")\n```\nDone.")
        assertParts("Here.\n```card\n{\"body\":\"Hi. Next?\"}\n```\nDone.")
        assertParts("Look. ![A. B](https://example.com/p.png) More.")
        assertParts("Look. [[sticker:hello]] More.")
        assertParts("Header\n---\n- Item one. More.\n- Item two.")
        assertParts("<think>A. B.</think> Here. Done.")
        assertParts("Here.\n~~~html\n<div>Hello.</div>")
        assertParts("")
        assertParts(" \t\r\n")
    }

    private fun assertParts(vararg expected: String) {
        val text = expected.joinToString("")
        val actual = splitChatBubbleText(text)
        assertEquals(expected.toList(), actual)
        assertEquals(text, actual.joinToString(""))
    }
}
