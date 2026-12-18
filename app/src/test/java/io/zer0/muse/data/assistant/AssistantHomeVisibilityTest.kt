package io.zer0.muse.data.assistant

import io.zer0.muse.data.HomeLayoutMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantHomeVisibilityTest {
    @Test fun unsetKeepsAllThreeExistingLayoutDefaults() {
        assertTrue(assistantListedOnHome(HomeLayoutMode.DRAWER, enabled = true, override = null))
        assertTrue(assistantListedOnHome(HomeLayoutMode.DRAWER, enabled = false, override = null))
        assertTrue(assistantListedOnHome(HomeLayoutMode.MUSE_CLASSIC, enabled = true, override = null))
        assertFalse(assistantListedOnHome(HomeLayoutMode.MUSE_CLASSIC, enabled = false, override = null))
        assertFalse(assistantListedOnHome(HomeLayoutMode.CLASSIC, enabled = true, override = null))
    }

    @Test fun explicitChoiceAppliesInEachLayoutAndDisableDoesNotDiscardIt() {
        for (layout in HomeLayoutMode.entries) {
            assertTrue(assistantVisibleOnHome(layout, enabled = true, override = true))
            assertFalse(assistantVisibleOnHome(layout, enabled = true, override = false))
            assertFalse(assistantVisibleOnHome(layout, enabled = false, override = true))
            assertTrue(assistantVisibleOnHome(layout, enabled = true, override = true))
        }
    }

    @Test fun firstReadFailureUsesLayoutDefaultsForExactlyTheRequestedOwners() {
        val first = AssistantOpeningOwner("first", 10)
        val other = AssistantOpeningOwner("other", 10)
        val initial = HomeVisibilitySnapshot()
        assertFalse(initial.isResolved(first))
        val fallback = initial.withFailure(setOf(first))
        assertTrue(fallback.isResolved(first))
        assertNull(fallback.overrideFor(first))
        assertFalse(fallback.isResolved(other))
        assertTrue(assistantListedOnHome(HomeLayoutMode.DRAWER, true, fallback.overrideFor(first)))
        assertFalse(assistantListedOnHome(HomeLayoutMode.CLASSIC, true, fallback.overrideFor(first)))
    }

    @Test fun failureKeepsOnlyKnownCurrentOwnersAndNeverUsesAnEarlierIdentity() {
        val first = AssistantOpeningOwner("first", 10)
        val old = AssistantOpeningOwner("replaceable", 10)
        val replacement = old.copy(createdAt = 20)
        val initial = HomeVisibilitySnapshot().withRead(setOf(first, old), mapOf(first to false, old to false))
        val fallback = initial.withFailure(setOf(first, replacement))
        assertEquals(false, fallback.overrideFor(first))
        assertTrue(fallback.isResolved(replacement))
        assertNull(fallback.overrideFor(replacement))
        assertFalse(fallback.isResolved(old))
        assertNull(fallback.overrideFor(old))
        val recovered = fallback.withRead(setOf(first, replacement), mapOf(replacement to true))
        assertNull(recovered.overrideFor(first))
        assertEquals(true, recovered.overrideFor(replacement))
    }

    @Test fun brieflyLeavingTheOwnerListDoesNotForgetThatSameAssistantsKnownChoice() {
        val first = AssistantOpeningOwner("first", 10)
        val other = AssistantOpeningOwner("other", 10)
        val initial = HomeVisibilitySnapshot().withRead(setOf(first, other), mapOf(other to false))
        val whileAway = initial.withRead(setOf(first), emptyMap())
        assertNull(whileAway.overrideFor(other))
        assertEquals(false, whileAway.withFailure(setOf(first, other)).overrideFor(other))
        assertNull(whileAway.withRead(setOf(first, other), emptyMap()).overrideFor(other))
    }

    @Test fun preferenceKeyUsesOnlyThisAssistantAndItsCreationIdentity() {
        val first = AssistantOpeningOwner("first", 10)
        val other = AssistantOpeningOwner("second", 10)
        val keys = androidx.datastore.preferences.core.preferencesOf(first.homeVisibilityKey() to false, other.homeVisibilityKey() to true)
        assertEquals(false, keys[first.copy().homeVisibilityKey()])
        assertEquals(true, keys[other.copy().homeVisibilityKey()])
        assertNotEquals(first.homeVisibilityKey(), first.copy(createdAt = 11).homeVisibilityKey())
    }
}
