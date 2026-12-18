package io.zer0.muse.data.groupchat

import org.junit.Assert.assertEquals
import org.junit.Test

class GroupChatKnowledgeTest {
    @Test
    fun explicitDocumentsUseOnlyThePermittedIntersectionInSelectionOrder() {
        val selected = listOf("second", "first", "other-library")
        assertEquals(selected, groupSelectedKnowledgeScope(selected, permitted = null))
        assertEquals(listOf("second", "first"), groupSelectedKnowledgeScope(selected, listOf("first", "second", "unselected")))
        assertEquals(emptyList<String>(), groupSelectedKnowledgeScope(selected, listOf("unselected")))
        assertEquals(emptyList<String>(), groupSelectedKnowledgeScope(selected, emptyList()))
    }
}
