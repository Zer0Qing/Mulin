package io.zer0.muse.ui.workspace

import org.junit.Assert.assertEquals
import org.junit.Test

class WorkspaceScopeSelectionTest {
    @Test
    fun unchangedSelectionDoesNotRewriteScope() {
        assertEquals(
            SessionScopeSavePlan.Unchanged,
            planSessionScopeSave(restricted = false, selected = emptySet(), initialAllowed = null),
        )
        assertEquals(
            SessionScopeSavePlan.Unchanged,
            planSessionScopeSave(restricted = true, selected = setOf("main"), initialAllowed = setOf("main")),
        )
    }

    @Test
    fun folderChangesSaveOnlyTheSelectedMounts() {
        assertEquals(
            SessionScopeSavePlan.Restricted(setOf("main")),
            planSessionScopeSave(restricted = true, selected = setOf("main"), initialAllowed = null),
        )
        assertEquals(
            SessionScopeSavePlan.Restricted(setOf("main")),
            planSessionScopeSave(
                restricted = true,
                selected = setOf("main"),
                initialAllowed = setOf("main", "docs"),
            ),
        )
        assertEquals(
            SessionScopeSavePlan.Restricted(emptySet()),
            planSessionScopeSave(restricted = true, selected = emptySet(), initialAllowed = null),
        )
    }

    @Test
    fun fileOnlyGrantSurvivesNoOpSaveAndIsReplacedOnlyByExplicitChange() {
        val fileGrant = setOf("@file/report")
        assertEquals(
            SessionScopeSavePlan.Unchanged,
            planSessionScopeSave(restricted = true, selected = emptySet(), initialAllowed = fileGrant),
        )
        assertEquals(
            SessionScopeSavePlan.Unrestricted,
            planSessionScopeSave(restricted = false, selected = emptySet(), initialAllowed = fileGrant),
        )
        assertEquals(
            SessionScopeSavePlan.Restricted(setOf("main")),
            planSessionScopeSave(restricted = true, selected = setOf("main"), initialAllowed = fileGrant),
        )
    }
}
