package io.zer0.muse.ui.common.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReplyProcessStateTest {
    @Test
    fun explicitlyOpenedStepSurvivesGroupingUntilTheReaderClosesIt() {
        val reading = ReplyProcessExpansion.None.toggleOperation("first")
        val containsOpen = "first" in reading.expandedOperationIds
        assertTrue(reading.isGroupExpanded("search", containsOpen))
        val collapsed = reading.toggleGroup("search", containsOpen)
        assertFalse(collapsed.isGroupExpanded("search", containsOpen))
        assertTrue(collapsed.isOperationExpanded("first"))
        assertTrue(collapsed.toggleGroup("search", containsOpen).isGroupExpanded("search"))
    }

    @Test
    fun reasoningBlocksDefaultToCollapsedAndToggleIndependently() {
        val initial = ReplyProcessExpansion.None
        assertFalse(initial.isReasoningExpanded("first"))
        val toggled = initial.toggleReasoning("first")
        assertTrue(toggled.isReasoningExpanded("first"))
        assertFalse(toggled.isReasoningExpanded("second"))
        assertFalse(toggled.toggleReasoning("first").isReasoningExpanded("first"))
    }

    @Test
    fun activeReasoningCanBeCollapsedAndRestoredToItsDefault() {
        val initial = ReplyProcessExpansion.None
        assertTrue(initial.isReasoningExpanded("live", defaultExpanded = true))
        val collapsed = initial.setReasoningExpanded("live", expanded = false, defaultExpanded = true)
        assertFalse(collapsed.isReasoningExpanded("live", defaultExpanded = true))
        assertTrue("live" in collapsed.collapsedReasoningIds)
        val restored = collapsed.setReasoningExpanded("live", expanded = true, defaultExpanded = true)
        assertTrue(restored.isReasoningExpanded("live", defaultExpanded = true))
        assertTrue(restored.expandedReasoningIds.isEmpty())
        assertTrue(restored.collapsedReasoningIds.isEmpty())
    }

    @Test
    fun groupsAndOperationsKeepSeparateExpansionSets() {
        val initial = ReplyProcessExpansion.None
        val opened = initial.toggleGroup("group:web:a").toggleOperation("op1")
        assertTrue(opened.isGroupExpanded("group:web:a"))
        assertFalse(opened.isGroupExpanded("group:read:b"))
        assertTrue(opened.isOperationExpanded("op1"))
        assertFalse(opened.isOperationExpanded("op2"))
        assertTrue(opened.expandedReasoningIds.isEmpty())
        assertTrue(opened.toggleOperation("op1").expandedOperationIds.isEmpty())
        assertTrue(opened.toggleGroup("group:web:a").expandedGroupIds.isEmpty())
    }

    @Test
    fun defaultExpandedOperationCollapsesAndReturnsWithoutStaleOverrides() {
        val initial = ReplyProcessExpansion.None
        assertTrue(initial.isOperationExpanded("search", defaultExpanded = true))
        val collapsed = initial.setOperationExpanded("search", expanded = false, defaultExpanded = true)
        assertFalse(collapsed.isOperationExpanded("search", defaultExpanded = true))
        assertTrue("search" in collapsed.collapsedOperationIds)
        val reopened = collapsed.setOperationExpanded("search", expanded = true, defaultExpanded = true)
        assertTrue(reopened.isOperationExpanded("search", defaultExpanded = true))
        assertTrue(reopened.expandedOperationIds.isEmpty())
        assertTrue(reopened.collapsedOperationIds.isEmpty())
    }

    @Test
    fun holderTogglesByKindAndUpdatesState() {
        val holder = ReplyProcessExpansionStateHolder()
        holder.toggle(ReplyProcessNodeKind.REASONING, "r1")
        holder.toggle(ReplyProcessNodeKind.GROUP, "g1")
        holder.toggle(ReplyProcessNodeKind.OPERATION, "o1")
        assertTrue(holder.expansion.isReasoningExpanded("r1"))
        assertTrue(holder.expansion.isGroupExpanded("g1"))
        assertTrue(holder.expansion.isOperationExpanded("o1"))
        val replacement = ReplyProcessExpansion.None
        holder.update(replacement)
        assertEquals(replacement, holder.expansion)
    }
}
