package io.zer0.muse.data.assistant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RoleExportPreviewTest {

    @Test
    fun `preview lists identity skills images and memories without private content`() {
        val assistant = AssistantEntity(
            id = "role-1",
            name = "阿澈",
            summary = "冷静",
            systemPrompt = "少说多做",
            skillIdsJson = """["s1","s2"]""",
            toolIdsJson = """["web_search"]""",
            customHeadersJson = """{"Authorization":"Bearer sk-secret-value"}""",
            providerId = "prov-local",
            modelId = "model-local",
            messageCount = 321,
        )

        val preview = RoleExportPolicy.preview(assistant, avatarIncluded = true, memoryEntries = 4)

        assertEquals(1, preview.identity)
        assertEquals(0, preview.skills)
        assertEquals(1, preview.images)
        assertEquals(0, preview.memories)
        assertEquals(2, preview.excludedSkills)
        assertEquals(4, preview.excludedMemories)
        assertTrue(preview.excludedCredentials)
        assertEquals(2, preview.includedTotal)

        val card = PersonaCardCodec.encode(PersonaCardCodec.fromEntity(assistant))
        assertFalse("凭据不能进角色卡", card.contains("sk-secret-value"))
        assertFalse("本机模型绑定不能进角色卡", card.contains("prov-local"))
        assertFalse("技能本地引用不能进角色卡", card.contains("s1"))
        assertFalse("工具本地绑定不能进角色卡", card.contains("web_search"))
    }

    @Test
    fun `blank persona and no avatar reports zero included items`() {
        val assistant = AssistantEntity(id = "empty", name = "", summary = "", systemPrompt = "")

        val preview = RoleExportPolicy.preview(assistant, avatarIncluded = false)

        assertEquals(0, preview.identity)
        assertEquals(0, preview.images)
        assertEquals(0, preview.includedTotal)
        assertFalse(preview.excludedCredentials)
    }

    @Test
    fun `malformed skill list is treated as no bound skills`() {
        val assistant = AssistantEntity(id = "bad", name = "bad", skillIdsJson = "not-json")

        assertEquals(0, RoleExportPolicy.preview(assistant, avatarIncluded = false).excludedSkills)
    }

    @Test
    fun `preview itself never carries private values`() {
        val assistant = AssistantEntity(
            id = "role-2",
            name = "阿澈",
            customHeadersJson = """{"Authorization":"Bearer sk-top-secret"}""",
            providerId = "prov-secret-id",
            modelId = "model-secret-id",
            toolIdsJson = """["private_tool"]""",
        )

        val preview = RoleExportPolicy.preview(assistant, avatarIncluded = false, memoryEntries = 3)
        val rendered = preview.toString()

        assertFalse(rendered.contains("sk-top-secret"))
        assertFalse(rendered.contains("prov-secret-id"))
        assertFalse(rendered.contains("model-secret-id"))
        assertFalse(rendered.contains("private_tool"))
        assertTrue(preview.excludedCredentials)
    }
}
