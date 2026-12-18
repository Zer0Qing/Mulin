package io.zer0.muse.workspace

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class WorkspaceDefaultDirectoryTest {
    @get:Rule val dir = TemporaryFolder()

    @Test
    fun defaultChangesOnlyFutureSessionsAndRoutesRelativePathsToTheGrantedMount() = runBlocking<Unit> {
        val file = File(dir.newFolder(), "scopes.json")
        val first = mount("work", dir.newFolder())
        val second = mount("project", dir.newFolder())
        val store = WorkspaceSessionBindingStore(file)
        assertTrue(store.setAssistantDirectory("assistant", selection(first)))
        store.seedAssistantDirectory("old", "assistant", 22)
        assertTrue(store.setAssistantDirectory("assistant", selection(second)))
        store.seedAssistantDirectory("old", "assistant", 22)
        store.seedAssistantDirectory("new", "assistant", 22)
        store.seedAssistantDirectory("foreign", "assistant", 99)

        val reopened = WorkspaceSessionBindingStore(file)
        val old = reopened.sessionDirectory("old")
        val new = reopened.sessionDirectory("new")
        assertEquals(setOf("work"), old.currentScope(first))
        assertEquals(setOf("project"), new.currentScope(second))
        assertEquals("work:/", old.toolPath(""))
        assertEquals("work:/a/notes.txt", old.toolPath("a/notes.txt"))
        assertEquals("main:/a/notes.txt", old.toolPath("main:/a/notes.txt"))
        assertNull(reopened.sessionDirectory("foreign").allowed)
        val parsed = WorkspacePathParser.parse(new.toolPath("notes.txt"), setOf("work", "project"))
        assertEquals("project", parsed.mountId)
        File(checkNotNull(second.rootPath), parsed.relative).writeText("fixture-new")
        assertEquals("fixture-new", File(second.rootPath, "notes.txt").readText())
        assertFalse(File(first.rootPath, "notes.txt").exists())
    }

    @Test
    fun lostGrantAndReplacedMountNeverBecomeUnrestricted() = runBlocking<Unit> {
        val file = File(dir.newFolder(), "scopes.json")
        val original = mount("work", dir.newFolder())
        val store = WorkspaceSessionBindingStore(file)
        store.setAssistantDirectory("assistant", selection(original))
        store.seedAssistantDirectory("chat", "assistant", 22)
        val saved = store.sessionDirectory("chat")
        assertEquals(emptySet<String>(), saved.currentScope(null))
        assertEquals(emptySet<String>(), saved.currentScope(original.copy(capabilities = emptySet())))
        assertEquals(emptySet<String>(), saved.currentScope(original.copy(createdAt = 33)))
        assertTrue(store.forgetMount("work"))
        assertEquals(emptySet<String>(), store.sessionDirectory("chat").currentScope(original))
        store.inheritWorkspaceDirectory("chat", "fork")
        assertEquals(emptySet<String>(), store.sessionDirectory("fork").currentScope(original))
        assertTrue(store.replaceScope("chat", setOf("main")))
        val explicit = store.sessionDirectory("chat")
        assertEquals(setOf("main"), explicit.allowed)
        assertEquals("notes.txt", explicit.toolPath("notes.txt"))
        assertTrue(store.setAllowed("chat", emptySet()))
        assertNull(store.sessionDirectory("chat").allowed)
        assertEquals(emptySet<String>(), store.sessionDirectory("fork").allowed)
    }

    @Test
    fun confirmedSingleFileGrantUsesTheReservedScopeAndNeverInheritsToFork() = runBlocking<Unit> {
        val store = WorkspaceSessionBindingStore(File(dir.newFolder(), "scopes.json"))
        val mount = mount("work", dir.newFolder())
        assertTrue(store.setAssistantDirectory("assistant", selection(mount)))
        assertTrue(store.prepareFileGrantSession("draft"))
        assertEquals(setOf("@file/pending"), store.sessionDirectory("draft").allowed)
        val source = WorkspaceFileVersion(
            "main", 0, "notes.pdf", "notes.pdf", "application/pdf", 4, 1, "identity", "digest",
        )
        store.recordFileAccess(WorkspaceFileAccess("decision", source, 1, 30, "draft"))
        val actual = store.sessionDirectory("draft")
        assertNull(actual.directory)
        assertEquals(setOf("@file/decision"), actual.allowed)
        assertEquals("notes.pdf", actual.toolPath("notes.pdf"))
        assertEquals(source, store.scopedFileAccess(checkNotNull(actual.allowed))?.file)
        store.inheritWorkspaceDirectory("draft", "fork")
        assertEquals(emptySet<String>(), store.sessionDirectory("fork").allowed)
    }

    @Test
    fun rollbackOnlyDiscardsUncommittedSeedsFromTheSameAttempt() = runBlocking<Unit> {
        val store = WorkspaceSessionBindingStore(File(dir.newFolder(), "scopes.json"))
        val original = mount("work", dir.newFolder())
        store.setAssistantDirectory("assistant", selection(original))
        store.seedAssistantDirectory("new", "assistant", 22, "first")
        assertTrue(store.prepareFileGrantSession("pending", "second"))
        store.inheritWorkspaceDirectory("new", "fork", "third")
        store.inheritWorkspaceDirectory("new", "changed", "fourth")
        assertTrue(store.replaceScope("changed", emptySet()))
        store.discardUncommittedSeeds(mapOf("new" to "first", "pending" to "second", "fork" to "third", "changed" to "fourth"))
        for (id in listOf("new", "pending", "fork")) assertNull(store.sessionDirectory(id).allowed)
        assertEquals(emptySet<String>(), store.sessionDirectory("changed").allowed)
        assertEquals(selection(original), store.assistantDirectory("assistant", 22))
    }

    @Test
    fun forkCannotUseAReplacementRootWithMatchingIdAndCreationTime() = runBlocking<Unit> {
        val store = WorkspaceSessionBindingStore(File(dir.newFolder(), "scopes.json"))
        val original = mount("work", dir.newFolder())
        store.setAssistantDirectory("assistant", selection(original))
        store.seedAssistantDirectory("chat", "assistant", 22)
        store.inheritWorkspaceDirectory("chat", "fork")
        val replacement = mount(original.id, dir.newFolder())
        for (id in listOf("chat", "fork")) {
            assertEquals(emptySet<String>(), store.sessionDirectory(id).currentScope(replacement))
        }
    }

    @Test
    fun stalePickerCannotReplaceOrClearNewOwnersSelection() = runBlocking<Unit> {
        val store = WorkspaceSessionBindingStore(File(dir.newFolder(), "scopes.json"))
        val current = selection(mount("new", dir.newFolder()))
        val stale = selection(mount("old", dir.newFolder())).copy(assistantCreatedAt = 15)
        assertTrue(store.setAssistantDirectory("same", current))
        assertFalse(store.setAssistantDirectory("same", stale) { false })
        assertFalse(store.setAssistantDirectory("same", null) { false })
        assertEquals(current, store.assistantDirectory("same", 22))
    }

    private fun mount(id: String, root: File) = WorkspaceMount(id, "fixture", MountProvider.LOCAL, rootPath = root.path, createdAt = 11)

    private fun selection(mount: WorkspaceMount) =
        WorkspaceDefaultDirectory(22, mount.id, mount.artifactMoveIdentity(), mount.label)
}
