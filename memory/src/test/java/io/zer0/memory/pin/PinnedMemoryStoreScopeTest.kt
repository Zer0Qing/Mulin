package io.zer0.memory.pin

import io.zer0.memory.runtime.MemoryScopeKey
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class PinnedMemoryStoreScopeTest {
    @Test
    fun completeReadReportsCorruptionAndRetriesWithoutRewritingEitherCopy() = runBlocking {
        val directory = Files.createTempDirectory("pin-complete-read").toFile()
        try {
            val owner = MemoryScopeKey("assistant", "assistant", "home")
            val emptyStore = PinnedMemoryStore(directory)
            assertTrue(emptyStore.getForScope(owner, includeGlobal = false, requireCompleteRead = true).isEmpty())
            val id = emptyStore.add("saved pin", owner)
            emptyStore.add("another space", owner.copy(spaceId = "work"))
            val json = directory.resolve("pinned-memory.json")
            val markdown = directory.resolve("pinned.md")
            val validJson = json.readText()
            val validMarkdown = markdown.readText()
            val invalidJson = "[incomplete"
            json.writeText(invalidJson)

            val store = PinnedMemoryStore(directory)
            assertEquals(listOf(id), store.getForScope(owner, includeGlobal = false).map { it.id })
            val result = runCatching { store.getForScope(owner, includeGlobal = false, requireCompleteRead = true) }
            assertTrue(result.isFailure)
            assertEquals(invalidJson, json.readText())
            assertEquals(validMarkdown, markdown.readText())

            json.writeText(validJson)
            assertEquals(listOf(id), store.getForScope(owner, includeGlobal = false, requireCompleteRead = true).map { it.id })
            assertEquals(validJson, json.readText())
            assertEquals(validMarkdown, markdown.readText())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun detailRemovalAndMergePreserveSpaceAndLegacyOwners() = runBlocking {
        val directory = Files.createTempDirectory("pin-space").toFile()
        try {
            val store = PinnedMemoryStore(directory)
            val work = MemoryScopeKey("a", "a", "work")
            val home = MemoryScopeKey("a", "a", "default")
            val pin = store.add("work", work)
            val legacy = store.add("old", assistantId = "a")
            val other = store.add("other", MemoryScopeKey("b", "b", "work"))
            assertEquals(false, store.removeVisible(pin, home, true))
            assertEquals(listOf(legacy), store.getForScope(home, false).map { it.id })
            store.mergeSpace("work", "default")
            val opened = PinnedMemoryStore(directory)
            assertEquals(setOf(pin, legacy), opened.getForScope(home, false).map { it.id }.toSet())
            assertEquals(false, opened.removeVisible(other, home, true))
            assertEquals(true, opened.removeVisible(pin, home, false))
            assertEquals(true, opened.getForScope(home, false).single().isLegacy)
        } finally {
            directory.deleteRecursively()
        }
    }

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
