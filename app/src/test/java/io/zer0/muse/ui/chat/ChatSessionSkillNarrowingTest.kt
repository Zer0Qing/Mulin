package io.zer0.muse.ui.chat

import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.skill.SkillEntity
import io.zer0.muse.tools.ToolSchemaRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatSessionSkillNarrowingTest {
    private val skills = listOf(skill("skill-a"), skill("skill-b"), skill("skill-c"))

    @Test
    fun emptySessionOverrideInheritsAssistantFilter() {
        val assistant = AssistantEntity(id = "a", name = "A", skillIdsJson = """["skill-a","skill-b"]""")
        val criteria = ToolSchemaRules.criteriaFor(assistant)
        val inherited = ChatStreamCoordinator.narrowSessionSkillCriteria(criteria, "[]")
        assertEquals(criteria, inherited)
        assertEquals(setOf("skill-a", "skill-b"), selected(inherited).map { it.id }.toSet())

        val nullOverride = ChatStreamCoordinator.narrowSessionSkillCriteria(criteria, null)
        assertEquals(criteria, nullOverride)
        // 助手未限制时，会话空覆盖仍保持“全部启用技能”。
        val unrestricted = ChatStreamCoordinator.narrowSessionSkillCriteria(ToolSchemaRules.criteriaFor(null), "[]")
        assertEquals(setOf("skill-a", "skill-b", "skill-c"), selected(unrestricted).map { it.id }.toSet())
    }

    @Test
    fun sessionOverrideOnlyNarrowsAssistantSkills() {
        val assistant = AssistantEntity(id = "a", name = "A", skillIdsJson = """["skill-a","skill-b"]""")
        val criteria = ToolSchemaRules.criteriaFor(assistant)

        val narrowed = ChatStreamCoordinator.narrowSessionSkillCriteria(criteria, """["skill-b"]""")
        assertEquals(setOf("skill-b"), selected(narrowed).map { it.id }.toSet())

        // 会话要求助手未绑定的技能：不能扩大助手权限。
        val widen = ChatStreamCoordinator.narrowSessionSkillCriteria(criteria, """["skill-a","skill-c"]""")
        assertEquals(setOf("skill-a"), selected(widen).map { it.id }.toSet())

        val disjoint = ChatStreamCoordinator.narrowSessionSkillCriteria(criteria, """["skill-c"]""")
        assertTrue(selected(disjoint).isEmpty())
        assertFalse(ToolSchemaRules.skillSelected("skill-c", emptySet(), disjoint))
        assertFalse(ToolSchemaRules.skillSelected("skill-a", emptySet(), disjoint))
        assertFalse(ToolSchemaRules.skillSelected("skill-b", emptySet(), disjoint))
    }

    @Test
    fun sessionOverrideNarrowsWhenAssistantHasNoSkillRestriction() {
        val criteria = ToolSchemaRules.criteriaFor(AssistantEntity(id = "a", name = "A"))
        val narrowed = ChatStreamCoordinator.narrowSessionSkillCriteria(criteria, """["skill-c"]""")
        assertEquals(setOf("skill-c"), selected(narrowed).map { it.id }.toSet())
        assertFalse(ToolSchemaRules.skillSelected("skill-a", emptySet(), narrowed))
    }

    @Test
    fun malformedOverrideDisablesSkillsInsteadOfInheriting() {
        val assistant = AssistantEntity(id = "a", name = "A", skillIdsJson = """["skill-a"]""")
        val criteria = ToolSchemaRules.criteriaFor(assistant)
        val malformed = ChatStreamCoordinator.narrowSessionSkillCriteria(criteria, "not-json")
        assertTrue(malformed.skillsDisabledBySession)
        assertTrue(malformed.sessionSkillIds.isNullOrEmpty())
        assertEquals(setOf("skill-a"), malformed.configuredSkillIds)
        assertTrue(selected(malformed).isEmpty())
        assertFalse(ToolSchemaRules.skillSelected("skill-a", emptySet(), malformed))

        // 结构不合法（非字符串数组）同样明确禁用。
        val wrongShape = ChatStreamCoordinator.narrowSessionSkillCriteria(criteria, """{"skillIds":["skill-a"]}""")
        assertTrue(wrongShape.skillsDisabledBySession)
        assertTrue(selected(wrongShape).isEmpty())
    }

    @Test
    fun sessionOverrideNeverUsesPlaceholderIdsAndKeepsAssistantBinding() {
        val assistant = AssistantEntity(id = "a", name = "A", skillIdsJson = """["skill-a","skill-b"]""")
        val criteria = ToolSchemaRules.criteriaFor(assistant)
        val narrowed = ChatStreamCoordinator.narrowSessionSkillCriteria(criteria, """["skill-b"]""")
        assertEquals(setOf("skill-b"), narrowed.sessionSkillIds)
        assertEquals(setOf("skill-a", "skill-b"), narrowed.configuredSkillIds)
        assertFalse(narrowed.skillsDisabledBySession)
        assertFalse(narrowed.sessionSkillIds.orEmpty().any { it.startsWith("\u0000") })
        // 只收窄不扩大：助手未绑定的技能仍不可选。
        assertFalse(ToolSchemaRules.skillSelected("skill-c", emptySet(), narrowed))
    }

    @Test
    fun savedSessionSkillsCarryOverToExecutionSideCriteria() {
        val assistant = AssistantEntity(id = "a", name = "A", skillIdsJson = """["skill-a","skill-b"]""")
        val narrowed = ChatStreamCoordinator.narrowSessionSkillCriteria(ToolSchemaRules.criteriaFor(assistant), """["skill-b"]""")
        val execution = ToolSchemaRules.criteriaFor(assistant)
        val applied = ToolSchemaRules.applySavedSessionSkills(execution, narrowed)
        assertFalse(ToolSchemaRules.skillSelected("skill-a", emptySet(), applied))
        assertTrue(ToolSchemaRules.skillSelected("skill-b", emptySet(), applied))
        // 未登记会话收窄时保持原样。
        assertEquals(execution, ToolSchemaRules.applySavedSessionSkills(execution, null))
        val disabled = ToolSchemaRules.applySavedSessionSkills(
            execution,
            ChatStreamCoordinator.narrowSessionSkillCriteria(execution, "not-json"),
        )
        assertFalse(ToolSchemaRules.skillSelected("skill-a", emptySet(), disabled))
    }

    @Test
    fun assistantManageDeleteIsNeverExposedAsExecutable() {
        assertFalse(ToolSchemaRules.localSelected("assistant_manage_delete", ToolSchemaRules.Criteria()))
        assertFalse(
            ToolSchemaRules.localSelected(
                "assistant_manage_delete",
                ToolSchemaRules.Criteria(configuredToolIds = setOf("assistant_manage_delete")),
            ),
        )
    }

    private fun selected(criteria: ToolSchemaRules.Criteria): List<SkillEntity> =
        ToolSchemaRules.selectSkills(skills, emptySet(), criteria)

    private fun skill(id: String) = SkillEntity(id = id, name = id, description = "synthetic")
}
