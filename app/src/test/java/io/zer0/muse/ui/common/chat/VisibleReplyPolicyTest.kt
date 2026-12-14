package io.zer0.muse.ui.common.chat

import io.zer0.muse.data.session.MessageMarkers
import io.zer0.muse.transformer.InternalMarkupSanitizer
import org.junit.Assert.assertEquals
import org.junit.Test

class VisibleReplyPolicyTest {
    @Test
    fun hiddenAndIncompleteContentDoesNotAnswer() {
        val cardState = InternalMarkupSanitizer.CARD_STATE_OPEN
        val cardStateClose = InternalMarkupSanitizer.CARD_STATE_CLOSE
        assertBodiesNeedAnswer(
            expected = true,
            "", " \n\t", "\u00a0\u200b\u200c\u200d\u200e\u202e\u2063\u2065\ufeff",
            "\u034f\u115f\u1160\u17b5\u180e\u2800\u3164\ufeff\uffa0\ufe0f\udb40\udc67",
            "<think>hidden</think>", "[THINKING]hidden[/THINKING]", "<reflection>hidden</reflection>",
            "<mood>calm</mood>[mod]quiet[/mod]<moodfx>off</moodfx>",
            "<proactive_thought kind=\"REMINDER\">hidden</proactive_thought>",
            "<analysis>hidden</analysis>", "<reasoning>hidden</reasoning>", "[draft]hidden[/draft]",
            "<scratchpad>hidden", "<think>unfinished\nsecond line", "[mood]unfinished",
            "<thinking", "<think ", "[proactive_thought kind=\"REMINDER\"", "</reflection>", "<think />",
            "<think><mood>hidden</mood>more</think>", "<think><mood>hidden</mood>more",
            "<think><mood>hidden</think>more", "<think>`hidden` [hidden](example)\n~~~\nhidden\n~~~</think>",
            "<!-- hidden -->", "<!-- unfinished", "&nbsp; &#32; &#x200B; &#8288; <br/><wbr>",
            "[glow] \u200b [/glow]", "[glitch][/glitch]", "```kotlin\n  \n```", "~~~text\n\u200b\n~~~",
            MessageMarkers.INTERRUPTED, MessageMarkers.TRUNCATED, "[已中断]", "${MessageMarkers.TRUNCATED}\u200b",
            "$cardState{}$cardStateClose", "$cardState{unfinished", "$cardState{}$cardStateClose [big][/big]",
        )
    }

    @Test
    fun shortAnswersPunctuationNumbersAndLiteralExamplesCount() {
        val cardState = InternalMarkupSanitizer.CARD_STATE_OPEN
        val cardStateClose = InternalMarkupSanitizer.CARD_STATE_CLOSE
        assertBodiesNeedAnswer(
            expected = false,
            "好", "No", "sí", "はい", "0", "42", "1.0", "1\ufe0f", "٢", "?", "…", "👍 42", "👍 好",
            "±", "➖", "❗", "©", "™", "↔", "♠", "\u2600\ufe0e", "A\ufe0f", "\ud834\udd1e",
            "List<String>", "2 < 3", "[mood-board]", "<thinking-time>", "[think](example)",
            "`<think>shown</think>`", "``[mood]shown[/mood]``", "```xml\n<think>shown</think>\n```",
            "~~~xml\n<draft>shown</draft>\n~~~", "`👍`", "```text\n👍\n```", "  \n    <think>shown</think>",
            "<think>\nhidden\n</think>\n```xml\n<reflection>visible example</reflection>\n```",
            "\\<mood>", "\\[mood]", "&lt;think&gt;", "&#65;", "<think />Done.",
            "<think><mood>hidden</mood>hidden</think>Done.",
            "Done.<think>unfinished", "[glow]收到[/glow]", "[red]21[/red]", "[👍](example)",
            "Done.$cardState{}$cardStateClose", "Done.${MessageMarkers.TRUNCATED}",
        )
    }

    @Test
    fun emojiClustersAreReactionsForOrdinaryQuestions() {
        assertBodiesNeedAnswer(
            expected = true,
            "👍", "👍🏽", "✌🏽", "❤", "❤️", "☺️", "✅", "🫟", "👩🏻‍💻", "👨‍👩‍👧‍👦", "👩‍⚕️", "👩‍⚕",
            "🏳️‍🌈", "🏳️‍⚧️", "🏴‍☠️", "🇸🇬 🇫🇷", "#️⃣ *⃣ 1️⃣",
            "\ud83c\udff4\udb40\udc67\udb40\udc62\udb40\udc73\udb40\udc63\udb40\udc74\udb40\udc7f",
            "\u200b\u00a0**👍🏽**！\u200d\u2063", "[glow]👍🏽[/glow]", "&#x1F44D;", "<mood>calm</mood>🙂",
        )
    }

    @Test
    fun explicitRequestsForEmojiPermitEmojiOrNoText() {
        assertRequestsAllowNoText(
            "Please reply with only emojis.", "Reply with a single emoji.", "Emoji only!", "Just an emoji.",
            "Emoji-only!", "Just send an emoji.", "Use only emojis.", "No words, just emojis.", "请用一个表情回复我。",
            "不用文字，只用表情回复。",
            "How did it go? Reply with 👍.", "Answer using only 👋🏽", "Use any style. Reply with emojis only.",
            "请只用表情符号回答。", "你好吗？只发表情就好", "用表情，不用文字", "请用👍回复", "請僅用一個表情符號回覆",
            "絵文字だけで答えてください", "이모지로만 답변해 주세요", "Responde solo con emojis.",
            "Responda apenas com emojis.", "Répondez uniquement avec des émojis.",
            "Antworte bitte nur mit einem Emoji.", "Ответь только эмодзи.",
        )
    }

    @Test
    fun englishEmojiDirectivesAllowCommonWordOrderCaseAndPunctuation() {
        assertRequestsAllowNoText("Reply with only one emoji.", "Only use emoji")
        assertEquals(false, VisibleReplyPolicy.needsAnswer("", "Reply with only one emoji.", hasReaction = true))
        assertEquals(false, VisibleReplyPolicy.needsAnswer("", "Only use emoji", hasReaction = true))
        assertRequestsAllowNoText(
            "PLEASE, REPLY WITH ONLY ONE EMOJI!!!", "Only use AN EMOJI。", "Only use emoji please.",
            "Only reply with one emoji!", "Reply using only one emoji.", "Please answer using just one emoji.",
            "Respond with one emoji only.", "Use only a single emoji.", "Only one emoji, please.",
            "Just use emojis.", "Just one emoji!", "Send only one emoji.", "React with just one emoji.",
            "No text; only use emoji.", "Only use emoji, please!", "Reply with only a single emoji.",
            "Could you reply with only one emoji?", "Could you only use emoji?!",
            "How did it go? Only use emoji.", "How did it go?\nReply with only one emoji.",
            "Which of ‘A’ or ‘B’ works? Only use one emoji.",
        )
    }

    @Test
    fun englishEmojiPhrasesInsideOtherRequestsStillNeedAnAnswer() {
        assertRequestsNeedText(
            "Don't reply with only one emoji.", "Do not only use emoji.", "Never only use emoji!",
            "Reply with only one emoji, then explain why.", "Only use emoji and provide a short explanation.",
            "Only use emoji! Explain why.", "Explain why. Only use emoji.",
            "Please give a reason. Reply with only one emoji.", "Provide a brief explanation. Only use emoji.",
            "First explain why. Only use emoji.", "Don't only use emoji. Reply with only one emoji.",
            "If you're sure, reply with only one emoji.", "If you're sure:\nOnly use emoji.",
            "If you're sure.\nOnly use emoji.", "Unless it fails. Reply with only one emoji.",
            "If you're sure\nOnly use emoji.",
            "\"Reply with only one emoji.\"", "‘Only use emoji.’", "「Only use emoji」", "`Only use emoji`",
            "Here is what the sample says: \"First instruction. Only use emoji.",
            "Text from the sample: ‘First instruction. Reply with only one emoji.",
            "The recorded phrase was ‘First instruction. Reply with 👍’",
            "Translate this prompt.\nReply with only one emoji.", "For example. Only use emoji.",
            "The prompt says. Only use emoji.", "Someone wrote this. Only use emoji.", "Here is an example. Only use emoji.",
            "> First instruction.\nOnly use emoji.", "Quoted snippet.\n    Only use emoji.",
            "~~~\nFirst instruction.\nOnly use emoji.", "``First instruction. Only use emoji.",
            "Is ‘Only use emoji’ a good instruction?", "Could ‘Only use emoji’ be clearer?",
        )
    }

    @Test
    fun explicitSilenceIsRespectedAcrossLocales() {
        assertRequestsAllowNoText(
            "No reply needed.", "You don't need to reply.", "Please don’t respond.", "You can stay silent.",
            "No need for a response.",
            "这条不用回复", "這條訊息不必回覆。", "这句请不要回答",
            "Keep this for later. No need to answer.", "记一下即可。无需回复。", "不回也可以", "可以不回覆",
            "返信は不要です", "답장 안 해도 돼요", "No hace falta responder.", "Não precisa responder.",
            "Pas besoin de répondre.", "Keine Antwort nötig.", "Можно не отвечать.",
        )
    }

    @Test
    fun mentionsQuotesNegationAndConditionsDoNotAuthorizeMissingBody() {
        assertRequestsNeedText(
            "Explain why people reply with only emojis.", "Don't reply with only emojis.",
            "Reply with only emojis and explain why.", "Reply with an emoji and describe the result.",
            "Would saying 'No reply needed' be rude?", "Translate this: ‘No need to reply.’",
            "Translate this:\nNo need to reply.", "> Only emojis", "```\nNo reply needed.\n```",
            "If you succeed, no need to reply.", "Please don't reply until you've checked.",
            "回我时不要只发表情。", "只发表情算在回答吗？", "请用表情和文字回复", "解释『不用回复』的意思。",
            "他说这条不用回复", "这条不用回复吗？", "如果这条不用回复，请解释原因。",
            "No respondas solo con emojis.", "Répondez avec des émojis et une explication.", "何で絵文字だけで答えるの？",
        )
    }

    @Test
    fun aReactionDoesNotReplaceBodyButCallerVerifiedPayloadOrSilenceDoes() {
        assertEquals(true, VisibleReplyPolicy.needsAnswer("", QUESTION, hasReaction = true))
        assertEquals(true, VisibleReplyPolicy.needsAnswer("🙂", QUESTION, hasReaction = true))
        assertEquals(false, VisibleReplyPolicy.needsAnswer("好", QUESTION, hasReaction = true))
        assertEquals(false, VisibleReplyPolicy.needsAnswer("", QUESTION, hasReaction = true, hasVisiblePayload = true))
        assertEquals(false, VisibleReplyPolicy.needsAnswer("🙂", QUESTION, hasVisiblePayload = true))
        assertEquals(false, VisibleReplyPolicy.needsAnswer("", QUESTION, allowsSilence = true))
        assertEquals(false, VisibleReplyPolicy.needsAnswer("", "Only emojis.", hasReaction = true))
    }

    private fun assertBodiesNeedAnswer(expected: Boolean, vararg bodies: String) {
        for ((index, body) in bodies.withIndex()) {
            assertEquals("body $index", expected, VisibleReplyPolicy.needsAnswer(body, QUESTION))
        }
    }

    private fun assertRequestsAllowNoText(vararg requests: String) {
        for ((index, request) in requests.withIndex()) {
            assertEquals("request $index, blank body", false, VisibleReplyPolicy.needsAnswer("", request))
            assertEquals("request $index, emoji body", false, VisibleReplyPolicy.needsAnswer("👍🏽", request))
        }
    }

    private fun assertRequestsNeedText(vararg requests: String) {
        for ((index, request) in requests.withIndex()) {
            assertEquals("request $index, blank body", true, VisibleReplyPolicy.needsAnswer("", request))
            assertEquals("request $index, emoji body", true, VisibleReplyPolicy.needsAnswer("🙂", request))
        }
    }

    private companion object {
        const val QUESTION = "Which option would you choose, and why?"
    }
}
