package io.zer0.muse.schedule

import android.content.Context
import io.mockk.Called
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import io.zer0.ai.ChatService
import io.zer0.ai.core.ChatCompletion
import io.zer0.ai.core.ChatRequestMode
import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ReasoningLevel
import io.zer0.ai.core.UIMessage
import io.zer0.ai.core.UtilityPurpose
import io.zer0.muse.data.BriefingArticle
import io.zer0.muse.data.BriefingConversations
import io.zer0.muse.data.BriefingEditorial
import io.zer0.muse.data.BriefingEditorialLayout
import io.zer0.muse.data.BriefingImageRef
import io.zer0.muse.data.BriefingKind
import io.zer0.muse.data.BriefingSource
import io.zer0.muse.data.DailyBriefingRecord
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.briefingEditorialIsRecent
import io.zer0.muse.data.briefingEditorialSourceAllowed
import io.zer0.muse.data.briefingFingerprint
import io.zer0.muse.data.briefingModelTextAllowed
import io.zer0.muse.notification.MuseNotificationManager
import io.zer0.muse.proactive.ConversationFollowUpRecorder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class DailyBriefingGenerationTest {
    @Test
    fun scheduledArticleDispatchesOnceAndUsesOnlyTheAuthorizedExcerpt() = runTest {
        val fixture = Fixture()
        assertTrue(fixture.generate())
        assertTrue(fixture.generate())
        assertEquals(1, fixture.requests)
        assertEquals("Review the draft against the brief", fixture.archived.single().article?.title)
        assertEquals(BriefingEditorialLayout.NOTE, fixture.archived.single().article?.editorialLayout)
        assertEquals("", fixture.archived.single().text)
        assertEquals(fixture.image, fixture.archived.single().image)
    }

    @Test
    fun noMaterialCompletesTheSlotWithoutARecordOrNotification() = runTest {
        val fixture = Fixture()
        coEvery { fixture.conversations.editorialCandidates(any(), any(), any(), any()) } returns emptyList()

        assertTrue(fixture.generate(notificationsEnabled = true))
        assertTrue(fixture.archived.isEmpty())
        assertEquals(0, fixture.requests)
        coVerify(exactly = 1) { fixture.settings.finishDailyBriefing(fixture.slotKey, null) }
        coVerify(exactly = 0) { fixture.settings.releaseDailySummarySlot(fixture.slotKey) }
        verify { fixture.notifications wasNot Called }
    }

    @Test
    fun unsupportedSourceIndexDiscardsTheArticle() = runTest {
        val fixture = Fixture()
        fixture.response = {
            ChatCompletion(noteReply.replace("[1]", "[2]"))
        }
        assertTrue(fixture.generate())
        assertEquals(1, fixture.requests)
        assertTrue(fixture.archived.isEmpty())
    }

    @Test
    fun providerFailureKeepsVerifiedLocalObservationsAndDoesNotRetryTheModel() = runTest {
        val fixture = Fixture(text = observationText)
        fixture.response = { error("Synthetic provider failure") }
        assertTrue(fixture.generate())
        assertTrue(fixture.generate())
        assertEquals(1, fixture.requests)
        assertTrue(fixture.archived.single().article?.liveStructure == true)
    }

    @Test
    fun cancellationReleasesTheSlotAndReentryUsesOnlyLocalData() = runTest {
        val fixture = Fixture()
        fixture.response = { throw CancellationException("Fixture cancelled after dispatch") }
        assertTrue(runCatching { fixture.generate() }.exceptionOrNull() is CancellationException)
        assertEquals(1, fixture.requests)
        assertTrue(fixture.archived.isEmpty())
        coVerify(exactly = 1) { fixture.settings.releaseDailySummarySlot(fixture.slotKey) }

        assertTrue(fixture.generate())
        assertEquals(1, fixture.requests)
        assertTrue(fixture.archived.isEmpty())
    }

    @Test
    fun changedSourceAfterReplyCannotPublishTheGeneratedText() = runTest {
        val fixture = Fixture()
        fixture.response = {
            coEvery { fixture.conversations.currentMaterial(fixture.original) } returns null
            coEvery { fixture.conversations.modelMaterials(fixture.original) } returns emptyList()
            ChatCompletion("Discard this reply")
        }
        assertTrue(fixture.generate())
        assertEquals(1, fixture.requests)
        assertTrue(fixture.archived.isEmpty())
    }

    @Test
    fun revocationBeforeDispatchStopsTheRequestWithoutArchivingRevokedContent() = runTest {
        val fixture = Fixture()
        fixture.beforeProvider = {
            coEvery { fixture.conversations.modelMaterials(fixture.original) } returns emptyList()
            coEvery { fixture.conversations.currentMaterial(fixture.original) } returns null
        }
        assertTrue(fixture.generate())
        assertEquals(0, fixture.requests)
        assertTrue(fixture.archived.isEmpty())
    }

    @Test
    fun imageOnlyAndDiagnosticExamplesAreSkippedWhileADueItemIsRetained() = runTest {
        val imageOnly = Fixture(text = "")
        val todo = Fixture()
        coEvery { todo.followUps.due(any(), any(), any(), any()) } returns
            ConversationFollowUpRecorder.Due("pending-followup", todo.original, afterEvent = false)
        val unconfigured = Fixture()
        coEvery { unconfigured.settings.getPreferredModel() } returns null
        val diagnostic = Fixture(text = "Test metadata: fixture proof")
        coEvery { diagnostic.conversations.modelMaterials(diagnostic.original) } returns emptyList()
        for (fixture in listOf(imageOnly, todo, unconfigured, diagnostic)) {
            assertTrue(fixture.generate())
            assertEquals(0, fixture.requests)
        }
        assertTrue(imageOnly.archived.isEmpty())
        assertTrue(unconfigured.archived.isEmpty())
        assertTrue(diagnostic.archived.isEmpty())
        assertEquals(BriefingKind.BEFORE_EVENT, todo.archived.single().kind)
    }

    @Test
    fun openingFeedUsesVerifiedLocalContentAndFollowUpsWithoutClaimingASlotOrCallingAModel() = runTest {
        val fixture = Fixture(text = observationText)
        coEvery { fixture.settings.getPreferredModel() } returns null
        val next = ConversationFollowUpRecorder.Due(
            "follow-up",
            fixture.original.copy(source = fixture.original.source.copy(messageId = "followup-message")),
            afterEvent = true,
        )
        val published = slot<List<DailyBriefingRecord>>()
        coEvery { fixture.followUps.dueItems(any(), any(), any(), any(), any()) } returns listOf(next)
        coEvery { fixture.conversations.currentMaterial(next.material) } returns next.material
        coEvery { fixture.settings.appendDailyBriefingFeed(capture(published), "default") } returns Unit

        fixture.service.refreshLocalFeed(now = 1_800_000_000_000L)
        assertEquals(listOf(BriefingKind.CONTENT, BriefingKind.AFTER_EVENT), published.captured.map { it.kind })
        assertTrue(published.captured.all { it.slotKey == null && it.feedKey != null && it.text.isEmpty() })
        assertEquals(0, fixture.requests)
        coVerify(exactly = 0) { fixture.settings.claimDailySummarySlot(any()) }
        fixture.schedule.value = false
        fixture.service.refreshLocalFeed(now = 1_800_000_000_000L)
        assertFalse(fixture.generate())
        coVerify(exactly = 1) { fixture.settings.appendDailyBriefingFeed(any(), "default") }
    }

    @Test
    fun explicitSkipNeverPublishesEvenWhenLocalObservationsAreAvailable() = runTest {
        val fixture = Fixture(text = observationText)
        fixture.response = { ChatCompletion("{ }") }

        assertTrue(fixture.generate())
        assertEquals(1, fixture.requests)
        assertTrue(fixture.archived.isEmpty())
        coVerify { fixture.settings.finishDailyBriefing(fixture.slotKey, null, setOf(fixture.original.source)) }
    }

    @Test
    fun secondCandidateWinsAndOnlyItsArticleIsShared() = runTest {
        val fixture = Fixture()
        val other = fixture.original.copy(
            source = fixture.original.source.copy(messageId = "other", contentDigest = "other-version"),
            text = "The first prototype is missing an offline status label.",
        )
        coEvery { fixture.conversations.editorialCandidates(any(), any(), any(), any()) } returns listOf(fixture.original, other)
        coEvery { fixture.conversations.currentMaterial(other) } returns other
        coEvery { fixture.conversations.modelMaterials(other) } returns
            listOf(BriefingConversations.ModelMaterial(other.source, other.text))
        fixture.inspectPrompt = {
            assertTrue(it.contains(other.text))
            assertFalse(it.contains(other.source.contentDigest))
        }
        fixture.response = {
            ChatCompletion(
                """
                    {"pick":2,"sources":[1],"storyKey":"prototype offline label","layout":"STEPS",
                    "title":"Make offline mode visible","lead":"The mockup leaves offline status implicit.",
                    "reason":"The label clarifies whether the prototype can proceed.",
                    "points":["Add an offline label next to the status."]}
                """.trimIndent(),
            )
        }

        assertTrue(fixture.generate())
        val entry = fixture.archived.single()
        assertEquals(other.source, entry.source)
        assertEquals(BriefingEditorialLayout.STEPS, entry.article?.editorialLayout)
        assertEquals(listOf("Add an offline label next to the status."), entry.article?.points)
        assertEquals(fixture.original.source, entry.article?.editorial?.selectionContext?.source)
        assertTrue(entry.article?.supportingSources.orEmpty().isEmpty())
    }

    @Test
    fun publishedStoryKeyPreventsRephrasedDuplicates() = runTest {
        val fixture = Fixture()
        val olderStory = BriefingArticle(
            "The old headline", "A different lead", suggestion = "Where should I start?",
            editorial = BriefingEditorial(BriefingEditorialLayout.NOTE, "draft review".briefingFingerprint()),
        )
        every { fixture.settings.dailyBriefingsFlow } returns flowOf(
            listOf(
                DailyBriefingRecord(
                    "2026-12-10", "", assistantId = "assistant",
                    source = fixture.original.source.copy(messageId = "old"), article = olderStory,
                ),
            ),
        )

        assertTrue(fixture.generate())
        assertEquals(1, fixture.requests)
        assertTrue(fixture.archived.isEmpty())
    }

    @Test
    fun localFeedWaitsForTheScheduledEditorWhenModelIsConfigured() = runTest {
        val fixture = Fixture(text = observationText)
        coEvery { fixture.followUps.dueItems(any(), any(), any(), any(), any()) } returns emptyList()
        coEvery { fixture.settings.appendDailyBriefingFeed(emptyList(), "default") } returns Unit

        fixture.service.refreshLocalFeed()

        coVerify(exactly = 0) { fixture.conversations.editorialCandidates(any(), any(), any(), any()) }
        assertEquals(0, fixture.requests)
    }

    @Test
    fun staleAndSyntheticSubjectsAreExcludedBeforeSelection() {
        val now = 1_800_000_000_000L
        val day = 86_400_000L
        assertTrue(briefingEditorialIsRecent(now - 2 * day, now, followed = false))
        assertFalse(briefingEditorialIsRecent(now - 2 * day - 1, now, followed = false))
        assertTrue(briefingEditorialIsRecent(now - 6 * day, now, followed = true))
        assertFalse(briefingEditorialIsRecent(now - 8 * day, now, followed = true))
        assertFalse(briefingEditorialIsRecent(now + 1, now, followed = true))
        assertFalse(briefingEditorialSourceAllowed("Test metadata: compose-snapshot"))
        assertFalse(briefingEditorialSourceAllowed("系统消息：已启动"))
        assertFalse(briefingEditorialSourceAllowed("请总结一下昨天的聊天"))
        assertFalse(briefingEditorialSourceAllowed("Please recap yesterday's conversation."))
        assertTrue(briefingEditorialSourceAllowed(observationText))
        assertTrue(briefingEditorialSourceAllowed("How should I test the multiplexer?"))
    }

    @Test
    fun logPathsAttachmentsAndUrisAreExcludedFromModelInput() {
        assertTrue(briefingModelTextAllowed("I finished the first draft today."))
        assertFalse(briefingModelTextAllowed("""Open C:\fixture\output"""))
        assertFalse(briefingModelTextAllowed("Stored in notes/outline"))
        assertFalse(briefingModelTextAllowed("[INFO] started"))
        assertFalse(briefingModelTextAllowed("Started\nend of log"))
        assertFalse(briefingModelTextAllowed("Open image.png"))
        assertFalse(briefingModelTextAllowed("data:image/png;base64,AA"))
    }

    @Test
    fun comparisonUsesOnlyObservedRowsAndInventedFiguresAreRejected() = runTest {
        val fixture = Fixture(text = observationText)
        val comparison = """
            {"pick":1,"sources":[1],"storyKey":"multiplexer address check","layout":"COMPARISON",
            "title":"Two addresses to compare","lead":"The selected routes were swapped.",
            "reason":"Checking the address order can isolate the discrepancy."}
        """.trimIndent()
        fixture.response = { ChatCompletion(comparison) }
        assertTrue(fixture.generate())
        val article = requireNotNull(fixture.archived.single().article)
        assertEquals(BriefingEditorialLayout.COMPARISON, article.editorialLayout)
        assertEquals(listOf(listOf("001", "100"), listOf("100", "001")), article.comparison?.rows)

        val invented = Fixture(text = observationText)
        invented.response = { ChatCompletion(comparison.replace("routes were swapped", "routes were swapped 300 times")) }
        assertTrue(invented.generate())
        assertTrue(invented.archived.single().article?.liveStructure == true)
    }

    private companion object {
        const val observationText = "Multiplexer: expected: 001, observed: 100; expected: 100, observed: 001."
        val noteReply = """
            {"pick":1,"sources":[1],"storyKey":"draft review","layout":"NOTE",
            "title":"Review the draft against the brief","lead":"The first version is ready for review.",
            "reason":"A first pass can reveal missing requirements.","suggestion":"Which requirement should I verify first?"}
        """.trimIndent()
    }

    private class Fixture(text: String = "I finished the first draft.") {
        val settings = mockk<SettingsRepository>()
        val conversations = mockk<BriefingConversations>()
        val followUps = mockk<ConversationFollowUpRecorder>()
        val schedule = MutableStateFlow(true)
        val slotKey = "2026-12-11#0900"
        val image = BriefingImageRef(0, "image-digest")
        val original = BriefingConversations.Material(
            BriefingSource("session", "message", "default", "body-digest"),
            "assistant",
            "Assistant",
            text,
            image,
            observedAt = 1_799_999_999_000L,
            topicId = "inferred:current",
            searchTerms = listOf("Multiplexer"),
        )
        val archived = mutableListOf<DailyBriefingRecord>()
        var requests = 0
            private set
        var beforeProvider: () -> Unit = {}
        var inspectPrompt: (String) -> Unit = {}
        var response: () -> ChatCompletion = { ChatCompletion(noteReply) }
        private var attempted = false
        private var complete = false
        private val chat = mockk<ChatService>()
        val notifications = mockk<MuseNotificationManager>()
        private val context = mockk<Context>()
        val service = DailySummaryService(settings, conversations, followUps, chat, notifications, context)

        init {
            val model = Model(id = "fixture-model", providerId = "fixture")
            val provider = ProviderConfig(
                id = "fixture",
                displayName = "Fixture",
                baseUrl = "https://fixture.invalid/v1",
                models = listOf(model),
                allowMissingApiKey = true,
            )
            val dispatch = slot<suspend () -> Unit>()
            every { context.getString(any()) } returns "Compare the observed results."
            coEvery { settings.dailyBriefingEditorialSkips(any()) } returns emptySet()
            every { settings.scheduleWorkEnabledFlow } returns schedule
            every { settings.dailySummarySlotsFlow } returns flowOf(listOf(0, 9, 12, 21))
            every { settings.memoryEnabledFlow } returns flowOf(true)
            every { settings.currentSpaceIdFlow } returns flowOf("default")
            every { settings.dailyBriefingsFlow } returns flowOf(emptyList())
            coEvery { settings.getPreferredModel() } returns model
            coEvery { settings.getProviderById(model.providerId) } returns provider
            coEvery { settings.isDailySummarySlotCompleted(slotKey) } coAnswers { complete }
            coEvery { settings.claimDailySummarySlot(slotKey) } returns true
            coEvery { settings.releaseDailySummarySlot(slotKey) } returns Unit
            coEvery { settings.dailyBriefingModelAttempted(slotKey) } coAnswers { attempted }
            coEvery { settings.reserveDailyBriefingModelAttempt(slotKey, "default") } coAnswers {
                if (attempted) {
                    false
                } else {
                    attempted = true
                    true
                }
            }
            coEvery { settings.finishDailyBriefing(slotKey, any(), any()) } coAnswers {
                secondArg<DailyBriefingRecord?>()?.let(archived::add)
                complete = true
                true
            }
            coEvery { followUps.due(any(), any(), any(), any()) } returns null
            coEvery { conversations.editorialCandidates(any(), any(), any(), any()) } returns listOf(original)
            coEvery { conversations.currentMaterial(original) } returns original
            coEvery { conversations.canOpenSource(any()) } returns true
            coEvery { conversations.modelMaterials(original) } returns
                listOf(BriefingConversations.ModelMaterial(original.source, text)).filter { it.excerpt.isNotBlank() }
            coEvery {
                chat.completeText(
                    messages = match { messages ->
                        messages.size == 2 && messages.last().content.contains(text) &&
                            messages.all { it.imageUrls.isEmpty() && it.imageBase64List.isEmpty() && it.attachments.isEmpty() }
                    },
                    model = model, temperature = 0.3f, maxTokens = 512, reasoningLevel = ReasoningLevel.OFF,
                    mode = ChatRequestMode.UTILITY, beforeDispatch = capture(dispatch),
                    utilityPurpose = UtilityPurpose.DAILY_SUMMARY, singleAttempt = true,
                )
            } coAnswers {
                inspectPrompt(firstArg<List<UIMessage>>().last().content)
                beforeProvider()
                dispatch.captured()
                requests++
                response()
            }
        }

        suspend fun generate(notificationsEnabled: Boolean = false): Boolean =
            service.generateForSlot(slotKey, LocalDate.parse("2026-12-11"), notificationsEnabled)
    }
}
