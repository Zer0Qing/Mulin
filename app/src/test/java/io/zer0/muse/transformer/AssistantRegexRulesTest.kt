package io.zer0.muse.transformer

import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.muse.data.assistant.AssistantRegex
import io.zer0.muse.data.assistant.AssistantRegexEdit
import io.zer0.muse.data.assistant.AssistantRegexWrite
import io.zer0.muse.data.assistant.applyRegexRuleEdit
import io.zer0.muse.ui.chat.ChatMessageRenderRowKind
import io.zer0.muse.ui.chat.ChatMessageRenderRows
import io.zer0.muse.ui.chat.ChatRegexSource
import io.zer0.muse.ui.chat.replacementDisplayBody
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantRegexRulesTest {
    @Test
    fun appliesIndependentEditsAndRejectsAnEditToAStaleRule() {
        val first = AssistantRegex(id = "first", findRegex = "first")
        val second = AssistantRegex(id = "second", findRegex = "second")
        val initial = RegexTransformer.serializeRules(listOf(first, second))
        val firstDisabled = first.copy(enabled = false)
        val afterFirst = applyRegexRuleEdit(initial, AssistantRegexEdit.Change(first, firstDisabled))
        val afterSecond = applyRegexRuleEdit(afterFirst.json, AssistantRegexEdit.Delete(second))

        assertEquals(AssistantRegexWrite.SAVED, afterFirst.outcome)
        assertEquals(AssistantRegexWrite.SAVED, afterSecond.outcome)
        assertEquals(listOf(firstDisabled), RegexTransformer.decodeRules(afterSecond.json))
        val stale = applyRegexRuleEdit(afterSecond.json, AssistantRegexEdit.Delete(first))
        assertEquals(AssistantRegexWrite.STALE, stale.outcome)
        assertEquals(afterSecond.json, stale.json)
        assertEquals(afterSecond, applyRegexRuleEdit(afterSecond.json, AssistantRegexEdit.Delete(second)))
    }

    @Test
    fun legacyRuleKeepsItsIdentityAndImportedFieldsWhenEdited() {
        val json = """[{"findRegex":"foo","external":{"flag":true}}]"""
        val original = RegexTransformer.decodeRules(json).single()
        assertEquals(original, RegexTransformer.decodeRules(json).single())
        val added = AssistantRegex(id = "new", findRegex = "bar")
        val updated = applyRegexRuleEdit(json, AssistantRegexEdit.Add(added))
        assertEquals(listOf(original, added), RegexTransformer.decodeRules(updated.json))
        val renamed = original.copy(name = "Edited")
        val edited = applyRegexRuleEdit(updated.json, AssistantRegexEdit.Change(original, renamed))
        assertEquals(listOf(renamed, added), RegexTransformer.decodeRules(edited.json))
        assertTrue(edited.json.contains("\"external\":{\"flag\":true}"))
        assertEquals(edited, applyRegexRuleEdit(edited.json, AssistantRegexEdit.Add(added)))
    }

    @Test
    fun malformedOrAmbiguousRulesArePreserved() {
        val malformed = "{broken"
        val duplicate = AssistantRegex(id = "same", findRegex = "foo")
        val ambiguous = RegexTransformer.serializeRules(listOf(duplicate, duplicate.copy(name = "other")))
        val add = AssistantRegexEdit.Add(AssistantRegex(findRegex = "bar"))
        for (text in listOf(malformed, ambiguous)) {
            val result = applyRegexRuleEdit(text, add)
            assertEquals(AssistantRegexWrite.UNREADABLE, result.outcome)
            assertEquals(text, result.json)
        }
    }

    @Test
    fun previewUsesCaptureGroupsAndDistinguishesNoMatchFromRemovingText() = runBlocking {
        val rule = AssistantRegex(findRegex = "(foo)", replaceString = "[\$1]")
        assertEquals(RegexPreview.Replaced("[foo] [foo]", 2), RegexRulePreview.sample(rule, "foo foo"))
        assertEquals(RegexPreview.Replaced("bar", 0), RegexRulePreview.sample(rule, "bar"))
        assertEquals(RegexPreview.Replaced("", 1), RegexRulePreview.sample(rule.copy(replaceString = ""), "foo"))
        assertEquals(RegexPreview.Replaced("a_b", 1), RegexRulePreview.sample(rule.copy(findRegex = " ", replaceString = "_"), "a b"))
        assertEquals(RegexPreview.Replaced("x", 1), RegexRulePreview.sample(rule.copy(findRegex = "^$", replaceString = "x"), ""))
    }

    @Test
    fun validationAndPreviewSurfaceInvalidPatternsReplacementsAndLimits() = runBlocking {
        assertEquals(RegexRuleError.EMPTY_PATTERN, validateRegexRule("", "foo"))
        assertEquals(RegexRuleError.INVALID_PATTERN, validateRegexRule("[", "foo"))
        assertEquals(RegexRuleError.INVALID_REPLACEMENT, validateRegexRule("(foo)", "\$2"))
        assertEquals(RegexRuleError.INVALID_REPLACEMENT, validateRegexRule("foo", "\\"))
        assertNull(validateRegexRule("foo", "\\\$"))
        val rule = AssistantRegex(findRegex = "foo", replaceString = "\${missing}")
        assertEquals(RegexPreview.Invalid(RegexRuleError.INVALID_REPLACEMENT), RegexRulePreview.sample(rule, "foo"))
        assertEquals(RegexPreview.LimitReached, RegexRulePreview.sample(rule, "a".repeat(RegexRulePreview.MAX_SAMPLE_CHARS + 1)))
    }

    @Test
    fun displayRulesTransformTheVisibleBodyWhileTheModelReceivesItsOwnInput() = runBlocking {
        val raw = UIMessage(role = MessageRole.USER, content = "> foo in quote\n\nfoo text")
        val displayRule = AssistantRegex(findRegex = "foo", replaceString = "shown", visualOnly = true, affectingScope = "user")
        val modelRule = AssistantRegex(findRegex = "foo", replaceString = "sent", affectingScope = "user")
        val rules = listOf(displayRule, modelRule)

        assertEquals("shown text", replacementDisplayBody(ChatRegexSource(raw), rules))
        assertNull(replacementDisplayBody(ChatRegexSource(raw.copy(role = MessageRole.ASSISTANT)), rules))
        assertNull(replacementDisplayBody(ChatRegexSource(raw), listOf(displayRule.copy(enabled = false))))
        val request = RegexMessageTransformer().transform(listOf(raw), TransformContext(extras = mapOf("regex_rules" to rules))).single()
        assertEquals("> sent in quote\n\nsent text", request.content)
        assertEquals("> foo in quote\n\nfoo text", raw.content)
    }

    @Test
    fun splitsLongReplacedBodiesWithoutChangingTheMessageUsedByActions() {
        val message = UIMessage(role = MessageRole.ASSISTANT, content = "original")
        val display = "replacement text ".repeat(1100)
        val rows = ChatMessageRenderRows.project(message, isStreaming = false, hasRichContent = false, displayBody = display)

        assertTrue(rows.size > 3)
        assertEquals(display, rows.filter { it.kind == ChatMessageRenderRowKind.Body }.joinToString("") { requireNotNull(it.chunk).text })
        assertTrue(rows.all { it.message?.content == "original" })
    }
}
