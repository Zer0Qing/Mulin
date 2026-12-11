package io.zer0.muse.ui.chat

import io.zer0.ai.core.MessageRole
import io.zer0.common.AppJson
import io.zer0.muse.data.ChatPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QuickActionPreferencesTest {
    @Test
    fun `legacy preferences retain their assistant flags and the user defaults`() {
        val prefs = AppJson.decodeFromString(ChatPreferences.serializer(), """{"quickActionCopy":false,"quickActionDelete":true}""")
        assertEquals(listOf(QuickAction.TRANSLATE, QuickAction.SHARE, QuickAction.REGENERATE, QuickAction.DELETE), prefs.quickActionsInSettings())
        assertEquals(prefs.quickActionsInSettings(), prefs.messageActions(MessageRole.ASSISTANT))
        assertEquals(listOf(QuickAction.COPY, QuickAction.REGENERATE, QuickAction.EDIT, QuickAction.DELETE), prefs.messageActions(MessageRole.USER))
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
        assertEquals(listOf(QuickAction.REASONING), restored.addQuickAction(QuickAction.REASONING).quickActionsInSettings())
    }

    @Test
    fun `new arrangements use the message capabilities and can copy reasoning beside a reply`() {
        val prefs = ChatPreferences(quickActionOrder = listOf("reasoning", "edit", "multi_select", "regenerate"))
        assertEquals(listOf(QuickAction.REASONING, QuickAction.EDIT, QuickAction.REGENERATE), prefs.messageActions(MessageRole.ASSISTANT))
        assertEquals(listOf(QuickAction.EDIT, QuickAction.REGENERATE), prefs.messageActions(MessageRole.USER))
        assertEquals(
            listOf(QuickAction.REASONING),
            ChatPreferences().messageActions(MessageRole.ASSISTANT, hasText = false, canRegenerate = false),
        )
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
    ) = quickActionsForMessage(role, hasText, hasReasoning = true, canRegenerate = canRegenerate,
        canSelect = false, canSaveChecklist = canSaveChecklist)
}
