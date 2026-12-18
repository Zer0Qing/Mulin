package io.zer0.muse.ui.screen

import io.zer0.muse.data.skill.SkillEntity
import io.zer0.muse.data.skill.extractSkillListPurpose
import io.zer0.muse.data.skill.listPurpose
import org.junit.Assert.assertEquals
import org.junit.Test

class SkillDescriptionPurposeTest {
    @Test
    fun plainDescriptionsKeepTheirMeaningAcrossLanguages() {
        val descriptions = listOf(
            "对比这些参数的历史变化，找出可能的原因。",
            "Parameters changed between runs, so this explains the differences.",
            "Notes: list the decisions from the last meeting.",
            "L’usage des chiffres varie selon le document.",
            "Busca decisiones sin resolver en las actas.",
            "Собирает решения за неделю и сравнивает их.",
            "متابعة القرارات التي لم تُحسم في الاجتماع.",
            "「引数」の訳し方を説明する。",
            "Resumo de decisões da última reunião.",
        )
        descriptions.forEach { assertEquals(it, extractSkillListPurpose(it)) }
        assertEquals("Ayuda a preparar actas.", extractSkillListPurpose("Uso: Ayuda a preparar actas."))
        assertEquals("", extractSkillListPurpose("Usage: find_decisions(query)", callableNames = setOf("find_decisions")))
    }

    @Test
    fun explicitPurposeCanFollowTechnicalInstructionsInSupportedLanguages() {
        val descriptions = listOf(
            "参数：query 为搜索词。\n用途：查找过往决议。" to "查找过往决议。",
            "**Parameters:** query is mandatory.\n**Purpose:** Find past decisions." to "Find past decisions.",
            "引数：query を指定します。\n用途：過去の決定事項を探す。" to "過去の決定事項を探す。",
            "매개 변수: query를 입력합니다.\n용도: 이전 결정 찾기." to "이전 결정 찾기.",
            "Parámetros: query es obligatorio.\nResumen: Busca decisiones anteriores." to "Busca decisiones anteriores.",
            "Параметры: укажите query.\nНазначение: Поиск прошлых решений." to "Поиск прошлых решений.",
            "Parâmetros: informe query.\nFinalidade: Buscar decisões anteriores." to "Buscar decisões anteriores.",
        )
        descriptions.forEach { (description, purpose) -> assertEquals(purpose, extractSkillListPurpose(description)) }
    }

    @Test
    fun existingPurposeDoesNotIncludeAFollowingParameterSection() {
        assertEquals(
            "Find past decisions.",
            extractSkillListPurpose("Find past decisions. Parameters: query (string), limit (integer)."),
        )
        assertEquals(
            "整理会议决议。\n按负责人与截止时间分组。",
            extractSkillListPurpose("整理会议决议。\n按负责人与截止时间分组。\n用法：传 meeting_id 后调用。"),
        )
    }

    @Test
    fun schemaNamesAndCallableNameIdentifyTechnicalLinesWithoutAHeading() {
        val entity = SkillEntity(
            id = "decisions",
            name = "Decision finder",
            implementationKotlin = "plugin:notes:find_decisions",
            parametersJson = """{"properties":{"query":{"type":"string"},"limit":{"type":"integer"}}}""",
            description = "find_decisions(query, limit)\n- query: search text\nlimit: maximum result count",
        )
        assertEquals("", entity.listPurpose())
        assertEquals(
            "Find earlier decisions for your meeting.",
            entity.copy(description = entity.description + "\n\nFind earlier decisions for your meeting.").listPurpose(),
        )
        assertEquals(
            "List meeting decisions and explain how the query is applied.",
            entity.copy(description = "List meeting decisions and explain how the query is applied.").listPurpose(),
        )
    }

    @Test
    fun explicitArgumentDirectionsAreTechnicalOnlyWithARealCodeIdentifier() {
        val schema = setOf("record_id", "query", "budget")
        assertEquals("", extractSkillListPurpose("Pass `query` to the search tool.", parameterNames = { schema }))
        assertEquals("", extractSkillListPurpose("调用时传入 record_id。", parameterNames = { schema }))
        assertEquals(
            "Set budget goals for the next quarter.",
            extractSkillListPurpose("Set budget goals for the next quarter.", parameterNames = { schema }),
        )
        assertEquals(
            "Pass the draft to a reviewer.",
            extractSkillListPurpose("Pass the draft to a reviewer.", parameterNames = { schema }),
        )
    }

    @Test
    fun fencedCodeAndNestedRawJsonDoNotBecomeSummaries() {
        val fenced = "~~~json\n{\"query\":\"notes\"}\n~~~"
        val rawJson = "{\n  \"properties\": {\n    \"query\": {\"description\":\"closing brace }\"}\n  }\n}"
        assertEquals("", extractSkillListPurpose(fenced))
        assertEquals("", extractSkillListPurpose(rawJson))
        assertEquals("Busca acuerdos.", extractSkillListPurpose("$fenced\n$rawJson\n\nBusca acuerdos."))
    }

    @Test
    fun invalidSchemaKeepsOrdinaryDescriptionsAndSkipsExplicitTechnicalSections() {
        val entity = SkillEntity("broken", "Notes", "Syntax:\nRun the command with a query.", parametersJson = "{")
        assertEquals("", entity.listPurpose())
        assertEquals("Make notes more readable.", entity.copy(description = "Make notes more readable.").listPurpose())
    }

    @Test
    fun loadsParameterNamesOnlyWhenSyntaxNeedsThemAndAtMostOnce() {
        var reads = 0
        val load = {
            reads += 1
            setOf("record_id", "query")
        }

        assertEquals("Summarize the notes.", extractSkillListPurpose("Summarize the notes.", parameterNames = load))
        assertEquals("", extractSkillListPurpose("Parameters: Provide a record identifier.", parameterNames = load))
        assertEquals(0, reads)

        val description = "record_id: stable identifier\nquery: search phrase\n\nFind previous decisions."
        assertEquals("Find previous decisions.", extractSkillListPurpose(description, parameterNames = load))
        assertEquals(1, reads)
    }

    @Test
    fun boundsDescriptionScanningAndKeepsTheSummaryWithinItsCharacterBudget() {
        val prose = "a".repeat(383)
        assertEquals(prose, extractSkillListPurpose(prose + "💬" + "b".repeat(10_000)))

        val longLine = "Parameters: " + "x".repeat(3_000) + ". Purpose: Outside the character window."
        assertEquals("", extractSkillListPurpose(longLine))

        val extraLines = "Parameters:\n" + "query: mandatory\n".repeat(40) + "Purpose: Outside the line window."
        assertEquals("", extractSkillListPurpose(extraLines))
    }

    @Test
    fun oversizedSchemaKeepsProseAndCanStillSkipAnExplicitParameterSection() {
        val largeSchema = """{"properties":{"query":{"description":"${"x".repeat(18_000)}"}}}"""
        val skill = SkillEntity(
            id = "large",
            name = "Notes",
            description = "Parameters: query is mandatory.\nPurpose: Find notes.",
            parametersJson = largeSchema,
        )
        assertEquals("Find notes.", skill.listPurpose())
        assertEquals("Make notes readable.", skill.copy(description = "Make notes readable.").listPurpose())
    }
}
