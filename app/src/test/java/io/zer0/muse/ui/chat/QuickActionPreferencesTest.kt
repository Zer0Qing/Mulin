package io.zer0.muse.ui.chat

import io.zer0.ai.core.MessageRole
import io.zer0.common.AppJson
import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.data.decodeChatDisplayPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QuickActionPreferencesTest {
    @Test
    fun hidingButtonsDoesNotEraseCustomOrder() {
        val prefs = ChatPreferences(quickActionOrder = listOf("edit", "copy"), showMessageQuickActions = false)
        val restored = decodeChatDisplayPreferences(AppJson.encodeToString(ChatPreferences.serializer(), prefs), legacy = false)
        assertTrue(restored.messageActions(MessageRole.USER).isEmpty())
        assertTrue(restored.messageActions(MessageRole.ASSISTANT).isEmpty())
        assertEquals(listOf(QuickAction.EDIT, QuickAction.COPY), restored.quickActionsInSettings())
        assertEquals(restored.quickActionsInSettings(), restored.copy(showMessageQuickActions = true).messageActions(MessageRole.USER))
    }

    @Test
    fun `legacy preferences retain their assistant flags and the user defaults`() {
        val prefs = AppJson.decodeFromString(ChatPreferences.serializer(), """{"quickActionCopy":false,"quickActionReasoning":true,"quickActionDelete":true}""")
        assertEquals(
            listOf(QuickAction.TRANSLATE, QuickAction.SHARE, QuickAction.REGENERATE, QuickAction.DELETE),
            prefs.quickActionsInSettings(),
        )
        assertEquals(prefs.quickActionsInSettings(), prefs.messageActions(MessageRole.ASSISTANT))
        assertEquals(
            listOf(QuickAction.COPY, QuickAction.REGENERATE, QuickAction.EDIT, QuickAction.DELETE),
            prefs.messageActions(MessageRole.USER),
        )
    }

    @Test
    fun `removing the last shortcut keeps both toolbars empty through serialization`() {
        val prefs = ChatPreferences(quickActionOrder = listOf(QuickAction.COPY.id)).removeQuickAction(QuickAction.COPY)
        val encoded = AppJson.encodeToString(ChatPreferences.serializer(), prefs)
        val restored = AppJson.decodeFromString(ChatPreferences.serializer(), encoded)

        assertTrue(restored.hasCustomQuickActions)
        assertTrue(restored.quickActionsInSettings().isEmpty())
        assertTrue(restored.messageActions(MessageRole.ASSISTANT).isEmpty())
        assertTrue(restored.messageActions(MessageRole.USER).isEmpty())
        assertEquals(listOf(QuickAction.COPY), restored.addQuickAction(QuickAction.COPY).quickActionsInSettings())
    }

    @Test
    fun `old arrangements drop the reasoning shortcut and retain the other actions`() {
        val prefs = decodeChatDisplayPreferences(
            """{"quickActionOrder":["copy","reasoning","edit","multi_select","regenerate","future-action"]}""",
            legacy = false,
        )
        assertEquals(listOf("copy", "edit", "multi_select", "regenerate", "future-action"), prefs.quickActionOrder)
        assertEquals(
            listOf(QuickAction.COPY, QuickAction.EDIT, QuickAction.MULTI_SELECT, QuickAction.REGENERATE),
            prefs.quickActionsInSettings(),
        )
        assertEquals(listOf(QuickAction.COPY, QuickAction.EDIT, QuickAction.REGENERATE), prefs.messageActions(MessageRole.ASSISTANT))
        assertEquals(listOf(QuickAction.COPY, QuickAction.EDIT, QuickAction.REGENERATE), prefs.messageActions(MessageRole.USER))
        assertTrue(ChatPreferences().messageActions(MessageRole.ASSISTANT, hasText = false, canRegenerate = false).isEmpty())
        assertTrue(QuickAction.entries.none { it.id == "reasoning" })
    }

    @Test
    fun `old arrangements containing only reasoning stay custom and empty`() {
        val prefs = decodeChatDisplayPreferences("""{"quickActionOrder":["reasoning"]}""", legacy = false)
        val encoded = AppJson.encodeToString(ChatPreferences.serializer(), prefs)
        val restored = decodeChatDisplayPreferences(encoded, legacy = false)

        assertTrue(restored.hasCustomQuickActions)
        assertTrue(restored.quickActionOrder.isEmpty())
        assertTrue(restored.quickActionsInSettings().isEmpty())
        assertTrue(restored.messageActions(MessageRole.ASSISTANT).isEmpty())
        assertTrue(restored.messageActions(MessageRole.USER).isEmpty())
    }

    @Test
    fun `edits target action ids and preserve unsupported saved actions`() {
        val initial = ChatPreferences(quickActionOrder = listOf("copy", "future-action", "share", "share", "quote"))
        val changed = initial.removeQuickAction(QuickAction.COPY).moveQuickAction(QuickAction.QUOTE, -1)
            .moveQuickAction(QuickAction.COPY, 1).addQuickAction(QuickAction.SHARE).addQuickAction(QuickAction.EDIT)

        assertEquals(listOf("future-action", "quote", "share", "edit"), changed.quickActionOrder)
        assertEquals(listOf(QuickAction.QUOTE, QuickAction.SHARE, QuickAction.EDIT), changed.quickActionsInSettings())
    }

    @Test
    fun `restoring defaults resets legacy overrides and preserves unrelated settings`() {
        val prefs = ChatPreferences(quickActionCopy = false, quickActionDelete = true, showTimestamp = false)
            .removeQuickAction(QuickAction.TRANSLATE).restoreDefaultQuickActions()

        assertTrue(prefs.hasDefaultQuickActions())
        assertEquals(QuickAction.DEFAULT_ORDER, prefs.quickActionsInSettings())
        assertFalse(prefs.showTimestamp)
    }

    @Test
    fun `checklist shortcut is opt in and available only for eligible assistant replies`() {
        val original = ChatPreferences(quickActionOrderCustomized = true)
        val configured = original.addQuickAction(QuickAction.CHECKLIST)
        assertTrue(original.messageActions(MessageRole.ASSISTANT, canSaveChecklist = true).isEmpty())
        assertEquals(listOf(QuickAction.CHECKLIST), configured.messageActions(MessageRole.ASSISTANT, canSaveChecklist = true))
        assertTrue(configured.messageActions(MessageRole.ASSISTANT).isEmpty())
        assertTrue(configured.messageActions(MessageRole.ASSISTANT, hasText = false, canSaveChecklist = true).isEmpty())
        assertTrue(configured.messageActions(MessageRole.USER, canSaveChecklist = true).isEmpty())
    }

    private fun ChatPreferences.messageActions(
        role: MessageRole,
        hasText: Boolean = true,
        canRegenerate: Boolean = true,
        canSaveChecklist: Boolean = false,
    ) = quickActionsForMessage(
        role,
        hasText,
        hasReasoning = true,
        canRegenerate = canRegenerate,
        canSelect = false,
        canSaveChecklist = canSaveChecklist,
    )
}
