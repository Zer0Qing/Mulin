package io.zer0.muse.tools

import io.zer0.muse.data.AgentTeam
import io.zer0.muse.data.assistant.AssistantEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentCapabilityRoutingTest {
    private fun assistant(id: String, name: String, vararg labels: String) =
        AssistantEntity(id, name, capabilitiesJson = AgentCapability.toJson(labels.toList()))

    @Test
    fun customLabelsMatchInChineseAndWithLegacySeparators() {
        val cartographer = assistant("maps", "地图助手", "海图校核")
        val editor = assistant("edit", "Creative desk", "studio_audit")
        val peers = listOf(cartographer, editor)

        val first = AgentRouter.rank("请处理一项海图校核任务", peers, emptyList())
        val second = AgentRouter.rank("Prepare a STUDIO-AUDIT summary", peers, emptyList())
        assertEquals(cartographer.id, first.targetId)
        assertEquals(editor.id, second.targetId)
        assertTrue(first.confidence >= AgentRouter.AUTO_DELEGATION_MIN_CONFIDENCE)
        assertTrue(second.confidence >= AgentRouter.AUTO_DELEGATION_MIN_CONFIDENCE)
        assertFalse(AgentRouter.rank("Open the auditorium", peers, emptyList()).isAvailable)
    }

    @Test
    fun shortEnglishAliasesRequireWordBoundariesAndWorkNextToChinese() {
        val coder = assistant("coding", "Implementation specialist", AgentCapability.CODE)
        val peers = listOf(coder)

        assertFalse(AgentRouter.rank("Update its status", peers, emptyList()).isAvailable)
        assertEquals(coder.id, AgentRouter.rank("用TypeScript实现这个函数", peers, emptyList()).targetId)
        assertEquals(coder.id, AgentRouter.rank("Find the Java error", peers, emptyList()).targetId)
    }

    @Test
    fun specifyingTheWritingLanguageDoesNotPromoteTheTranslator() {
        val translator = assistant("translator", "Language specialist", AgentCapability.TRANSLATION)
        val writer = assistant("writer", "Writing specialist", AgentCapability.WRITING)
        val result = AgentRouter.rank("写一封英文邮件", listOf(translator, writer), emptyList())
        assertEquals(writer.id, result.targetId)
        assertTrue(result.confidence >= AgentRouter.AUTO_DELEGATION_MIN_CONFIDENCE)
    }

    @Test
    fun combinedCapabilitiesCanSelectATeamAndExpiredMembershipCannot() {
        val translator = assistant("translator", "Language specialist", AgentCapability.TRANSLATION)
        val auditor = assistant("audit", "Quality specialist", "厂规复核")
        val peers = listOf(translator, auditor)
        val joint = AgentTeam(id = "joint", name = "联合组", memberIds = peers.map { it.id })
        val missing = AgentTeam(id = "gone", name = "退役小组", memberIds = listOf("deleted"))

        val combined = AgentRouter.rank("翻译这份合同并做厂规复核", peers, listOf(joint, missing))
        assertEquals("team", combined.targetType)
        assertEquals(joint.id, combined.targetId)
        assertEquals(translator.id, AgentRouter.rank("翻译这段话", peers, listOf(joint)).targetId)
        assertFalse(AgentRouter.rank("交给退役小组", peers, listOf(missing)).isAvailable)
    }

    @Test
    fun automaticRoutingKeepsTheCurrentAssistantWhenItIsEquallyQualified() {
        val current = assistant("current", "Current expert", "海图校核")
        val other = assistant("other", "Another expert", "海图校核")
        val result = AgentRouter.rank("做一轮海图校核", listOf(current, other), emptyList(), current.id)
        assertFalse(result.isAvailable)
    }

    @Test
    fun excludesDisabledAssistantsAndTeamsWithoutAnEnabledMember() {
        val disabled = assistant("disabled", "海图校核组", "海图校核").copy(enabled = false)
        val team = AgentTeam(id = "group", name = "海图校核组", memberIds = listOf(disabled.id))
        assertFalse(AgentRouter.rank("交给海图校核组", listOf(disabled), listOf(team)).isAvailable)
    }

    @Test
    fun unicodeNormalizationOnlyChangesMatchingKeysAndEquivalentEditsMerge() {
        val old = listOf("studio_audit", "海图校核")
        val store = old + "并行添加的标签"
        val merged = AgentCapability.mergeEdits(store, old, listOf("STUDIO AUDIT", "场景整理"))

        assertEquals("studio audit", AgentCapability.key("Ｓｔｕｄｉｏ　Ａｕｄｉｔ"))
        assertEquals(listOf("studio_audit", "并行添加的标签", "场景整理"), merged)
        assertEquals(listOf("A/B", "海图校核"), AgentCapability.parseCapabilitiesJson("""["A/B","海图校核"]"""))
        assertEquals(null, AgentCapability.editableLabels("""["code", 3]"""))
    }
}
