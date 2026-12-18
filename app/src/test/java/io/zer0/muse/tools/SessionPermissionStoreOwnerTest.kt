package io.zer0.muse.tools

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class SessionPermissionStoreOwnerTest {
    private val ownerA = SessionPermissionStore.SessionPermissionOwner("space-a", "assistant-a")
    private val ownerB = SessionPermissionStore.SessionPermissionOwner("space-b", "assistant-a")
    private val ownerC = SessionPermissionStore.SessionPermissionOwner("space-a", "assistant-b")

    @Test
    fun pureResolutionChecksOwnerAndChildInheritance() {
        val store = SessionPermissionStore(mockContext())
        val stored = SessionPermissionStore.StoredModes(
            modes = mapOf(
                "parent" to SessionPermissionMode.TRUSTED,
                "legacy" to SessionPermissionMode.TRUSTED,
            ),
            owners = mapOf("parent" to ownerA),
        )

        assertEquals(SessionPermissionMode.TRUSTED, store.resolveStoredMode(stored, "parent", SessionPermissionMode.ASK, ownerA, null))
        assertEquals(SessionPermissionMode.ASK, store.resolveStoredMode(stored, "parent", SessionPermissionMode.ASK, ownerB, null))
        assertEquals(SessionPermissionMode.ASK, store.resolveStoredMode(stored, "parent", SessionPermissionMode.ASK, ownerC, null))
        assertEquals(SessionPermissionMode.ASK, store.resolveStoredMode(stored, "parent", SessionPermissionMode.ASK, null, null))
        // 旧的无归属记录在按上下文校验的读取下不再命中，避免跨工作区沿用 TRUSTED。
        assertEquals(SessionPermissionMode.ASK, store.resolveStoredMode(stored, "legacy", SessionPermissionMode.ASK, ownerA, null))
        // 子会话无自身记录时继承父会话；父会话记录须与当前上下文一致。
        assertEquals(SessionPermissionMode.TRUSTED, store.resolveStoredMode(stored, "child", SessionPermissionMode.ASK, ownerA, "parent"))
        assertEquals(SessionPermissionMode.ASK, store.resolveStoredMode(stored, "child", SessionPermissionMode.ASK, ownerB, "parent"))
        assertEquals(SessionPermissionMode.ASK, store.resolveStoredMode(stored, "child", SessionPermissionMode.ASK, ownerA, null))
        // 子会话自身有记录时以自身为准，不被父会话覆盖。
        val withChild = stored.copy(modes = stored.modes + ("child" to SessionPermissionMode.STRICT), owners = stored.owners + ("child" to ownerA))
        assertEquals(SessionPermissionMode.STRICT, store.resolveStoredMode(withChild, "child", SessionPermissionMode.ASK, ownerA, "parent"))
        assertEquals(SessionPermissionMode.ASK, store.resolveStoredMode(withChild, "child", SessionPermissionMode.ASK, ownerB, "parent"))
    }

    @Test
    fun storedModeRoundTripKeepsOwnerBindingAndClearsBoth() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = SessionPermissionStore(context)
        store.setMode("session-a", SessionPermissionMode.TRUSTED, ownerA)
        store.setMode("session-b", SessionPermissionMode.STRICT, ownerC)

        assertEquals(SessionPermissionMode.TRUSTED, store.getMode("session-a", SessionPermissionMode.ASK, ownerA))
        assertEquals(SessionPermissionMode.ASK, store.getMode("session-a", SessionPermissionMode.ASK, ownerB))
        assertEquals(SessionPermissionMode.ASK, store.getMode("session-a", SessionPermissionMode.ASK, ownerC))
        assertEquals(SessionPermissionMode.STRICT, store.getMode("session-b", SessionPermissionMode.ASK, ownerC))
        assertEquals(SessionPermissionMode.TRUSTED, store.getMode("session-a"))

        store.clearModes(setOf("session-a"))
        assertEquals(SessionPermissionMode.ASK, store.getMode("session-a", SessionPermissionMode.ASK, ownerA))
        assertEquals(SessionPermissionMode.STRICT, store.getMode("session-b", SessionPermissionMode.ASK, ownerC))
        assertEquals(SessionPermissionMode.STRICT, store.getMode("session-b"))
    }

    @Test
    fun productionLookupRevokesOldTrustIncludingTemporaryGrants() = runBlocking {
        var actual: SessionPermissionStore.SessionPermissionOwner? = ownerA
        val store = SessionPermissionStore(mockContext()) { actual }
        val id = "owned-test"
        store.setMode(id, SessionPermissionMode.TRUSTED)
        store.allowToolForSession(id, "example")
        assertEquals(SessionPermissionMode.TRUSTED, store.getMode(id))
        actual = ownerB
        assertEquals(SessionPermissionMode.ASK, store.getMode(id, SessionPermissionMode.TRUSTED))
        assertEquals(false, store.isAllowedThisSession(id, "example"))
        actual = ownerA
        assertEquals(SessionPermissionMode.ASK, store.getMode(id))
        store.setMode(id, SessionPermissionMode.TRUSTED)
        actual = ownerC
        assertEquals(SessionPermissionMode.ASK, store.getMode(id))
        actual = null
        store.setMode(id, SessionPermissionMode.TRUSTED)
        assertEquals(SessionPermissionMode.ASK, store.getMode(id, SessionPermissionMode.TRUSTED))
        actual = ownerC
        assertEquals(SessionPermissionMode.ASK, store.getMode(id))
        store.clearMode(id)
    }

    @Test
    fun unownedLegacyTrustDoesNotSurviveProductionLookup() = runBlocking {
        val id = "legacy-test"
        val legacy = SessionPermissionStore(mockContext())
        legacy.setMode(id, SessionPermissionMode.TRUSTED)
        assertEquals(SessionPermissionMode.TRUSTED, legacy.getMode(id))
        val scoped = SessionPermissionStore(mockContext()) { ownerA }
        assertEquals(SessionPermissionMode.ASK, scoped.getMode(id, SessionPermissionMode.TRUSTED))
        assertEquals(SessionPermissionMode.ASK, legacy.getMode(id))
        scoped.clearMode(id)
    }

    private fun mockContext(): Context = ApplicationProvider.getApplicationContext()
}
