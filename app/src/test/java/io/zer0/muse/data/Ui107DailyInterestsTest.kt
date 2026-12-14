package io.zer0.muse.data

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.ui.common.Ui106DailyFilter
import io.zer0.muse.ui.common.ui106DailyVisibleEntries
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class Ui107DailyInterestsTest {
    private val store = Ui107DailyInterests.get(ApplicationProvider.getApplicationContext<Application>())
    private val scope = Ui107DailyInterestScope("space-${UUID.randomUUID()}", "assistant")

    @Test
    fun followAndLookupPermissionsAreIndependentAndScoped() = runBlocking {
        store.saveTopic(scope, null, "Chip lab", "74LS151、Address pins")
        val initial = store.profile().topics.single()
        assertNull(initial.webGrant)
        assertEquals(initial.id, store.profile().match("关于７４ＬＳ１５１的测量").single().id)
        assertTrue(store.profile().match("74LS1510").isEmpty())

        store.setWebAccess(scope, initial, permitted = true)
        val grant = store.profile().topics.single()
        assertNotNull(grant.webGrant)
        assertTrue(store.snapshot().profile(scope.spaceId, "another-assistant").topics.isEmpty())
        assertTrue(store.snapshot().profile("another-space", scope.assistantId).topics.isEmpty())

        store.saveTopic(scope, initial.id, initial.name, "Address pins")
        val edited = store.profile().topics.single()
        assertNull(edited.webGrant)
        store.setWebAccess(scope, edited, permitted = true)
        assertNotEquals(grant.webGrant, store.profile().topics.single().webGrant)

        store.setEnabled(scope, false)
        assertFalse(store.profile().allows(initial.id))
        store.setEnabled(scope, true)
        assertTrue(store.profile().allows(initial.id))
        assertNull(store.profile().topics.single().webGrant)
    }

    @Test
    fun inferredFeedbackCanBeUndoneButRemovedTopicCannotBeRevived() = runBlocking {
        val id = "inferred:known"
        val first = 20L
        assertTrue(store.profile().allows(id))
        store.setReduced(scope, id, true, first)
        val reduced = requireNotNull(store.profile().topic(id))
        assertTrue(reduced.reducedUntil > first)
        store.setReduced(scope, id, true, first + 1)
        assertEquals(reduced.reducedUntil, store.profile().topic(id)?.reducedUntil)
        store.setReduced(scope, id, false, first + 1)
        assertNull(store.profile().topic(id))

        store.setBlocked(scope, id, true)
        assertFalse(store.profile().allows(id))
        store.setBlocked(scope, id, false)
        assertTrue(store.profile().allows(id))
        store.setBlocked(scope, id, true)
        store.remove(scope, id)
        store.setBlocked(scope, id, false)
        assertFalse(store.profile().allows(id))
        assertNull(store.profile().topic(id))
    }

    @Test
    fun favoritesBindToSpaceAssistantAndVersionAndIncludeArchivedEntries() = runBlocking {
        val entry = DailyBriefingRecord(
            date = "2026-12-14",
            text = "A local note",
            assistantId = scope.assistantId,
            source = BriefingSource("session", "message", scope.spaceId, "v1"),
            feedKey = "entry",
            placement = BriefingPlacement.ARCHIVED,
        )
        val source = requireNotNull(entry.source)
        store.setSaved(scope.spaceId, entry, saved = true)
        store.setSaved(scope.spaceId, entry, saved = true)
        val saved = store.snapshot()
        assertTrue(saved.isSaved(scope.spaceId, entry))
        assertFalse(saved.isSaved("another-space", entry))
        assertFalse(saved.isSaved(scope.spaceId, entry.copy(assistantId = "another-assistant")))
        assertFalse(saved.isSaved(scope.spaceId, entry.copy(source = source.copy(contentDigest = "v2"))))
        assertFalse(saved.isSaved(scope.spaceId, entry.copy(image = BriefingImageRef(0, "new-image"))))
        val filter = Ui106DailyFilter(savedOnly = true)
        val hidden = entry.copy(placement = BriefingPlacement.HIDDEN)
        assertEquals(listOf(entry), ui106DailyVisibleEntries(listOf(entry, hidden), filter, showFeed = false,
            isSaved = { saved.isSaved(scope.spaceId, it) }))

        store.setSaved(scope.spaceId, entry, saved = false)
        assertFalse(store.snapshot().isSaved(scope.spaceId, entry))
    }

    private suspend fun Ui107DailyInterests.profile() = snapshot().profile(scope.spaceId, scope.assistantId)
}
