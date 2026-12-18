package io.zer0.muse.data.assistant

import io.zer0.muse.context.ContextBudget
import io.zer0.muse.context.ContextSection
import io.zer0.muse.transformer.moodFormatFallback
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class DefaultPersonaTemplateTest {
    @Test
    fun freshSeedsSelectLanguageAndAssetsMatchTheirFallbacks() {
        assertEquals(DefaultPersonaTemplate.ZH, DefaultPersonaTemplate.forNewAssistant("zh-Hant", "en-US"))
        assertEquals(DefaultPersonaTemplate.ZH, DefaultPersonaTemplate.forNewAssistant("system", "zh-SG"))
        assertEquals(DefaultPersonaTemplate.EN, DefaultPersonaTemplate.forNewAssistant("en-GB", "zh"))
        assertEquals(DefaultPersonaTemplate.EN, DefaultPersonaTemplate.forNewAssistant("ja", "zh"))
        assertEquals(DefaultPersonaTemplate.EN, DefaultPersonaTemplate.forNewAssistant(null, "en-US"))
        for (template in DefaultPersonaTemplate.entries) {
            val text = asset(template.assetPath).trimEnd()
            assertEquals(template.fallback, text)
            assertTrue(text.contains("{{char}}"))
            assertTrue(text.contains("{{user_name}}"))
            assertNull(DefaultPersonaTemplate.matchLegacy(text))
            assertEquals(moodFormatFallback(template.language), asset("prompt_templates/mood_format_${template.language}.prompt").trimEnd())
        }
    }

    @Test
    fun knownLegacyTemplatesMatchAcrossLineEndingsWithoutMatchingEdits() {
        for (template in DefaultPersonaTemplate.entries) {
            for (version in 2..6) {
                val old = asset("prompt_templates/legacy/default_persona_${template.language}_v$version.prompt")
                assertEquals(template, DefaultPersonaTemplate.matchLegacy(old))
                assertEquals(template, DefaultPersonaTemplate.matchLegacy(old.replace("\n", "\r\n")))
                assertNull(DefaultPersonaTemplate.matchLegacy(old + " "))
                assertNull(DefaultPersonaTemplate.matchLegacy(" $old"))
            }
        }
        val oldZh = "你是 {{char}}，{{user_name}} 的灵感伙伴。"
        assertEquals(DefaultPersonaTemplate.ZH, DefaultPersonaTemplate.matchLegacy(oldZh))
        assertEquals(DefaultPersonaTemplate.ZH, DefaultPersonaTemplate.matchLegacy("$oldZh\n"))
        assertEquals(
            DefaultPersonaTemplate.EN,
            DefaultPersonaTemplate.matchLegacy("You are {{char}}, {{user_name}}'s creative companion.\n"),
        )
        assertNull(DefaultPersonaTemplate.matchLegacy(""))
        assertNull(DefaultPersonaTemplate.matchLegacy(" \n "))
    }

    @Test
    fun systemBudgetKeepsTheEntirePersonaBeforeAnOverlongTail() {
        val budget = ContextBudget()
        val section = ContextSection.SYSTEM_PROMPT
        val longTail = "x".repeat(ContextBudget.DEFAULT_LIMITS.getValue(section))
        for (template in DefaultPersonaTemplate.entries) {
            val leadingSections = "Platform declaration\n\n---\n\n${template.fallback}\n\n---\n\n"
            val normal = leadingSections + "Preference and task details"
            assertEquals(normal, budget.clampText(section, normal))
            val clamped = budget.clamp(section, leadingSections + longTail)
            assertTrue(clamped.truncated)
            assertTrue(clamped.text.startsWith(leadingSections))
            assertFalse(clamped.text.endsWith(longTail))
        }
    }

    private fun asset(path: String): String = listOf(File("src/main/assets", path), File("app/src/main/assets", path))
        .first(File::isFile).readText().replace("\r\n", "\n")
}
