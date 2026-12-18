package io.zer0.muse.tools

import io.zer0.muse.data.assistant.PersonaCard
import io.zer0.muse.data.assistant.PersonaCardCodec
import io.zer0.muse.data.assistant.PersonaParse
import io.zer0.muse.data.skill.SkillEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ExportProvenanceTest {

    @Test
    fun `role card export keeps mulin source marker`() {
        val assistant = io.zer0.muse.data.assistant.AssistantEntity(id = "role", name = "阿澈")
        val card = PersonaCardCodec.fromEntity(assistant)
        assertEquals(PersonaCard.SOURCE_MULIN, card.source)

        val encoded = PersonaCardCodec.encode(card)
        assertTrue(encoded.contains("\"source\":\"mulin\""))
        val decoded = PersonaCardCodec.decode(encoded)
        assertTrue(decoded is PersonaParse.Ok)
        assertEquals(PersonaCard.SOURCE_MULIN, (decoded as PersonaParse.Ok).card.source)
    }

    @Test
    fun `old role card without source still decodes`() {
        val decoded = PersonaCardCodec.decode(
            """{"schemaVersion":1,"kind":"muse.persona","name":"旧卡"}""",
        )
        assertTrue(decoded is PersonaParse.Ok)
        assertEquals("", (decoded as PersonaParse.Ok).card.source)
    }

    @Test
    fun `skill export keeps source and stays importable`() {
        val skill = SkillEntity(
            id = "custom_skill",
            name = "自定义技能",
            description = "处理日常文本",
            parametersJson = """{"type":"object","properties":{"path":{"type":"string"}}}""",
            requiredJson = """["path"]""",
            implementationKotlin = "read_file",
            category = "custom",
        )
        val json = SkillImporter.exportToJson(skill)
        assertTrue(json.contains("\"source\":\"mulin\""))
        val parsed = SkillImporter.parse(json)
        assertTrue(parsed is SkillImporter.Result.Ok)
        val reimported = (parsed as SkillImporter.Result.Ok).skill
        assertEquals(skill.id, reimported.id)
        assertEquals(skill.parametersJson, reimported.parametersJson)
        assertEquals(skill.requiredJson, reimported.requiredJson)
        assertEquals(skill.implementationKotlin, reimported.implementationKotlin)
        assertTrue(SkillImporter.exportRecipe(listOf(skill)).contains("\"source\":\"mulin\""))
    }
}
