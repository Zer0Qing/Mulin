package io.zer0.memory.pin

import io.zer0.memory.runtime.MemoryScopeKey
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.file.Files

class PinnedMemoryStoreScopeTest {

    @Test
    fun `assistant scoped pins do not leak while legacy global pins remain opt in`() = runBlocking {
        val directory = Files.createTempDirectory("pinned-scope-test").toFile()
        try {
            val store = PinnedMemoryStore(directory)
            store.add("legacy global")
            store.add("assistant A", assistantId = "assistant-a")
            store.add("assistant B", assistantId = "assistant-b")

            assertEquals(
                setOf("assistant A"),
                store.getForAssistant("assistant-a", includeGlobal = false).map { it.content }.toSet(),
            )
            assertEquals(
                setOf("legacy global", "assistant A"),
                store.getForAssistant("assistant-a", includeGlobal = true).map { it.content }.toSet(),
            )

            val reloaded = PinnedMemoryStore(directory)
            assertEquals(
                setOf("assistant A"),
                reloaded.getForAssistant("assistant-a", includeGlobal = false).map { it.content }.toSet(),
            )
        } finally {
            directory.deleteRecursively()
        }
    }
    @Test
    fun markdownRecoveryKeepsTheScopedOwnerAndMultilineBody() = runBlocking {
        val directory = Files.createTempDirectory("pinned-markdown-recovery").toFile()
        try {
            val owner = MemoryScopeKey("assistant|example", "main", "work|example")
            val content = "First line\n- Second private line"
            val store = PinnedMemoryStore(directory)
            val id = store.add(content, owner)
            val json = directory.resolve("pinned-memory.json")
            check(json.delete())
            val reopened = PinnedMemoryStore(directory)
            assertEquals(listOf(content), reopened.getForScope(owner, includeGlobal = false).map { it.content })
            assertEquals(listOf(id), reopened.getAll().map { it.id })
            assertEquals(
            emptyList<PinnedMemoryStore.PinnedEntry>(),
            reopened.getForScope(owner.copy(spaceId = "home"), includeGlobal = true),
        )
        } finally {
            directory.deleteRecursively()
        }
    }

}
