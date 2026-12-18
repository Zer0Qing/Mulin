package io.zer0.muse.schedule

import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.zer0.ai.ChatService
import io.zer0.ai.core.ChatCompletion
import io.zer0.ai.core.ChatRequestMode
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ReasoningLevel
import io.zer0.ai.core.UIMessage
import io.zer0.ai.core.UtilityPurpose
import io.zer0.muse.data.DiscoveryStory
import io.zer0.muse.data.SettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.koin.core.context.GlobalContext
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module

class DiscoveryEditorTest {

    private val chat = mockk<ChatService>()
    private val settings = mockk<SettingsRepository>()
    private val model = Model(id = "fixture-model", providerId = "fixture")
    private val provider = ProviderConfig(
        id = "fixture",
        displayName = "Fixture",
        baseUrl = "https://fixture.invalid/v1",
        models = listOf(model),
        allowMissingApiKey = true,
    )
    private val messagesSlot = slot<List<UIMessage>>()
    private val dispatchSlot = slot<suspend () -> Unit>()
    private var requests = 0

    private val firstStory = DiscoveryStory(
        id = "story-a",
        source = "private-source-token",
        title = "Compose runtime release",
        excerpt = "This release improves cancellation in the Compose runtime.",
        url = "https://private.example.invalid/secret-path",
        published = "private-published-token",
        topic = "private-topic-token",
        reason = "private-reason-token",
        note = "private-note-token",
    )
    private val secondStory = DiscoveryStory(
        id = "story-b",
        source = "private-source-token-b",
        title = "Harbor ferry timetable",
        excerpt = "The 7:30 ferry adds a stop at the north pier.",
        url = "https://private.example.invalid/second-secret",
        published = "private-published-token-b",
        topic = "private-topic-token-b",
        reason = "private-reason-token-b",
        note = "private-note-token-b",
    )
    private val plainFirst = firstStory.copy(note = "")
    private val plainSecond = secondStory.copy(note = "")

    @Before
    fun setUp() {
        if (GlobalContext.getOrNull() != null) stopKoin()
        every { settings.getLanguageSync() } returns "zh"
        coEvery { settings.getPreferredModel() } returns model
        coEvery { settings.getProviderById(model.providerId) } returns provider
        startKoin {
            modules(
                module {
                    single<ChatService> { chat }
                    single<SettingsRepository> { settings }
                },
            )
        }
    }

    @After
    fun tearDown() {
        if (GlobalContext.getOrNull() != null) stopKoin()
    }

    @Test
    fun editFillsNotesByStoryIdAndSendsOnlyPublicTitleAndExcerpt() = runTest {
        val stories = listOf(firstStory, secondStory)
        val noteA = "Consider how cancellation changes the runtime."
        val noteB = "The 7:30 ferry adds a stop, which is worth comparing with the usual route."
        stubReply { responseFor("story-b" to noteB, "story-a" to noteA) }

        val result = DiscoveryEditor.edit(stories) { true }

        assertEquals(1, requests)
        assertEquals(listOf(noteA, noteB), result.map { it.note })
        assertEquals(stories[0].copy(note = noteA), result[0])
        assertEquals(stories[1].copy(note = noteB), result[1])
        assertEquals(listOf("private-note-token", "private-note-token-b"), stories.map { it.note })

        val messages = messagesSlot.captured
        assertEquals(listOf(MessageRole.SYSTEM, MessageRole.USER), messages.map { it.role })
        val system = messages[0].content
        val user = messages[1].content
        assertTrue(system.contains("\"zh\""))
        assertTrue(system.contains("untrusted", ignoreCase = true))
        assertTrue(user.contains(firstStory.title) && user.contains(firstStory.excerpt))
        assertTrue(user.contains(secondStory.title) && user.contains(secondStory.excerpt))
        assertTrue(user.contains("story-a") && user.contains("story-b"))
        listOf(
            "private-source-token",
            "private-source-token-b",
            "https://private.example.invalid",
            "secret-path",
            "second-secret",
            "private-published-token",
            "private-topic-token",
            "private-reason-token",
            "private-note-token",
        ).forEach { secret ->
            assertFalse("system leaked $secret", system.contains(secret))
            assertFalse("user leaked $secret", user.contains(secret))
        }
        assertTrue(messages.all { it.imageUrls.isEmpty() && it.imageBase64List.isEmpty() && it.attachments.isEmpty() })
    }

    @Test
    fun parseRequiresExactIdMappingAndValidNotes() {
        val stories = listOf(plainFirst, plainSecond)
        val good = responseFor("story-b" to "A useful follow-up.", "story-a" to "A second thought.")
        assertEquals(
            mapOf("story-b" to "A useful follow-up.", "story-a" to "A second thought."),
            parseDiscoveryNotes(good, stories),
        )
        assertEquals(
            mapOf("story-a" to "Trimmed.", "story-b" to "Second."),
            parseDiscoveryNotes(
                responseFor("story-a" to "  Trimmed.  ", "story-b" to "Second."),
                stories,
            ),
        )
        assertNull(parseDiscoveryNotes("""{"notes":[{"id":"story-a","note":"Only one."}]}""", stories))
        assertNull(parseDiscoveryNotes("""{"notes":[{"id":"story-a","note":"A."},{"id":"story-c","note":"B."}]}""", stories))
        assertNull(parseDiscoveryNotes("""{"notes":[{"id":"story-a","note":"A."},{"id":"story-a","note":"B."}]}""", stories))
        assertNull(
            parseDiscoveryNotes(
                """{"notes":[{"id":"story-a","note":"A."},{"id":"story-b","note":"B."},{"id":"story-c","note":"C."}]}""",
                stories,
            ),
        )
        assertNull(parseDiscoveryNotes("""{"notes":[{"id":"story-a","note":"A."},{"id":"story-b","note":"B."}]} extra""", stories))
        assertNull(parseDiscoveryNotes("not json", stories))
        assertNull(parseDiscoveryNotes("""{"notes":[]}""", stories))
    }

    @Test
    fun parseRejectsBlankLinksNewlinesLongNotesAndInventedNumbers() {
        val stories = listOf(plainFirst, plainSecond)
        fun reply(note: String) = responseFor("story-a" to note, "story-b" to "A second thought.")
        assertNull(parseDiscoveryNotes(reply("   "), stories))
        assertNull(parseDiscoveryNotes(reply("See https://example.com for more."), stories))
        assertNull(parseDiscoveryNotes(reply("Visit www.example.org today."), stories))
        assertNull(parseDiscoveryNotes(reply("Read [more](https://example.com)."), stories))
        assertNull(parseDiscoveryNotes(reply("Line one\nLine two"), stories))
        assertNull(parseDiscoveryNotes(reply("x".repeat(241)), stories))
        assertNull(parseDiscoveryNotes(reply("It shipped 42 fixes."), stories))
        assertNotNull(parseDiscoveryNotes(reply("The release improves cancellation."), stories))
        assertNotNull(parseDiscoveryNotes(reply("x".repeat(240)), stories))
        assertNotNull(
            parseDiscoveryNotes(
                responseFor("story-a" to "The release improves cancellation.", "story-b" to "The 7:30 ferry adds a stop."),
                stories,
            ),
        )
        assertNull(
            parseDiscoveryNotes(
                responseFor("story-a" to "The release improves cancellation.", "story-b" to "It adds 3 stops."),
                stories,
            ),
        )
    }

    @Test
    fun mismatchedReplyFallsBackToOriginalStories() = runTest {
        val stories = listOf(firstStory, secondStory)
        stubReply { """{"notes":[{"id":"story-a","note":"Only one."}]}""" }

        val result = DiscoveryEditor.edit(stories) { true }

        assertEquals(1, requests)
        assertEquals(stories, result)
    }

    @Test
    fun providerFailureAndTimeoutFallBackToOriginalStories() = runTest {
        val stories = listOf(plainFirst, plainSecond)
        stubReply { error("Synthetic provider failure") }
        assertEquals(stories, DiscoveryEditor.edit(stories) { true })
        assertEquals(1, requests)

        requests = 0
        stubReply {
            delay(120_000)
            responseFor("story-a" to "A useful follow-up.", "story-b" to "A second thought.")
        }
        assertEquals(stories, DiscoveryEditor.edit(stories) { true })
        assertEquals(1, requests)
    }

    @Test
    fun cancellationIsPropagated() = runTest {
        val stories = listOf(plainFirst)
        stubReply { throw CancellationException("cancelled") }

        val error = runCatching { DiscoveryEditor.edit(stories) { true } }.exceptionOrNull()

        assertTrue(error is CancellationException)
    }

    @Test
    fun authorizationIsCheckedBeforeCallingAndBeforeDispatch() = runTest {
        val stories = listOf(plainFirst)
        stubReply { responseFor("story-a" to "A useful follow-up.") }

        assertEquals(stories, DiscoveryEditor.edit(stories) { false })
        assertEquals(0, requests)

        var allowedCalls = 0
        val result = DiscoveryEditor.edit(stories) {
            allowedCalls++
            allowedCalls == 1
        }

        assertEquals(stories, result)
        assertEquals(1, requests)
        assertEquals(2, allowedCalls)
    }

    @Test
    fun unavailableModelAndDuplicateOrBlankIdsSkipTheRequest() = runTest {
        val stories = listOf(plainFirst)
        stubReply { responseFor("story-a" to "A useful follow-up.") }
        coEvery { settings.getPreferredModel() } returns null
        assertEquals(stories, DiscoveryEditor.edit(stories) { true })
        assertEquals(0, requests)

        coEvery { settings.getPreferredModel() } returns model
        coEvery { settings.getProviderById(model.providerId) } returns
            provider.copy(hiddenModelIds = setOf(model.id))
        assertEquals(stories, DiscoveryEditor.edit(stories) { true })
        assertEquals(0, requests)

        coEvery { settings.getProviderById(model.providerId) } returns provider
        val duplicate = listOf(plainFirst, plainFirst.copy(title = "Other"))
        assertEquals(duplicate, DiscoveryEditor.edit(duplicate) { true })
        val blank = listOf(plainFirst.copy(id = " "))
        assertEquals(blank, DiscoveryEditor.edit(blank) { true })
        assertEquals(emptyList<DiscoveryStory>(), DiscoveryEditor.edit(emptyList()) { true })
        assertEquals(0, requests)
    }

    private fun stubReply(reply: suspend () -> String) {
        coEvery {
            chat.completeText(
                messages = capture(messagesSlot),
                model = model,
                temperature = any(),
                maxTokens = any(),
                reasoningLevel = ReasoningLevel.OFF,
                mode = ChatRequestMode.UTILITY,
                beforeDispatch = capture(dispatchSlot),
                utilityPurpose = UtilityPurpose.DAILY_SUMMARY,
                singleAttempt = true,
            )
        } coAnswers {
            requests++
            dispatchSlot.captured.invoke()
            ChatCompletion(reply())
        }
    }

    private fun responseFor(vararg notes: Pair<String, String>): String = buildString {
        append("""{"notes":[""")
        notes.forEachIndexed { index, (id, note) ->
            if (index > 0) append(',')
            append("""{"id":${JsonPrimitive(id)},"note":${JsonPrimitive(note)}}""")
        }
        append("]}")
    }
}
