package io.zer0.muse.ui.settings

import io.zer0.muse.R
import io.zer0.muse.data.terms.SessionTermEntity
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsScopeBoundariesTest {
    @Test
    fun confirmationDoesNotChangeTheScopeShownForATerm() {
        val session = SessionTermEntity(
            term = "sample",
            sessionId = "conversation",
            assistantId = "new-task-default",
            firstSeenAt = 1L,
            lastSeenAt = 1L,
        )
        assertEquals(R.string.settings141_scope_term_session, termScopeTitle(session))
        assertEquals(R.string.settings141_scope_term_session, termScopeTitle(session.copy(confirmed = true)))
        assertEquals(
            R.string.settings_session_terms_scope_assistant,
            termScopeTitle(session.copy(scope = SessionTermEntity.SCOPE_ASSISTANT)),
        )
    }

    @Test
    fun senderIdIsCarriedAcrossNavigationAndNeverInferredFromListOrder() {
        val agent = source("settings/AgentSettingsPage")
        val graph = source("navigation/SettingsNavGraph")
        val directives = source("settings/AgentDirectivesPage")
        assertTrue(agent.contains("onOpenDirectives(sender.id)"))
        assertTrue(graph.contains("SettingsReminderDirectivesRoute(id)"))
        assertTrue(graph.contains("initialAssistantId = entry.toRoute<SettingsReminderDirectivesRoute>().assistantId"))
        assertTrue(directives.contains("rememberSaveable(initialAssistantId)"))
        assertTrue(directives.contains("draftOwner == agentId"))
        assertFalse(agent.contains("assistants?.firstOrNull()"))
    }

    @Test
    fun quickLinkAndDetailShareTheMasterSwitchAndOnlyOneManualSendAction() {
        val agent = source("settings/AgentSettingsPage")
        assertEquals(1, agent.split("key = \"proactive_enabled\"").size - 1)
        assertEquals(1, agent.split("proactiveScheduler.runCycle(").size - 1)
        assertTrue(agent.contains("onClick = onOpenProactive"))
        assertTrue(agent.contains("onClick = onOpenUserInbox"))
        assertTrue(agent.contains("onClick = onOpenKeepAlive"))
        assertTrue(agent.contains("if (!chatPrefs.showProcess)"))
        assertTrue(agent.contains("settings.saveShowBotExecutionDetails(visible)"))
    }

    @Test
    fun destructiveActionsNameTheObjectAndKeepSeparateCallbacks() {
        val connectors = source("settings/ConnectorSettingsPage")
        val mcp = source("settings/McpSection")
        val channel = source("channel/ChannelHubScreen")
        assertTrue(connectors.contains("settings141_scope_delete_connector_effect, cfg.name"))
        assertFalse(connectors.contains("channel_delete_confirm"))
        assertFalse(connectors.contains("channel_edit_title"))
        assertTrue(connectors.contains("store.disconnect(cfg)"))
        assertTrue(connectors.contains("connectors.filterNot { it.id == cfg.id }"))
        assertTrue(mcp.contains("settings141_scope_delete_mcp_effect, serverName"))
        assertFalse(mcp.contains("provider_plugins_delete_confirm_named"))
        assertTrue(mcp.contains("state.registry.removeServer(server.id)"))
        assertTrue(channel.contains("manager.unlinkOwner(cfg)"))
        assertTrue(channel.contains("manager.disconnectAccount(cfg)"))
    }

    private fun source(page: String): String {
        val path = "src/main/java/io/zer0/muse/ui/$page.kt"
        return listOf(File(path), File("app/$path")).first { it.isFile }.readText()
    }
}
