package io.zer0.muse.ui.settings

import io.zer0.ai.core.ModelReference
import io.zer0.muse.R
import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.ui.chat.LastAssistantModelResolution
import io.zer0.muse.ui.chat.conversationModelSource
import io.zer0.muse.ui.chat.shouldShowComposerSendTarget
import io.zer0.muse.ui.common.forReading
import io.zer0.muse.ui.groupchat.forGroupReading
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Settings141ChatScopeTest {
    @Test
    fun hidingProcessThenRestoringItKeepsEverySavedChoice() {
        val choices = listOf(false, true)
        for (thinking in choices) for (tools in choices) for (model in choices) for (results in choices) {
            val saved = ChatPreferences(
                showProcess = true,
                showMoodBlock = true,
                showReasoning = thinking,
                showToolCallDetails = tools,
                showModelName = model,
                showProcessResults = results,
                showReflectionBlock = true,
                showReasoningReceipt = true,
                agentShowModelName = true,
                agentShowThinking = true,
                forceReasoning = true,
            )
            val quiet = saved.copy(showProcess = false)
            val display = quiet.forReading()
            assertTrue(display.showMoodBlock)
            assertFalse(display.showReasoning)
            assertFalse(display.showToolCallDetails)
            assertFalse(display.showModelName)
            assertFalse(display.showReflectionBlock)
            assertFalse(display.showReasoningReceipt)
            assertFalse(display.agentShowThinking)
            assertTrue(display.agentShowModelName)
            assertTrue(display.forceReasoning)
            assertEquals(results, quiet.showProcessResults)
            assertEquals(saved, quiet.copy(showProcess = true).forReading())
        }
    }

    @Test
    fun groupMoodAndThinkingAreIndependentWhileGroupToolsRequireBothChoices() {
        val choices = listOf(false, true)
        for (process in choices) for (mood in choices) for (thinking in choices) for (tools in choices) {
            val saved = ChatPreferences(
                showProcess = process,
                showMoodBlock = !mood,
                showReasoning = !thinking,
                groupShowMoodBlock = mood,
                groupShowReasoning = thinking,
                showToolCallDetails = tools,
                showModelName = true,
                showReasoningReceipt = true,
            )
            val group = saved.forGroupReading()
            assertEquals(mood, group.showMoodBlock)
            assertEquals(thinking, group.showReasoning)
            assertEquals(thinking && tools, group.showToolCallDetails)
            assertEquals(process, group.showModelName)
            assertEquals(process, group.showReasoningReceipt)
            assertEquals(!mood, saved.forReading().showMoodBlock)
            assertEquals(process && !thinking, saved.forReading().showReasoning)
        }
    }

    @Test
    fun modelSourceFollowsExplicitBindingsEvenWhenTheChoicesCoincide() {
        assertEquals(R.string.settings141_chat_model_session, conversationModelSource(true, "provider", "same"))
        assertEquals(R.string.settings141_chat_model_assistant, conversationModelSource(false, "provider", null))
        assertEquals(R.string.settings141_chat_model_assistant, conversationModelSource(false, null, "same"))
        assertEquals(R.string.settings141_chat_model_default, conversationModelSource(false, " ", null))
    }

    @Test
    fun hidingNextSendHintStillReportsMissingModelAndWorkspaceRevocation() {
        val model = ModelReference("provider", "demo")
        for (missing in listOf(false, true)) for (revoked in listOf(false, true)) {
            assertEquals(
                missing || revoked,
                shouldShowComposerSendTarget(
                    nextModel = model,
                    actual = LastAssistantModelResolution.NoReply,
                    missingModel = missing,
                    workspaceRevoked = revoked,
                    firstUse = true,
                    auxiliaryPending = true,
                    showDisclosure = false,
                ),
            )
        }
    }

    @Test
    fun searchTargetsFollowTheRenderedSectionsAndKeepDistinctTimeControls() {
        assertEquals(
            listOf("chat_message_display", "chat_interaction", "chat_replies", "chat_tools", "chat_resources", "chat_performance"),
            ChatSettingsSection.entries.map { it.key },
        )
        val expected = mapOf(
            ChatSettingsSection.Messages to listOf(
                SettingsSearchFocus.Timestamp, SettingsSearchFocus.TimeFormat, SettingsSearchFocus.Process,
                SettingsSearchFocus.Thinking, SettingsSearchFocus.GroupThinking, SettingsSearchFocus.ToolSteps,
                SettingsSearchFocus.Combine, SettingsSearchFocus.ProcessResults, SettingsSearchFocus.ChatModel,
                SettingsSearchFocus.Expansion, SettingsSearchFocus.ClassicConversationHeader,
            ),
            ChatSettingsSection.Input to listOf(
                SettingsSearchFocus.EnterSend, SettingsSearchFocus.AutoScroll, SettingsSearchFocus.Haptic,
                SettingsSearchFocus.PredictiveBack, SettingsSearchFocus.SendNotice, SettingsSearchFocus.QuickActions,
                SettingsSearchFocus.ReplyNotification,
            ),
            ChatSettingsSection.Replies to listOf(
                SettingsSearchFocus.Streaming, SettingsSearchFocus.FastReply, SettingsSearchFocus.ForceReasoning,
                SettingsSearchFocus.ReasoningLevel,
            ),
            ChatSettingsSection.Tools to listOf(SettingsSearchFocus.ToolRounds, SettingsSearchFocus.CardOutput),
            ChatSettingsSection.Performance to listOf(SettingsSearchFocus.Preferences, SettingsSearchFocus.TokenEstimate),
        )
        expected.forEach { (section, targets) ->
            targets.forEach { assertEquals(it.name, section.key, it.cardKey) }
        }
        assertEquals("page_display", SettingsSearchFocus.BriefingUnread.cardKey)
        assertEquals("chat_style", SettingsSearchFocus.MoodBackground.cardKey)
        assertEquals("chat_style", SettingsSearchFocus.Wallpaper.cardKey)
    }
}
